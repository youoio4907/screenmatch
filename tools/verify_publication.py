"""Verify published screenshots, split isolation and exact deployed model checkpoints."""
import hashlib, json
from pathlib import Path
root = Path(__file__).resolve().parents[1]
for count in (70, 140):
    base = root / f"datasets/mobile{count}_2026-11-24"
    rows = [json.loads(line) for line in (base / "manifest.jsonl").read_text().splitlines()]
    assert len(rows) == count
    groups = {}
    for row in rows:
        data = (base / row["file"]).read_bytes()
        assert hashlib.sha256(data).hexdigest() == row["sha256"], row["file"]
        group = row.get("capture_group", row.get("source_id"))
        assert group not in groups or groups[group] == row["split"], group
        groups[group] = row["split"]
    print(f"mobile{count}: {len(rows)} images and split groups verified")
record = json.loads((root / "publication/data-publication.json").read_text())
for name, expected in record["deployed_checkpoint_hashes_verified"].items():
    assert hashlib.sha256((root / name).read_bytes()).hexdigest() == expected, name
manifest = json.loads((root / "publication/runtime-assets.json").read_text())
for name, expected in manifest.items():
    assert hashlib.sha256((root / "android-screenmatch/app/src/main/assets" / name).read_bytes()).hexdigest() == expected, name
print("Selected checkpoints, reference banks and all APK assets verified")
