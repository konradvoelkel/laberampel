"""onnxruntime's telemetry stays off in this harness (DEVELOPMENT_PLAN.md §59).

Both cases run in a child process whose environment has the switch removed and whose HOME is an
empty temporary directory, so they test what the package does on its own and never touch the
real home directory.

What these cannot contain is their own negative control: a run *without* the switch initialises
the SDK for real, on a machine with a network. That run was made once by hand with networking cut
off (`unshare -r -n`), and left `.cache/Microsoft/DeveloperTools/.onnxruntime/onnxruntime.db` and
`deviceid` in the temporary home; §59 has it.
"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

SRC = Path(__file__).resolve().parents[1] / "src"
SWITCH = "ORT_DISABLE_TELEMETRY"


def run_child(code: str, home: Path) -> subprocess.CompletedProcess[str]:
    env = {k: v for k, v in os.environ.items() if k != SWITCH and not k.startswith("XDG_")}
    env.update(HOME=str(home), PYTHONPATH=str(SRC))
    return subprocess.run([sys.executable, "-c", code], env=env, capture_output=True, text=True, check=True)


def test_importing_the_package_sets_the_switch(tmp_path: Path) -> None:
    out = run_child(f"import os, laberampel_research; print(os.environ.get('{SWITCH}'))", tmp_path)
    assert out.stdout.strip() == "1"


def test_a_vad_run_leaves_nothing_in_the_home_directory(tmp_path: Path) -> None:
    code = (
        "import numpy as np\n"
        "from laberampel_research.vad_silero import FrameSize, Mode, SampleRate, VadSilero\n"
        "vad = VadSilero(sample_rate=SampleRate.SAMPLE_RATE_16K, frame_size=FrameSize.FRAME_SIZE_512,\n"
        "                mode=Mode.NORMAL, speech_duration_ms=50, silence_duration_ms=300)\n"
        "for _ in range(8):\n"
        "    vad.is_speech(np.zeros(512, dtype=np.int16))\n"
        "vad.close()\n"
        "print('ran')\n"
    )
    out = run_child(code, tmp_path)
    assert out.stdout.strip() == "ran"
    left_behind = sorted(str(p.relative_to(tmp_path)) for p in tmp_path.rglob("*") if p.is_file())
    assert left_behind == [], f"a run of the VAD wrote into HOME: {left_behind}"
