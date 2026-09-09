"""Standard-library-only download helpers for the evaluation corpora (DEVELOPMENT_PLAN.md §30).

Deliberately no `requests`, no `huggingface_hub`, no `wget`/`curl` subprocess: every corpus this
project evaluates on should be obtainable by `PYTHONPATH=src .venv/bin/python scripts/fetch_*.py`
on a machine that has nothing but this repo and a network connection. The older
`fetch_ami_*.sh` scripts predate this module and still shell out to curl; new fetchers use this.

Two things live here:

* `download()` -- resumable, checksummed, atomic single-file download.
* `HttpFile` / `open_remote_zip()` -- a seekable file object backed by HTTP range requests, so a
  handful of members can be pulled out of a multi-gigabyte remote zip without fetching the whole
  archive. `zipfile` only ever needs `seek`/`read`/`tell`, so the stdlib does the actual zip
  (and zip64) parsing; this class just supplies bytes on demand.
"""

from __future__ import annotations

import hashlib
import os
import shutil
import sys
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

USER_AGENT = "laberampel-research/1.0 (dataset fetch; https://github.com/konradvoelkel/laberampel)"
TIMEOUT_S = 120
CHUNK = 1 << 20


def _request(url: str, headers: dict[str, str] | None = None, method: str = "GET"):
    return urllib.request.Request(
        url, headers={"User-Agent": USER_AGENT, **(headers or {})}, method=method
    )


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(CHUNK), b""):
            digest.update(block)
    return digest.hexdigest()


def remote_size(url: str) -> int | None:
    """Content-Length via HEAD, or None if the server won't say."""
    try:
        with urllib.request.urlopen(_request(url, method="HEAD"), timeout=TIMEOUT_S) as response:
            length = response.headers.get("Content-Length")
            return int(length) if length else None
    except urllib.error.URLError:
        return None


def download(url: str, dest: Path, *, expected_sha256: str | None = None, quiet: bool = False) -> Path:
    """Fetches `url` to `dest`, resuming an interrupted partial download where the server allows.

    Writes to `dest.part` and renames only on success, so an interrupted run can never leave a
    truncated file that later looks complete. Returns `dest`. Re-verifies (and, on mismatch,
    re-downloads once) when `expected_sha256` is given.
    """
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists():
        if expected_sha256 is not None:
            if sha256_file(dest) == expected_sha256:
                if not quiet:
                    print(f"  have    {dest.name}")
                return dest
            print(f"  RE-FETCH {dest.name}: checksum mismatch", file=sys.stderr)
            dest.unlink()
        else:
            # No checksum to check against, so at least check the length: a file left short by an
            # earlier interrupted run must not be quietly accepted as complete on the next one.
            upstream = remote_size(url)
            if upstream is None or upstream == dest.stat().st_size:
                if not quiet:
                    print(f"  have    {dest.name}")
                return dest
            print(f"  RE-FETCH {dest.name}: {dest.stat().st_size} bytes on disk, {upstream} upstream", file=sys.stderr)
            dest.unlink()

    partial = dest.with_suffix(dest.suffix + ".part")
    have = partial.stat().st_size if partial.exists() else 0
    headers = {"Range": f"bytes={have}-"} if have else {}

    with urllib.request.urlopen(_request(url, headers), timeout=TIMEOUT_S) as response:
        resuming = response.status == 206
        if have and not resuming:  # server ignored the range; start over rather than corrupt
            have = 0
        total = response.headers.get("Content-Length")
        total = int(total) + have if total else None
        mode = "ab" if resuming and have else "wb"
        done = have
        with partial.open(mode) as out:
            while block := response.read(CHUNK):
                out.write(block)
                done += len(block)
                if not quiet and total:
                    pct = 100 * done / total
                    print(f"\r  {dest.name}: {done/2**20:8.1f} MiB ({pct:5.1f}%)", end="", flush=True)
    if total is not None and done != total:
        # A connection that closes early does not always raise: without this check a truncated
        # WAV would be renamed into place and silently score as if it were the whole meeting.
        # The .part file is kept so the next run resumes rather than starting over.
        raise RuntimeError(f"{url}: got {done} of {total} bytes (connection closed early); re-run to resume")
    if not quiet:
        print(f"\r  fetched {dest.name}: {done/2**20:.1f} MiB{' ':20}")

    if expected_sha256 is not None:
        actual = sha256_file(partial)
        if actual != expected_sha256:
            partial.unlink()
            raise RuntimeError(f"{url}: sha256 {actual} != expected {expected_sha256}")
    partial.replace(dest)
    return dest


