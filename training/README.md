# Original training and export code

This publication preserves the selected v0.8.0 models and their original experiment code. Training was not re-run during publication. Run `python3 tools/fetch_release_files.py` first to restore the large checkpoints from the public, hash-verified source ZIP.

## YOLO + logo retrieval

The original code, shared initialization and comparison checkpoints are in `outputs/yolo_logo_comparison_2026-11-29/package/`. Prepare its expected input layout, then run:

```bash
python3 tools/prepare_training_inputs.py
python3 outputs/yolo_logo_comparison_2026-11-29/package/code/logo_experiment.py \
  --root outputs/yolo_logo_comparison_2026-11-29/package \
  --output runs/yolo-new-run
```

This script requires a CUDA GPU and intentionally stops if none is available. Original environment: Tesla T4, Torch 2.14.1+cu130, Torchvision 0.29.1+cu130, Ultralytics 8.4.220, open_clip_torch 4.2.2. Environment, seed, schedule and selection rules are preserved in the selected result `config.json`. The output directory must be new. Upstream COCO/CLIP/ImageNet initialization may download on first use.

## VisualPhishNet teacher comparison and distillation

First extract `ScreenMatch-0.8.0-models.zip` at the repository root to install the converted teacher checkpoint. Then:

```bash
python3 training/compare_visualphishnet.py \
  --root . --output runs/teacher-comparison-new-run \
  --data70 datasets/mobile70_2026-11-24 \
  --data140 datasets/mobile140_2026-11-24 \
  --weights external/visualphishnet/visualphishnet.pt
```

Original environment: Python 3.10.13, Torch 2.1.2, Torchvision 0.16.2, TITAN Xp GPU. The archived source imports open_clip_torch, NumPy, Pillow and scikit-image. Exact recorded model-selection configuration and metrics are in `outputs/visualphishnet_comparison_2026-11-28/`. The script compares CLIP and VisualPhishNet teachers; the selected VP student is the one deployed in the APK. Results may vary with environment and GPU; no fresh-training equivalence claim is made.

## Export

`android-screenmatch/tools/prepare_logo_assets.py` preserves the original YOLO/student ONNX export and verification logic and expects the original `outputs/...` paths retained here. `outputs/android_vpstudent_comparison_2026-11-29/prepare_benchmark.py` preserves the VP export/isolated-app experiment. It also expects benchmark fixtures/results from that experiment; use the already exported and hash-verified runtime assets for normal Android builds. The full historical benchmark workspace is not required to build the published app.

Experiment notebooks with personal session/output metadata, developer-machine settings, signing keys and caches are not distributed. The executable training code is provided as Python files. Existing third-party licenses are preserved in the Android assets and external teacher folder.
