# Models for ScreenMatch 0.8.0

| Component | Deployed file | Original checkpoint |
|---|---|---|
| YOLO11n primary-logo detector | `android-screenmatch/app/src/main/assets/logo_detector.onnx` | `outputs/yolo_logo_comparison_2026-11-29/results_20261129_112704/detector/weights/best.pt` |
| CLIP-distilled MobileNetV3-Small logo retriever | `android-screenmatch/app/src/main/assets/logo_student.onnx` | `outputs/yolo_logo_comparison_2026-11-29/results_20261129_112704/logo/stage140/student_fp32.pt` |
| VisualPhishNet-distilled MobileNetV3-Small screenshot retriever | `android-screenmatch/app/src/main/assets/vp_student.onnx` | `outputs/visualphishnet_comparison_2026-11-28/visualphishnet/stage140/student_fp32.pt` |

The APK's `logo_model_info.json` and `vp_model_info.json` specify preprocessing, reference counts, thresholds and hashes. ONNX files, reference vectors and gallery thumbnails are committed with the Android source so a clone can build without downloading model assets. The large trained checkpoints are in the public full-source ZIP and restored by `python3 tools/fetch_release_files.py`; selection records are committed; they have not been retrained or quantized for this publication.

[Download the model bundle](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0-models.zip) and extract it at the repository root. It contains deployed ONNX models, selected training checkpoints and reference databases. The optional 68 MB converted VisualPhishNet teacher is published separately in four parts to keep individual downloads small. Run `python3 tools/fetch_visualphishnet_teacher.py` to download, verify and combine it. The script and part manifest are also included in the model ZIP. Original teacher provenance and notices are in `external/visualphishnet/` and the APK licenses folder. CLIP/ImageNet upstream weights are downloaded by the original training libraries.

YOLO's 24 and VP's 30 reference prototypes use training images only. These are brand-identification experiments on a small dataset, not an evaluation of real phishing detection accuracy. Third-party models retain their respective notices/licenses; no new blanket license is applied to them.
