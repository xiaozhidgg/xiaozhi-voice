"""Fetch compile-only API jars; MC and its libraries are provided separately.
Versions: net.neoforged:neoforge:26.4.0.23-beta POM, NeoForm 26.4-1.
"""
import hashlib
import subprocess
import zipfile
from pathlib import Path

REPO = 'https://maven.neoforged.net/releases/'
LIBS = Path(__file__).resolve().parent / 'libs'
ARTIFACTS = [
    'net.neoforged:neoforge:26.4.0.23-beta:universal',
    'net.neoforged.fancymodloader:loader:13.0.0',
    'net.neoforged:bus:8.0.5',
    'net.neoforged:mergetool:2.0.7:api',
]


def fetch(coordinate):
    group, artifact, version, *classifier = coordinate.split(':')
    name = '-'.join([artifact, version, *classifier]) + '.jar'
    url = f"{REPO}{group.replace('.', '/')}/{artifact}/{version}/{name}"
    target = LIBS / name
    cmd = ['curl.exe', '-fLsS', '--retry', '3']
    expected = subprocess.check_output(cmd + [url + '.sha256'], text=True).split()[0]
    if not target.exists() or hashlib.sha256(target.read_bytes()).hexdigest() != expected:
        temp = target.with_suffix('.part')
        subprocess.run(cmd + [url, '-o', str(temp)], check=True)
        if hashlib.sha256(temp.read_bytes()).hexdigest() != expected or not zipfile.is_zipfile(temp):
            raise ValueError(f'Invalid artifact: {coordinate}')
        temp.replace(target)
    print(coordinate, expected, flush=True)


if __name__ == '__main__':
    LIBS.mkdir(parents=True, exist_ok=True)
    for gav in ARTIFACTS:
        fetch(gav)