class HttpFile:
    """Minimal seekable, read-only file object over an HTTP resource that supports byte ranges.

    Enough of the interface for `zipfile` (`read`, `seek`, `tell`, `seekable`). Reads are served
    from a single forward-growing window so that `zipfile`'s pattern -- seek to a local header,
    read a compressed member sequentially -- costs one request per member rather than one per
    small read.
    """

    def __init__(self, url: str, *, window: int = 4 << 20) -> None:
        self.url = url
        self._window = window
        self._pos = 0
        self._buf = b""
        self._buf_start = 0
        size = remote_size(url)
        if size is None:
            raise RuntimeError(f"{url}: server did not report Content-Length; cannot range-read")
        self.size = size

    def seekable(self) -> bool:
        return True

    def readable(self) -> bool:
        return True

    def tell(self) -> int:
        return self._pos

    def seek(self, offset: int, whence: int = os.SEEK_SET) -> int:
        base = {os.SEEK_SET: 0, os.SEEK_CUR: self._pos, os.SEEK_END: self.size}[whence]
        self._pos = max(0, min(self.size, base + offset))
        return self._pos

    def _fetch(self, start: int, length: int) -> bytes:
        end = min(self.size, start + length) - 1
        if end < start:
            return b""
        request = _request(self.url, {"Range": f"bytes={start}-{end}"})
        with urllib.request.urlopen(request, timeout=TIMEOUT_S) as response:
            if response.status != 206:
                raise RuntimeError(f"{self.url}: server ignored Range (status {response.status})")
            return response.read()

    def read(self, size: int = -1) -> bytes:
        if size is None or size < 0:
            size = self.size - self._pos
        size = min(size, self.size - self._pos)
        if size <= 0:
            return b""
        buf_end = self._buf_start + len(self._buf)
        if not (self._buf_start <= self._pos and self._pos + size <= buf_end):
            self._buf_start = self._pos
            self._buf = self._fetch(self._pos, max(size, self._window))
        offset = self._pos - self._buf_start
        data = self._buf[offset : offset + size]
        self._pos += len(data)
        return data

    def close(self) -> None:
        self._buf = b""


def open_remote_zip(url: str, *, window: int = 4 << 20) -> zipfile.ZipFile:
    """A `ZipFile` reading `url` over range requests -- `.namelist()`, `.getinfo()` and
    `.open(member)` all work while transferring only the bytes actually touched, plus at most
    `window` bytes of read-ahead per seek."""
    return zipfile.ZipFile(HttpFile(url, window=window))


def extract_members(zf: zipfile.ZipFile, members: dict[str, Path]) -> list[Path]:
    """Extracts `{member name: destination}`, skipping any destination that already exists at the
    member's size. Destinations are named by the caller rather than derived from the archive, so
    a re-run recognises what it already has even when the archive's own paths are unwieldy."""
    written = []
    for name, out in members.items():
        info = zf.getinfo(name)
        if out.exists() and out.stat().st_size == info.file_size:
            print(f"  have    {out.name}")
            written.append(out)
            continue
        out.parent.mkdir(parents=True, exist_ok=True)
        partial = out.with_suffix(out.suffix + ".part")
        with zf.open(info) as src, partial.open("wb") as dst:
            shutil.copyfileobj(src, dst, CHUNK)
        partial.replace(out)
        print(f"  fetched {out.name}: {info.file_size/2**20:.1f} MiB")
        written.append(out)
    return written


def write_checksums(paths: list[Path], sums_path: Path) -> None:
    """`sha256sum`-format manifest, the same standard `data/ami/SHA256SUMS.txt` already follows."""
    existing = {}
    if sums_path.exists():
        for line in sums_path.read_text().splitlines():
            if line.strip():
                digest, name = line.split(maxsplit=1)
                existing[name.strip()] = digest
    for path in paths:
        existing[path.name] = sha256_file(path)
    sums_path.write_text("".join(f"{d}  {n}\n" for n, d in sorted(existing.items())))
