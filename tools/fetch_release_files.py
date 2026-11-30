"""Restore large training checkpoints from the verified, public full-source archive."""
import hashlib, io, json, urllib.request, zipfile
from pathlib import Path
root=Path(__file__).resolve().parents[1]
record=json.loads((root/"publication/release-files.json").read_text())
missing=[]
for name,digest in record["files"].items():
    target=root/name
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest()==digest:continue
    missing.append(name)
if missing:
    print("Downloading the public source archive to restore training checkpoints...")
    with urllib.request.urlopen(record["archive_url"],timeout=120) as response: data=response.read()
    assert hashlib.sha256(data).hexdigest()==record["archive_sha256"], "Archive hash mismatch"
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for name in missing:
            target=(root/name).resolve()
            assert root in target.parents, "Invalid checkpoint path"
            content=archive.read(record["archive_prefix"]+name)
            assert hashlib.sha256(content).hexdigest()==record["files"][name], name
            target.parent.mkdir(parents=True,exist_ok=True)
            target.write_bytes(content)
print(f"Training checkpoints verified; restored {len(missing)} files")
