"""Export the selected YOLO + distilled retrieval models without retraining.

Keep the original 24 reference vectors and validation threshold. Generate
independent Python/ONNX fixtures for the Android preprocessing and inference tests.
"""
import hashlib
import json
import shutil
import sys
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image
import torch
from torch import nn
from torch.nn import functional as F
from torchvision.models import mobilenet_v3_small
from ultralytics import YOLO

PROJECT = Path(__file__).resolve().parents[2]
RUN = PROJECT / 'outputs/yolo_logo_comparison_2026-11-29/results_20261129_112704'
OUT = PROJECT / 'outputs/android_yolo_comparison_2026-11-29/export'
ASSETS = PROJECT / 'android-screenmatch/app/src/main/assets'
TEST = PROJECT / 'android-screenmatch/app/src/androidTest/assets/logo'
DATA = PROJECT / 'datasets/mobile140_2026-11-24'


class Student(nn.Module):
    def __init__(self):
        super().__init__()
        self.features = mobilenet_v3_small(weights=None).features
        self.pool = nn.AdaptiveAvgPool2d(1)
        self.projection = nn.Linear(576, 256)

    def forward(self, x):
        return F.normalize(self.projection(self.pool(self.features(x)).flatten(1)), dim=-1)


def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def tensor(im):
    a = np.asarray(im.resize((224, 224), Image.Resampling.BICUBIC), np.float32) / 255
    a = (a - np.array([.485, .456, .406], np.float32)) / np.array([.229, .224, .225], np.float32)
    return a.transpose(2, 0, 1)[None].copy()


def detector_tensor(im):
    w, h = im.size
    gain = min(640 / w, 640 / h)
    nw, nh = round(w * gain), round(h * gain)
    left, top = round((640 - nw) / 2 - .1), round((640 - nh) / 2 - .1)
    a = np.full((640, 640, 3), 114, np.uint8)
    a[top:top+nh, left:left+nw] = cv2.resize(np.asarray(im), (nw, nh), interpolation=cv2.INTER_LINEAR)
    return (a.astype(np.float32) / 255).transpose(2, 0, 1)[None].copy()


