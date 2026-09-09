"""Exercises the stdlib-only download layer (DEVELOPMENT_PLAN.md §30) against a real local HTTP
server, including the two behaviours that are easy to get quietly wrong: resuming a partial
download, and reading selected members out of a remote zip over byte ranges.

The point of the range test is not the zip format -- `zipfile` handles that -- but the promise
`fetch_libricss.py` depends on: pulling two small members out of a large archive must transfer
roughly those members, not the archive. So the server counts the bytes it serves and the test
asserts on that number.
"""

import http.server
import io
import os
import threading
import zipfile
from pathlib import Path

import pytest

from laberampel_research.dataset_fetch import HttpFile, download, extract_members, open_remote_zip, sha256_file


class _RangeHandler(http.server.BaseHTTPRequestHandler):
    """Serves one in-memory blob per path, honouring `Range` -- `SimpleHTTPRequestHandler` does not."""

    files: dict[str, bytes] = {}
    bytes_served = 0
    fail_after: dict[str, int] = {}  # path -> cut the response off after this many bytes, once

    def log_message(self, *args):  # keep pytest output readable
        pass

    def _blob(self):
        return type(self).files.get(self.path)

    def do_HEAD(self):
        blob = self._blob()
        if blob is None:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(blob)))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()

    def do_GET(self):
        blob = self._blob()
        if blob is None:
            self.send_error(404)
            return
        start, end = 0, len(blob) - 1
        header = self.headers.get("Range")
        if header:
            spec = header.split("=", 1)[1]
            first, _, last = spec.partition("-")
            start = int(first)
            end = int(last) if last else len(blob) - 1
        body = blob[start : end + 1]
        cut = type(self).fail_after.pop(self.path, None)
        self.send_response(206 if header else 200)
        if header:
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(blob)}")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if cut is not None:
            body = body[:cut]
        type(self).bytes_served += len(body)
        self.wfile.write(body)
        if cut is not None:
            self.close_connection = True


@pytest.fixture
def server():
    _RangeHandler.files = {}
    _RangeHandler.fail_after = {}
    _RangeHandler.bytes_served = 0
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _RangeHandler)
    thread = threading.Thread(target=httpd.serve_forever, daemon=True)
    thread.start()
    yield httpd, f"http://127.0.0.1:{httpd.server_address[1]}"
    httpd.shutdown()


def test_download_writes_file_and_verifies_checksum(server, tmp_path):
    _, base = server
    payload = os.urandom(50_000)
    _RangeHandler.files["/blob.bin"] = payload
    digest = sha256_file(_write(tmp_path / "expected", payload))

    out = download(f"{base}/blob.bin", tmp_path / "blob.bin", expected_sha256=digest, quiet=True)

    assert out.read_bytes() == payload
    assert not (tmp_path / "blob.bin.part").exists()  # the partial file is renamed, not left behind


def test_download_rejects_a_wrong_checksum(server, tmp_path):
    _, base = server
    _RangeHandler.files["/blob.bin"] = os.urandom(1000)
    with pytest.raises(RuntimeError, match="sha256"):
        download(f"{base}/blob.bin", tmp_path / "blob.bin", expected_sha256="0" * 64, quiet=True)
    assert not (tmp_path / "blob.bin").exists()  # nothing that looks complete is left on disk


def test_download_resumes_after_an_interrupted_transfer(server, tmp_path):
    """The failure this guards against is silent: a truncated file that a later run treats as done."""
    _, base = server
    payload = os.urandom(200_000)
    _RangeHandler.files["/blob.bin"] = payload
    _RangeHandler.fail_after["/blob.bin"] = 60_000

    dest = tmp_path / "blob.bin"
    with pytest.raises(Exception):
        download(f"{base}/blob.bin", dest, quiet=True)
    assert not dest.exists()
    partial = dest.with_suffix(".bin.part")
    assert partial.exists() and partial.stat().st_size == 60_000

    served_before = _RangeHandler.bytes_served
    download(f"{base}/blob.bin", dest, quiet=True)

    assert dest.read_bytes() == payload
    assert _RangeHandler.bytes_served - served_before == len(payload) - 60_000  # only the rest


def test_download_skips_a_file_it_already_has(server, tmp_path):
    _, base = server
    payload = os.urandom(10_000)
    _RangeHandler.files["/blob.bin"] = payload
    dest = _write(tmp_path / "blob.bin", payload)

    served_before = _RangeHandler.bytes_served
    download(f"{base}/blob.bin", dest, quiet=True)

    assert _RangeHandler.bytes_served == served_before


def test_httpfile_reads_ranges_like_a_local_file(server, tmp_path):
    _, base = server
    payload = os.urandom(300_000)
    _RangeHandler.files["/blob.bin"] = payload

    handle = HttpFile(f"{base}/blob.bin", window=4096)
    assert handle.size == len(payload)
    assert handle.read(100) == payload[:100]
    handle.seek(-50, os.SEEK_END)
    assert handle.read() == payload[-50:]
    handle.seek(12_345)
    assert handle.read(9_000) == payload[12_345:21_345]


def test_remote_zip_transfers_only_the_members_asked_for(server, tmp_path):
    """`fetch_libricss.py` pulls 8 sessions out of a 6 GB archive on this promise."""
    wanted = os.urandom(20_000)
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_STORED) as archive:
        archive.writestr("bulk/other0.bin", os.urandom(400_000))
        archive.writestr("wanted/small.bin", wanted)
        archive.writestr("bulk/other1.bin", os.urandom(400_000))
    blob = buffer.getvalue()
    _, base = server
    _RangeHandler.files["/archive.zip"] = blob

    window = 8192
    served_before = _RangeHandler.bytes_served
    remote = open_remote_zip(f"{base}/archive.zip", window=window)
    assert "wanted/small.bin" in remote.namelist()
    written = extract_members(remote, {"wanted/small.bin": tmp_path / "small.bin"})

    assert written[0].read_bytes() == wanted
    transferred = _RangeHandler.bytes_served - served_before
    # The member itself, the central directory, and bounded read-ahead -- not the 820 KB archive.
    assert transferred < len(wanted) + 4 * window, f"transferred {transferred} of {len(blob)} bytes"


def test_extract_members_skips_what_is_already_on_disk(server, tmp_path):
    payload = os.urandom(5_000)
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_STORED) as archive:
        archive.writestr("a.bin", payload)
    _, base = server
    _RangeHandler.files["/archive.zip"] = buffer.getvalue()

    remote = open_remote_zip(f"{base}/archive.zip", window=4096)
    dest = tmp_path / "a.bin"
    extract_members(remote, {"a.bin": dest})
    served_after_first = _RangeHandler.bytes_served
    extract_members(remote, {"a.bin": dest})

    assert _RangeHandler.bytes_served == served_after_first


def _write(path: Path, payload: bytes) -> Path:
    path.write_bytes(payload)
    return path
