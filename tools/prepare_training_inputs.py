"""Prepare the original YOLO experiment input layout from the public datasets."""
from pathlib import Path
import shutil
root = Path(__file__).resolve().parents[1]
package = root / "outputs/yolo_logo_comparison_2026-11-29/package"
for size in (70, 140):
    source = root / f"datasets/mobile{size}_2026-11-24"
    target = package / f"datasets/mobile{size}"
    shutil.copytree(source, target, dirs_exist_ok=True)
    print(f"Prepared {target.relative_to(root)}")