def main():
    torch.set_num_threads(2)
    OUT.mkdir(parents=True, exist_ok=True)
    TEST.mkdir(parents=True, exist_ok=True)
    (ASSETS / 'logo_gallery').mkdir(exist_ok=True)
    # Export next to a copy, leaving the trained experiment untouched.
    shutil.copy2(RUN / 'detector/weights/best.pt', OUT / 'logo_detector.pt')
    yolo = YOLO(str(OUT / 'logo_detector.pt'))
    detector_path = Path(yolo.export(format='onnx', imgsz=640, batch=1,
                                    opset=17, dynamic=False, simplify=False, nms=False, device='cpu'))
    shutil.copy2(detector_path, ASSETS / 'logo_detector.onnx')
    student = Student().eval()
    student.load_state_dict(torch.load(RUN / 'logo/stage140/student_fp32.pt',
                                      map_location='cpu', weights_only=True)['state_dict'])
    torch.onnx.export(student, torch.zeros(1, 3, 224, 224), ASSETS / 'logo_student.onnx',
                      input_names=['image'], output_names=['embedding'], opset_version=17)
    ref = np.load(RUN / 'logo/stage140/student_fp32_reference.npz', allow_pickle=False)
    vectors, labels, groups, brands = (ref[k] for k in ['embeddings', 'labels', 'groups', 'brands'])
    assert vectors.shape == (24, 256)
    vectors.astype('<f4').tofile(ASSETS / 'logo_vectors.bin')
    records = [json.loads(s) for s in (DATA / 'manifest.jsonl').read_text().splitlines()]
    annotations = {r['image_id']: r for r in json.loads((RUN / 'logo_annotations.json').read_text())['images']}
    gallery = []
    for group, label in zip(groups.tolist(), labels.tolist()):
        r = next(r for r in records if r['capture_group'] == group and r['split'] == 'train')
        box = annotations[r['image_id']]['boxes_xyxy'][0]
        with Image.open(DATA / r['file']) as im:
            crop = im.convert('RGB').crop(tuple(map(int, box)))
            crop.thumbnail((160, 160)); crop.save(ASSETS / 'logo_gallery' / f'{group}.png')
        gallery.append({'id': group, 'brand_id': str(brands[label]), 'label': label,
                        'brand_name': {'naver':'네이버','police':'경찰청','nhis':'국민건강보험공단','gov24':'정부24','cjlogistics':'CJ대한통운'}[str(brands[label])], 'page_type': r.get('page_type', ''),
                        'url': r['url'], 'thumbnail': f'logo_gallery/{group}.png', 'source_split': 'train'})
    (ASSETS / 'logo_gallery.json').write_text(json.dumps(gallery, ensure_ascii=False, indent=2))
    config = {'detector': 'YOLO11n identity_logo', 'detector_input': 640,
              'detector_confidence': .25, 'nms_iou': .5, 'max_detections': 5, 'crop_padding': .05,
              'student': 'CLIP-distilled MobileNetV3-Small', 'embedding_dimension': 256,
              'references': 24, 'brands': brands.tolist(), 'threshold': float(ref['threshold']),
              'detector_onnx_sha256': sha(ASSETS / 'logo_detector.onnx'),
              'student_onnx_sha256': sha(ASSETS / 'logo_student.onnx'),
              'detector_checkpoint_sha256': sha(RUN / 'detector/weights/best.pt'),
              'student_checkpoint_sha256': sha(RUN / 'logo/stage140/student_fp32.pt'),
              'reference_source_sha256': sha(RUN / 'logo/stage140/student_fp32_reference.npz'),
              'preprocessing': 'YOLO centered 640 letterbox, bilinear RGB/255; padded crops Pillow-compatible bicubic 224 + ImageNet normalization',
              'retrieval': 'max cosine over detected logos and training prototypes, one best match per brand',
              'onnx_export': 'FP32 opset17, static batch1, raw detections; NMS on Android',
              'retraining': False, 'test_references': False}
    (ASSETS / 'logo_model_info.json').write_text(json.dumps(config, ensure_ascii=False, indent=2))
    options = ort.SessionOptions(); options.intra_op_num_threads = 2; options.inter_op_num_threads = 1
    det = ort.InferenceSession(str(ASSETS / 'logo_detector.onnx'), options, providers=['CPUExecutionProvider'])
    emb = ort.InferenceSession(str(ASSETS / 'logo_student.onnx'), options, providers=['CPUExecutionProvider'])
    onnx_yolo = YOLO(str(ASSETS / 'logo_detector.onnx'), task='detect')
    fixture_records = [r for r in records if r['split'] in ('test', 'test_new')]
    fixture_records += [next(r for r in records if r['image_id'] == 'naver_login_w390')]
    fixtures, max_diff = [], 0.
    for r in fixture_records:
        with Image.open(DATA / r['file']) as im: im = im.convert('RGB')
        im.save(TEST / f"{r['image_id']}.png")
        pred = onnx_yolo.predict(im, imgsz=640, rect=False, conf=.25, iou=.5, max_det=5, verbose=False)[0]
        scores = np.full(len(brands), -np.inf)
        boxes = pred.boxes.xyxy.numpy()
        for box in boxes:
            x1,y1,x2,y2 = box; dx=(x2-x1)*.05; dy=(y2-y1)*.05
            crop = im.crop((max(0,int(np.floor(x1-dx))),max(0,int(np.floor(y1-dy))),
                            min(im.width,int(np.ceil(x2+dx))),min(im.height,int(np.ceil(y2+dy)))))
            x = tensor(crop); z = emb.run(None, {'image':x})[0][0]
            with torch.inference_mode(): expected = student(torch.from_numpy(x)).numpy()[0]
            max_diff = max(max_diff, float(abs(z-expected).max()))
            sims = vectors @ z
            scores = np.maximum(scores, [sims[labels == i].max() for i in range(len(brands))])
        fi = {'image_id':r['image_id'], 'brand_id':r['brand_id'], 'split':r['split'],
              'boxes':boxes.tolist(), 'confidence':pred.boxes.conf.tolist(),
              'scores':[float(x) for x in scores] if len(boxes) else [],
              'expected_brand':str(brands[int(scores.argmax())]) if len(boxes) and scores.max() >= float(ref['threshold']) else 'unknown'}
        fixtures.append(fi)
        if r['image_id'] == 'naver_login_w390':
            crop.save(TEST / 'embedding_crop.png')
            (TEST / 'embedding_fixture.json').write_text(json.dumps({'embedding':z.tolist(),'tensor_samples':x.reshape(-1)[::997].tolist()}))
            dt=detector_tensor(im)
            (TEST / 'detector_fixture.json').write_text(json.dumps({'tensor_samples':dt.reshape(-1)[::2003].tolist()}))
            raw=det.run(None,{det.get_inputs()[0].name:dt})[0]
            with torch.inference_mode(): raw_pt=yolo.model(torch.from_numpy(dt))[0].numpy()
            raw_error=float(abs(raw-raw_pt).max())
        print(r['image_id'],fi['expected_brand'],len(boxes),flush=True)
    assert max_diff < 2e-5, max_diff
    (TEST / 'evaluation.json').write_text(json.dumps(fixtures, indent=2))
    old = json.loads((RUN / 'logo_test_metrics.json').read_text())['predictions']
    historical={p['image_id']:p['prediction'] for p in old}
    mismatch=[f['image_id'] for f in fixtures if f['split']!='train' and f['expected_brand']!=historical[f['image_id']]]
    report={'student_onnx_max_abs_error':max_diff,'detector_raw_max_abs_error':raw_error,
            'reference_vectors_unchanged':True,'prediction_mismatches_vs_T4':mismatch,
            'test_correct':sum(f['expected_brand']==(f['brand_id'] if f['brand_id']!='other' else 'unknown') for f in fixtures if f['split']!='train'),
            'test_samples':28,'config':config}
    (OUT/'export_report.json').write_text(json.dumps(report,indent=2))
    print(json.dumps(report,indent=2),flush=True)


if __name__ == '__main__':
    main()
