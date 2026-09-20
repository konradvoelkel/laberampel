#!/usr/bin/env python3
"""Writes web/icons/icon.svg, icon-192.png and icon-512.png: the brand indigo (#332B5C) rounded
square with three bars in Okabe-Ito colours. Pure standard library (zlib + struct) so no
dependency is needed; re-run after changing the design."""

from __future__ import annotations

import struct
import zlib
from pathlib import Path

ICONS = Path(__file__).resolve().parents[1] / "icons"
BG = (0x33, 0x2B, 0x5C)
BARS = [((0xE6, 0x9F, 0x00), 0.78), ((0x56, 0xB4, 0xE9), 0.50), ((0x00, 0x9E, 0x73), 0.34)]

SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
<rect width="100" height="100" rx="22" fill="#332B5C"/>
<rect x="18" y="24" width="62" height="12" rx="6" fill="#E69F00"/>
<rect x="18" y="44" width="40" height="12" rx="6" fill="#56B4E9"/>
<rect x="18" y="64" width="27" height="12" rx="6" fill="#009E73"/>
</svg>
"""


def png(size: int) -> bytes:
    rows = []
    radius = size * 0.22
    for y in range(size):
        row = bytearray([0])
        for x in range(size):
            # rounded square mask
            dx = max(radius - x, x - (size - 1 - radius), 0)
            dy = max(radius - y, y - (size - 1 - radius), 0)
            inside = dx * dx + dy * dy <= radius * radius
            colour = BG if inside else None
            if inside:
                for i, (bar, frac) in enumerate(BARS):
                    top = size * (0.24 + 0.20 * i)
                    bottom = top + size * 0.12
                    left = size * 0.18
                    right = left + size * 0.62 * frac
                    if top <= y < bottom and left <= x < right:
                        colour = bar
            if colour is None:
                row += bytes((0, 0, 0, 0))
            else:
                row += bytes(colour) + b"\xff"
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw, 9))
        + chunk(b"IEND", b"")
    )


def main() -> None:
    ICONS.mkdir(exist_ok=True)
    (ICONS / "icon.svg").write_text(SVG)
    for size in (192, 512):
        (ICONS / f"icon-{size}.png").write_bytes(png(size))
    print("wrote", sorted(p.name for p in ICONS.iterdir()))


if __name__ == "__main__":
    main()
