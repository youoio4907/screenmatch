# Datasets

- `mobile70_2026-11-24`: 70 original mobile-web screenshots; train 42 / validation 14 / test 14.
- `mobile140_2026-11-24`: the original 70 plus 70 additional screenshots; train 88 / validation 24 / old test 14 / new test 14.
- There are **140 unique original images**, not 210 independent images. Two viewport widths of a page remain in the same split.
- Brands: Naver, Police ECRM, NHIS, Government24, CJ Logistics, and other normal websites.
- Original screenshot bytes, image IDs, SHA-256 and train/validation/test assignments are preserved. Temporary session/nonce/token query parameters are removed from public metadata; metadata file hashes therefore differ from the original experiment manifests.
- YOLO boxes and annotation rules: `outputs/yolo_logo_comparison_2026-11-29/package/logo_annotations.json` at repository root. They cover 112 training/validation screenshots. These are initial assistant-reviewed primary-logo boxes, not independently audited human ground truth.

[Download dataset archive](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0-datasets.zip). The archive also includes the logo annotations.

These are screenshots of public websites, with no real phishing examples. They do not include a browser address bar and cannot measure end-to-end phishing or address-bar OCR accuracy. Existing dataset README files retain collection provenance and limitations. Rights in website content and trademarks belong to their owners; publication does not assign a new open-data license to them.

Run `python3 tools/verify_publication.py` at the repository root to check image hashes, split isolation and deployed checkpoint hashes. Newer Android/Government24 collection experiments from 2026-11-30 are not part of the v0.8.0 training inputs.
