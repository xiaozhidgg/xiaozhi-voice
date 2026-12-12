"""Rebuild and compare the bundled RNNoise libraries. Python 3.12+, Zig 0.14.1."""

import argparse
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

HERE = Path(__file__).resolve().parent
BUILD = HERE / "build"
RESOURCES = HERE.parents[1] / "audio/src/main/resources/xiaozhi/rnnoise"
COMMIT = "6cbfd53eb348a8d394e0757b4025c6ded34eb2b6"  # xiph/rnnoise v0.1.1
SOURCE = f"https://codeload.github.com/xiph/rnnoise/tar.gz/{COMMIT}"
SHA256 = "5900832175a507e1ee5d4d596ff2c2b3a4eb66c59d2a12d33095c79e673e953d"
SOURCES = [f"src/{name}.c" for name in (
    "denoise", "rnn", "rnn_data", "rnn_reader", "pitch", "kiss_fft", "celt_lpc"
)]
MAC_FLAGS = ["-fPIC", "-Wl,-install_name,@rpath/librnnoise.dylib"]
TARGETS = {
    "windows-x64": ("x86_64-windows-gnu", "rnnoise.dll", ["-DDLL_EXPORT", "-DWIN32"]),
    "linux-x64": ("x86_64-linux-gnu.2.17", "librnnoise.so", ["-fPIC"]),
    "macos-arm64": ("aarch64-macos.11.0", "librnnoise.dylib", MAC_FLAGS),
    "macos-x64": ("x86_64-macos.11.0", "librnnoise.dylib", MAC_FLAGS),
}


def extract(directory, archive):
    if archive is None:
        archive = directory / "source.tar.gz"
        subprocess.run(["curl", "-fsSL", "--retry", "2", "--max-time", "60",
                        SOURCE, "-o", archive], check=True)
    data = archive.read_bytes()
    if hashlib.sha256(data).hexdigest() != SHA256:
        raise SystemExit("RNNoise archive SHA-256 mismatch; refusing to extract")
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        tar.extractall(directory, filter="data")
    source = directory / f"rnnoise-{COMMIT}"
    if (source / "COPYING").read_text() != (RESOURCES / "LICENSE.txt").read_text():
        raise SystemExit("Bundled license differs from upstream COPYING")
    return source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", default="zig", help="path to a verified Zig executable")
    parser.add_argument("--archive", type=Path, help="local pinned source tar.gz (offline)")
    parser.add_argument("--target", action="append", choices=TARGETS, help="default: all")
    parser.add_argument("--install", action="store_true", help="replace resources instead of comparing")
    args = parser.parse_args()
    zig = shutil.which(args.zig)
    if not zig or subprocess.check_output([zig, "version"], text=True).strip() != "0.14.1":
        raise SystemExit("Expected Zig 0.14.1; see RNNOISE-NOTICE.md")
    zig = Path(zig).resolve()
    BUILD.mkdir(exist_ok=True)
    env = dict(os.environ, ZIG_GLOBAL_CACHE_DIR=str(BUILD / "cache"),
               ZIG_LOCAL_CACHE_DIR=str(BUILD / "cache-local"))
    with tempfile.TemporaryDirectory(dir=BUILD) as tmp:
        source = extract(Path(tmp), args.archive)
        for platform in args.target or TARGETS:
            triple, filename, flags = TARGETS[platform]
            subprocess.run([
                zig, "cc", "-target", triple, "-O3", "-std=gnu99", "-DRNNOISE_BUILD",
                *flags, "-Iinclude", "-fvisibility=hidden", "-shared", "-s",
                *SOURCES, "-lm", "-o", filename,
            ], cwd=source, env=env, check=True)
            output = source / filename
            binary = output.read_bytes()
            print(hashlib.sha256(binary).hexdigest(), f"{platform}/{filename}", flush=True)
            dest = RESOURCES / platform / filename
            if args.install:
                dest.parent.mkdir(parents=True, exist_ok=True)
                output.replace(dest)
            elif binary != dest.read_bytes():
                raise SystemExit(f"Rebuilt {platform} differs from bundled resource")
            else:
                output.unlink()  # The next target may use the same filename.


if __name__ == "__main__":
    main()
