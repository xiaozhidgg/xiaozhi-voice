"""Fetch compile-only Fabric jars for Minecraft 26.4 (run with Python 3).
Runtime mods require Fabric Loader and the full Fabric API, not these extracted modules.
"""
from hashlib import sha256
from pathlib import Path
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
LIBS = ROOT / 'libs'
MAVEN = 'https://maven.fabricmc.net'
API = 'net.fabricmc.fabric-api:fabric-api:0.169.3+26.4'
LOADER = 'net.fabricmc:fabric-loader:0.20.1'
# net.fabricmc.fabric-api modules bundled in the pinned API distribution.
MODULES = {
    'fabric-api-base': '2.1.2+59cb0b3b72',
    'fabric-command-api-v2': '4.0.4+0d7d78ed72',
    'fabric-key-mapping-api-v1': '2.1.4+4382210272',
    'fabric-lifecycle-events-v1': '4.1.15+766e951b72',
    'fabric-networking-api-v1': '6.4.9+baf6b6fc72',
    'fabric-rendering-v1': '30.0.3+766e951b72',
    'fabric-screen-api-v1': '6.0.8+766e951b72',
}


def fetch(coordinate, digest, dest):
    group, artifact, version = coordinate.split(':')
    jar = dest / f'{artifact}-{version}.jar'
    url = f"{MAVEN}/{group.replace('.', '/')}/{artifact}/{version}/{jar.name}"
    if not jar.exists() or sha256(jar.read_bytes()).hexdigest() != digest:
        tmp = jar.with_suffix('.jar.part')
        subprocess.run(['curl.exe', '-fLsS', '--retry', '3', url, '-o', str(tmp)], check=True)
        if sha256(tmp.read_bytes()).hexdigest() != digest:
            raise ValueError(f'SHA-256 mismatch: {coordinate}')
        tmp.replace(jar)
    print(coordinate)
    return jar


if __name__ == '__main__':
    LIBS.mkdir(exist_ok=True)
    fetch(LOADER, 'd0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad', LIBS)
    api = fetch(API, '53b9c4db99453483854381d6147f1ae4865aed50c348a38c3108765e04cdf926', ROOT)
    with ZipFile(api) as bundle:
        for name, version in MODULES.items():
            jar = LIBS / f'{name}-{version}.jar'
            jar.write_bytes(bundle.read(f'META-INF/jars/{jar.name}'))
            print(f'net.fabricmc.fabric-api:{name}:{version}')
