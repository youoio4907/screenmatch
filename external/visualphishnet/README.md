# VisualPhishNet teacher

The converted teacher checkpoint is distributed in four release assets named `VisualPhishNet-teacher.pt.part01` through `part04`. Run `python3 tools/fetch_visualphishnet_teacher.py` from the repository to download and hash-verify each part and restore `external/visualphishnet/visualphishnet.pt`. The APK uses the small distilled student, not this teacher. The downloader and manifest are also included in `ScreenMatch-0.8.0-models.zip`.

Original source and checkpoint attribution are in `provenance.json`; the upstream CC0 notice is preserved. SHA-256 of the converted teacher: `870b8c2c281feebce6a21ae3ec4735d8bc57570e671ab45c9738426e06891bf9`.
