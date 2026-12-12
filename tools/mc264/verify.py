"""Validate all 26.4 artifacts against the compiled classes, not just their filenames."""
from pathlib import Path
import hashlib
import json
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[2] / 'build' / 'port264'
DIST = ROOT / 'dist'
manifest = (DIST / 'SHA256SUMS.txt').read_text('ascii').splitlines()
assert len(manifest) == 3
loaders = set()
for line in manifest:
    digest, name = line.split('  ')
    loader = name.split('-')[2]
    assert loader in ('fabric', 'forge', 'neoforge') and loader not in loaders
    loaders.add(loader)
    path = DIST / name
    assert hashlib.sha256(path.read_bytes()).hexdigest() == digest
    with zipfile.ZipFile(path) as jar:
        assert jar.testzip() is None
        names = set(jar.namelist())
        assert len(names) == len(jar.namelist())
        expected = {}
        for root in [ROOT / 'classes', ROOT / loader / 'compiled']:
            for source in root.rglob('*.class'):
                expected[source.relative_to(root).as_posix()] = source.read_bytes()
        assert set(expected) == {k for k in names if k.startswith('com/xiaozhi/') and k.endswith('.class')}
        for k, binary in expected.items():
            assert jar.read(k) == binary and int.from_bytes(binary[6:8], 'big') == 69, k
        version = jar.read('xiaozhi-voice-version.txt').decode().strip()
        assert name == f'xiaozhi-voice-{loader}-26.4-{version}.jar'
        if loader == 'fabric':
            meta = json.loads(jar.read('fabric.mod.json'))
            assert meta['version'] == version and meta['depends']['minecraft'] == '26.4'
            for group in ('main', 'client'):
                for cls in meta['entrypoints'][group]:
                    assert cls.replace('.', '/')+'.class' in names
        else:
            meta_path = 'META-INF/'+('neoforge.' if loader == 'neoforge' else '')+'mods.toml'
            meta = tomllib.loads(jar.read(meta_path).decode())
            mod = meta['mods'][0]
            assert mod['modId'] == 'xiaozhi_voice' and mod['version'] == version
            deps = {x['modId']: x['versionRange'] for x in meta['dependencies'][mod['modId']]}
            assert deps['minecraft'] == '[26.4]' and loader in deps
        for locale in ('zh_cn', 'en_us'):
            assert json.loads(jar.read('assets/xiaozhi-voice/lang/'+locale+'.json'))['key.category.xiaozhi-voice.voice']
        icon = meta['icon'] if loader == 'fabric' else mod['logoFile']
        assert icon == 'assets/xiaozhi-voice/icon.png'
        assert jar.read(icon) == (ROOT.parents[1] / 'common-mc/src/main/resources' / icon).read_bytes()
        assert sum(k.endswith('.png') for k in names) >= 15
        assert sum(k.endswith(('.dll', '.so', '.dylib')) for k in names) == 14
        assert len([k for k in names if k.startswith('META-INF/licenses/')]) >= 5
        print(loader, len(expected), 'classes, metadata, assets, natives, CRC and SHA256 OK')
