"""Download and verify the optional VisualPhishNet training teacher."""
import hashlib
import json
import urllib.request
from pathlib import Path

root = Path(__file__).resolve().parents[1]
record = json.loads((root / 'publication/teacher-files.json').read_text())
target = root / record['output']
if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == record['sha256']:
    print('VisualPhishNet teacher already verified')
else:
    target.parent.mkdir(parents=True, exist_ok=True)
    cache = target.parent / '.download-cache'
    cache.mkdir(exist_ok=True)
    for part in record['parts']:
        path = cache / part['name']
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != part['sha256']:
            print('Downloading ' + part['name'], flush=True)
            with urllib.request.urlopen(record['base_url'] + part['name'], timeout=120) as response:
                data = response.read()
            if len(data) != part['size'] or hashlib.sha256(data).hexdigest() != part['sha256']:
                raise ValueError('Downloaded teacher part failed verification')
            path.write_bytes(data)
    data = b''.join((cache / p['name']).read_bytes() for p in record['parts'])
    if len(data) != record['size'] or hashlib.sha256(data).hexdigest() != record['sha256']:
        raise ValueError('Combined teacher failed verification')
    temporary = target.with_suffix('.pt.download')
    temporary.write_bytes(data)
    temporary.replace(target)
    print('VisualPhishNet teacher restored and verified')
