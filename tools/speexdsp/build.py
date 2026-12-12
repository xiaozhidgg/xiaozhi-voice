"""Rebuild and compare the bundled SpeexDSP denoisers. Python 3.12+, Zig 0.14.1."""

import argparse
import ctypes
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

RESOURCES = Path(__file__).resolve().parents[2] / "audio/src/main/resources/xiaozhi/speexdsp"
COMMIT = "1b28a0f61bc31162979e1f26f3981fc3637095c8"  # xiph/speexdsp SpeexDSP-1.2.1
SOURCE = f"https://codeload.github.com/xiph/speexdsp/tar.gz/{COMMIT}"
SHA256 = "59a53188f6d6ca2b48752f533523986a0604d2526eb50789b8fb09aa6b12645f"
SOURCES = [f"libspeexdsp/{name}.c" for name in ("preprocess", "filterbank", "fftwrap", "smallft")]
HEADERS = [f"libspeexdsp/{name}.h" for name in (
    "arch", "fftwrap", "filterbank", "math_approx", "os_support", "smallft"
)] + [f"include/speex/{name}.h" for name in ("speexdsp_types", "speex_echo", "speex_preprocess")]
MAC_FLAGS = ["-fPIC", "-Wl,-install_name,@rpath/libspeexdsp.dylib"]
TARGETS = {
    "windows-x64": ("x86_64-windows-gnu", "speexdsp.dll", []),
    "linux-x64": ("x86_64-linux-gnu.2.17", "libspeexdsp.so", ["-fPIC", "-Wl,-z,defs"]),
    "macos-arm64": ("aarch64-macos.11.0", "libspeexdsp.dylib", MAC_FLAGS),
    "macos-x64": ("x86_64-macos.11.0", "libspeexdsp.dylib", MAC_FLAGS),
}

WRAPPER = r"""
#include <stddef.h>
#include "speex/speex_preprocess.h"
#include "speex/speex_echo.h"
#include "libspeexdsp/arch.h"

#ifdef _WIN32
#define XZ_API __declspec(dllexport)
#else
#define XZ_API __attribute__((visibility("default")))
#endif

/* preprocess.c references this even without an echo canceller. We never
   attach an echo state, so there is no need to link the MDF module. */
void speex_echo_get_residual(SpeexEchoState *st, spx_word32_t *out, int len) {
    (void)st;
    for (int i = 0; i < len; ++i) out[i] = 0;
}

XZ_API void *xz_create(void) {
    SpeexPreprocessState *st = speex_preprocess_state_init(480, 48000);
    if (!st) return NULL;
    spx_int32_t on = 1, off = 0, suppress = -12, vad = 1;
    if (speex_preprocess_ctl(st, SPEEX_PREPROCESS_SET_DENOISE, &on) ||
        speex_preprocess_ctl(st, SPEEX_PREPROCESS_SET_NOISE_SUPPRESS, &suppress) ||
        /* VAD defaults to off. Even SET_VAD(0) warns in 1.2.1. */
        speex_preprocess_ctl(st, SPEEX_PREPROCESS_GET_VAD, &vad) || vad ||
        speex_preprocess_ctl(st, SPEEX_PREPROCESS_SET_AGC, &off) ||
        speex_preprocess_ctl(st, SPEEX_PREPROCESS_SET_DEREVERB, &off) ||
        speex_preprocess_ctl(st, SPEEX_PREPROCESS_SET_ECHO_STATE, NULL)) {
        speex_preprocess_state_destroy(st);
        return NULL;
    }
    return st;
}

XZ_API void xz_process(void *state, short *pcm) {
    if (state && pcm) speex_preprocess_run(state, pcm);
}

XZ_API void xz_destroy(void *state) {
    if (state) speex_preprocess_state_destroy(state);
}
"""


