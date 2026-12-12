"""Exercise the host RNNoise library with synthetic, memory-only input."""

import ctypes as c
import math
from pathlib import Path
import platform


ROOT = Path(__file__).resolve().parents[2] / "audio/src/main/resources/xiaozhi/rnnoise"
LIBRARIES = {
    ("Windows", "x64"): "windows-x64/rnnoise.dll",
    ("Linux", "x64"): "linux-x64/librnnoise.so",
    ("Darwin", "arm64"): "macos-arm64/librnnoise.dylib",
    ("Darwin", "x64"): "macos-x64/librnnoise.dylib",
}


def main():
    cpu = platform.machine().lower()
    host = platform.system(), {"amd64": "x64", "x86_64": "x64"}.get(cpu, cpu)
    if host not in LIBRARIES or c.sizeof(c.c_void_p) != 8:
        raise SystemExit(f"Expected a supported 64-bit host: {host}")
    lib = c.CDLL(str(ROOT / LIBRARIES[host]))
    lib.rnnoise_get_frame_size.argtypes = []
    lib.rnnoise_get_frame_size.restype = c.c_int
    lib.rnnoise_create.argtypes = [c.c_void_p]
    lib.rnnoise_create.restype = c.c_void_p
    lib.rnnoise_destroy.argtypes = [c.c_void_p]
    lib.rnnoise_destroy.restype = None
    lib.rnnoise_process_frame.argtypes = [c.c_void_p, c.POINTER(c.c_float), c.POINTER(c.c_float)]
    lib.rnnoise_process_frame.restype = c.c_float
    if lib.rnnoise_get_frame_size() != 480:
        raise SystemExit("Unexpected frame size")
    frame = c.c_float * 480
    tone = frame(*(10000 * math.sin(i * math.pi / 48) for i in range(480)))
    out = frame()
    state = lib.rnnoise_create(None)
    if not state:
        raise SystemExit("Failed to create state")
    try:
        for _ in range(20):
            vad = lib.rnnoise_process_frame(state, out, tone)
            if not (0 <= vad <= 1 and all(map(math.isfinite, out))):
                raise SystemExit("Invalid output or VAD")
        if not any(out):
            raise SystemExit("No output for test tone")
        print(f"{LIBRARIES[host]}: OK, 20 frames, last VAD={vad:.6f}")
    finally:
        lib.rnnoise_destroy(state)


if __name__ == "__main__":
    main()
