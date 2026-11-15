"""Laberampel research harness.

Importing this package switches onnxruntime's telemetry off, before any session can exist
(DEVELOPMENT_PLAN.md §59). From 1.29.0 on, onnxruntime's Linux, macOS and Android builds carry
Microsoft's 1DS telemetry SDK, on by default. On Android the app has no network permission and
two locks (§58); on the machine this harness runs on there is a network, and an unguarded run of
onnxruntime 1.32.0 was measured to create `~/.cache/Microsoft/DeveloperTools/.onnxruntime/` with a
device identifier and an event database queued for upload.

`ORT_DISABLE_TELEMETRY=1` is the switch onnxruntime's `docs/Privacy.md` calls complete: it is read
when the runtime initialises (not when the module is imported), and with it set neither uploader
nor events nor identifier are created. Every module and script here imports this package before
it builds a session, so setting it here covers them all; `tests/test_telemetry_switch.py` checks
both the variable and the empty home directory.
"""

import os

os.environ["ORT_DISABLE_TELEMETRY"] = "1"