def extract(directory, archive):
    if archive is None:
        archive = directory / "source.tar.gz"
        subprocess.run(["curl", "-fsSL", "--retry", "2", "--max-time", "60",
                        SOURCE, "-o", archive], check=True)
    data = archive.read_bytes()
    if hashlib.sha256(data).hexdigest() != SHA256:
        raise SystemExit("SpeexDSP archive SHA-256 mismatch; refusing to extract")
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        tar.extractall(directory, filter="data")
    source = directory / f"speexdsp-{COMMIT}"
    if (source / "COPYING").read_text() != (RESOURCES / "LICENSE.txt").read_text():
        raise SystemExit("Bundled license differs from upstream COPYING")
    notices = (RESOURCES / "THIRD-PARTY.txt").read_text(encoding="utf-8")
    for path in SOURCES + HEADERS:
        header = (source / path).read_text(encoding="utf-8").split("\n#", 1)[0].rstrip()
        if f"{path}\n{header}" not in notices:
            raise SystemExit(f"Missing or changed notice for {path}")

    config = source / "include/speex/speexdsp_config_types.h"
    types = config.with_suffix(".h.in").read_text()
    for name, value in {"INCLUDE_STDINT": "#include <stdint.h>", "SIZE16": "int16_t",
                        "USIZE16": "uint16_t", "SIZE32": "int32_t", "USIZE32": "uint32_t"}.items():
        types = types.replace(f"@{name}@", value)
    config.write_text(types, encoding="ascii")
    (source / "xz.c").write_text(WRAPPER, encoding="ascii")
    return source


def smoke(path):
    lib = ctypes.CDLL(str(path))
    lib.xz_create.argtypes, lib.xz_create.restype = [], ctypes.c_void_p
    lib.xz_process.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_short)]
    lib.xz_process.restype = None
    lib.xz_destroy.argtypes, lib.xz_destroy.restype = [ctypes.c_void_p], None
    state = lib.xz_create()
    if not state:
        raise SystemExit("xz_create failed")
    try:
        output = []
        for i in range(8):
            frame = (ctypes.c_short * 480)()
            if i == 4:
                frame[127] = 16000
            lib.xz_process(state, frame)
            output.extend(frame)
        peak = max(range(len(output)), key=lambda j: abs(output[j]))
        delay = peak - (4 * 480 + 127)
        if delay != 480 or not output[peak] or any(output[:4 * 480]):
            raise SystemExit(f"Unexpected silence/impulse response: delay={delay}, peak={output[peak]}")
        print(f"{path.name}: silence OK, delay={delay} samples, peak={output[peak]}")
    finally:
        lib.xz_destroy(state)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", default="zig", help="path to a verified Zig executable")
    parser.add_argument("--archive", type=Path, help="local pinned source tar.gz (offline)")
    parser.add_argument("--target", action="append", choices=TARGETS, help="default: all")
    parser.add_argument("--install", action="store_true", help="replace resources instead of comparing")
    parser.add_argument("--smoke", choices=TARGETS, help="only test an installed native library on its host OS")
    args = parser.parse_args()
    if args.smoke:
        if args.install or args.target or args.archive:
            parser.error("--smoke is a standalone test")
        return smoke(RESOURCES / args.smoke / TARGETS[args.smoke][1])
    zig = shutil.which(args.zig)
    if not zig or subprocess.check_output([zig, "version"], text=True).strip() != "0.14.1":
        raise SystemExit("Expected Zig 0.14.1; see SPEEXDSP-NOTICE.md")
    zig = Path(zig).resolve()
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        env = dict(os.environ, ZIG_GLOBAL_CACHE_DIR=str(root / "cache"),
                   ZIG_LOCAL_CACHE_DIR=str(root / "cache-local"))
        source = extract(root, args.archive)
        for platform in args.target or TARGETS:
            triple, filename, flags = TARGETS[platform]
            subprocess.run([
                zig, "cc", "-target", triple, "-O3", "-std=gnu99", "-DFLOATING_POINT",
                "-DUSE_SMALLFT", "-DEXPORT=", "-Iinclude",
                "-fvisibility=hidden", "-shared", "-s", *flags, *SOURCES, "xz.c", "-lm", "-o", filename,
            ], cwd=source, env=env, check=True)
            output = source / filename
            binary = output.read_bytes()
            print(hashlib.sha256(binary).hexdigest(), f"{platform}/{filename}", flush=True)
            dest = RESOURCES / platform / filename
            if args.install:
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(output, dest)
            elif binary != dest.read_bytes():
                raise SystemExit(f"Rebuilt {platform} differs from bundled resource")
            output.unlink()  # The next target may use the same filename.


if __name__ == "__main__":
    main()
