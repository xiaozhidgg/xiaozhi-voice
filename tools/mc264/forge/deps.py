"""Rebuild the Forge compile classpath: python build/port264/forge/deps.py.

Coordinates from net.minecraftforge:forge:26.4-67.0.4:userdev (config.json).
Only compile jars belong here, never the userdev archive or sources. Minecraft
and its own libraries are supplied separately under ../mc by the shared build.
"""
from hashlib import sha256
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parent / "libs"
REPO = "https://maven.minecraftforge.net"
ARTIFACTS = {
    "net.minecraftforge:forge:26.4-67.0.4:universal": "42c375c3c113e70772b89059b212e27773cacf61318364fb0adbbf1cbec7bccf",
    "net.minecraftforge:fmlcore:26.4-67.0.4": "a3749a3380afcc95b64ad3615b077bac8b31d43a6b41eb293adaffce3e68648a",
    "net.minecraftforge:fmlloader:26.4-67.0.4": "739b994b10e7e072b9c75cbadb4446966dba22c4948c87653ab5138213780dc0",
    "net.minecraftforge:javafmllanguage:26.4-67.0.4": "3eaf13d14b5972d57eb505fb881f2c410cf1372aecae42a024dfc99fca572925",
    "net.minecraftforge:eventbus:7.0.6": "88f9fa4da5cb6ea72ca2ff11e8ac15955bb00ddf3769eac1f2c6720ff890fd56",
    "net.minecraftforge:mergetool-api:1.0": "100f0c4d658b9dd73600ce4bb9c75657e0651f0f0f5e0b2f977f85d8f495350b",
    "net.minecraftforge:forgespi:8.0.0": "bd275f984edefa63769a752046587184ad8858767eb96e46ff58b3e03753c5e8",
    "net.minecraftforge:modlauncher:10.2.6": "7370c0a0d59b5bb8c52a04269616abf0e3a4909e21c2b4da8670ca252c2a0834",
    "net.minecraftforge:securemodules:2.2.24": "40cb1fa55f48e3812eb3f823019cf906d9995bc4c9015f3f8f28471315c2a656",
}


def fetch(coordinate, digest):
    group, artifact, version, *classifier = coordinate.split(":")
    name = "-".join([artifact, version, *classifier]) + ".jar"
    dest = ROOT / name
    if not dest.exists() or sha256(dest.read_bytes()).hexdigest() != digest:
        url = f"{REPO}/{group.replace('.', '/')}/{artifact}/{version}/{name}"
        part = dest.with_suffix(".jar.part")
        try:
            subprocess.run(["curl.exe", "-fLsS", "--retry", "3", url, "-o", str(part)], check=True)
            if sha256(part.read_bytes()).hexdigest() != digest:
                raise ValueError(f"SHA-256 mismatch: {name}")
            part.replace(dest)
        finally:
            part.unlink(missing_ok=True)
    print("SHA-256 OK", coordinate)


if __name__ == "__main__":
    ROOT.mkdir(parents=True, exist_ok=True)
    for coordinate, digest in ARTIFACTS.items():
        fetch(coordinate, digest)
