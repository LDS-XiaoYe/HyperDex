from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
with ZipFile('build/HyperDex-1.3.0.zip','w',ZIP_DEFLATED) as z:
    for f in sorted(Path('module').iterdir()):
        z.writestr(f.name,f.read_bytes().replace(b'\r\n',b'\n'))
    z.write('build/index.jar','index.jar')
    for arch in ('aarch64', 'x86_64'):
        z.write(f'build/hyperdex-{arch}', f'hyperdex-{arch}')
