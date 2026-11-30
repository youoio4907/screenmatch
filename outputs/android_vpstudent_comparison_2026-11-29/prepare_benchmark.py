"""Create an isolated app build for the frozen teacher-comparison VP student."""
import hashlib
import json
import shutil
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image
import torch
from torch import nn
from torch.nn import functional as F
from torchvision.models import mobilenet_v3_small

OUT = Path(__file__).resolve().parent
ROOT = OUT.parents[1]
APP = ROOT / 'android-screenmatch'
BUILD = OUT / 'app-project'
SOURCE = ROOT / 'outputs/visualphishnet_comparison_2026-11-28/visualphishnet/stage140'
DATA = ROOT / 'datasets/mobile140_2026-11-24'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class Student(nn.Module):
    def __init__(self):
        super().__init__()
        self.features = mobilenet_v3_small(weights=None).features
        self.pool = nn.AdaptiveAvgPool2d(1)
        self.projection = nn.Linear(576, 256)

    def forward(self, x):
        return F.normalize(self.projection(self.pool(self.features(x)).flatten(1)), dim=-1)


def main():
    BUILD.mkdir(exist_ok=False)
    for name in ['gradlew', 'gradlew.bat', 'build.gradle', 'settings.gradle', 'gradle.properties', 'build-local.sh']:
        shutil.copy2(APP / name, BUILD / name)
    shutil.copytree(APP / 'gradle', BUILD / 'gradle')
    shutil.copytree(APP / 'app/src/main', BUILD / 'app/src/main')
    shutil.copy2(APP / 'app/build.gradle', BUILD / 'app/build.gradle')
    test = BUILD / 'app/src/androidTest'
    shutil.copytree(APP / 'app/src/androidTest/assets', test / 'assets')
    (test / 'java/kr/screenmatch/lab').mkdir(parents=True)
    shutil.copy2(APP / 'app/src/androidTest/java/kr/screenmatch/lab/ScanBenchmarkTest.java',
                 test / 'java/kr/screenmatch/lab/ScanBenchmarkTest.java')
    assets = BUILD / 'app/src/main/assets'
    for p in assets.glob('logo*'):
        shutil.rmtree(p) if p.is_dir() else p.unlink()
    shutil.copy2(SOURCE / 'student_fp32.onnx', assets / 'vp_student.onnx')
    assert sha(SOURCE / 'student_fp32.pt') == 'c521a09a2d19d3e82506e6ec1286546a68d54ece3974dcb90a003adf77be3f4e'
    assert sha(SOURCE / 'student_fp32_reference.npz') == '4ea897362ff1eae56f06f714103fb576adbd2d7d95f9519648197eb67e9b807c'
    ref = np.load(SOURCE / 'student_fp32_reference.npz', allow_pickle=False)
    vectors, labels, groups, brands = (ref[k] for k in ['embeddings', 'labels', 'groups', 'brands'])
    assert vectors.shape == (30, 256)
    vectors.astype('<f4').tofile(assets / 'vp_vectors.bin')
    records = [json.loads(s) for s in (DATA / 'manifest.jsonl').read_text().splitlines()]
    (assets / 'vp_gallery').mkdir()
    gallery = []
    for group, label in zip(groups.tolist(), labels.tolist()):
        row = next(r for r in records if r['capture_group'] == group and r['split'] == 'train')
        with Image.open(DATA / row['file']) as im:
            w, h = im.size
            crop = im.convert('RGB').crop((0, 0, min(w, h), min(w, h)))
            crop.thumbnail((160, 160)); crop.save(assets / 'vp_gallery' / f'{group}.png')
        brand_name = {'naver':'네이버', 'police':'경찰청', 'nhis':'국민건강보험공단', 'gov24':'정부24', 'cjlogistics':'CJ대한통운'}[str(brands[label])]
        gallery.append({'id': group, 'brand_id': str(brands[label]), 'brand_name': brand_name,
                        'label': label, 'page_type': row['page_type'], 'url': row['url'],
                        'thumbnail': f'vp_gallery/{group}.png', 'source_split': 'train'})
    (assets / 'vp_gallery.json').write_text(json.dumps(gallery, ensure_ascii=False, indent=2))
    info = {'student': 'VisualPhishNet-distilled MobileNetV3-Small', 'references': 30,
            'embedding_dimension': 256, 'brands': brands.tolist(), 'threshold': float(ref['threshold']),
            'checkpoint_sha256': sha(SOURCE / 'student_fp32.pt'),
            'onnx_sha256': sha(assets / 'vp_student.onnx'),
            'reference_sha256': sha(SOURCE / 'student_fp32_reference.npz'),
            'preprocessing': 'top-left square min(width,height), Pillow bicubic 224, ImageNet mean/std',
            'retrieval': 'max cosine per brand over original 30 training prototypes',
            'retraining': False, 'benchmark_only': True}
    (assets / 'vp_model_info.json').write_text(json.dumps(info, indent=2))
    gradle = BUILD / 'app/build.gradle'
    gradle.write_text(gradle.read_text().replace("versionName '0.7.0'", "versionName '0.7.0-vpstudent-benchmark'"))
    settings = BUILD / 'app/src/main/java/kr/screenmatch/lab/AppSettings.java'
    settings.write_text(settings.read_text().replace('logo_threshold', 'vp_student_threshold'))
    activity = BUILD / 'app/src/main/java/kr/screenmatch/lab/MainActivity.java'
    text = activity.read_text().replace('로고 검출·검색', 'VP 학생 화면 검색').replace('등록 로고 24개', '등록 화면 30개')
    text = text.replace('초기값 0.8574는 로고 모델', '초기값 0.9691은 VP 학생 모델')
    text = text.replace('화면 속 로고를 찾고,', '화면 상단을 비교하고,').replace('로고 검색', 'VP 학생 검색')
    text = text.replace('화면에서 로고를 찾아 등록 화면 30개와 비교합니다. 로고가 없으면 브랜드 판단을 보류합니다.',
                        '화면 상단 정사각형을 등록 화면 30개와 비교합니다. 교사 비교 실험의 VP 학생 측정용 빌드입니다.')
    activity.write_text(text)
    torch.set_num_threads(2)
    model = Student().eval()
    model.load_state_dict(torch.load(SOURCE / 'student_fp32.pt', map_location='cpu', weights_only=True)['state_dict'])
    options = ort.SessionOptions(); options.intra_op_num_threads = 2; options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(assets / 'vp_student.onnx'), options, providers=['CPUExecutionProvider'])
    expected_t4 = json.loads((ROOT / 'outputs/teacher_students_t4_2026-11-29/teacher_students_t4_results_20261129_122000/predictions.json').read_text())
    expected_t4 = {r['image_id']: r for r in expected_t4 if r['model'] == 'visualphishnet_student'}
    selected = [(r, DATA / r['file']) for r in records if r['split'] in ('test', 'test_new')]
    selected.append((next(r for r in records if r['image_id'] == 'naver_login_w390'), test / 'assets/logo/naver_login_w390.png'))
    selected.append(({'image_id': 'benchmark-screen', 'split': 'benchmark', 'brand_id': None}, test / 'assets/benchmark-screen.png'))
    rows = []; max_error = 0; correct = 0
    for row, path in selected:
        with Image.open(path) as im:
            im = im.convert('RGB'); side = min(im.size); im = im.crop((0, 0, side, side))
            x = np.asarray(im.resize((224, 224), Image.Resampling.BICUBIC), dtype=np.float32) / 255
        x = ((x - np.array([.485, .456, .406], np.float32)) / np.array([.229, .224, .225], np.float32)).transpose(2, 0, 1)[None].copy()
        z = session.run(None, {'image': x})[0][0]
        with torch.inference_mode(): expected = model(torch.from_numpy(x)).numpy()[0]
        error = float(abs(z - expected).max()); max_error = max(max_error, error)
        assert error < 2e-5
        sims = vectors @ z
        scores = np.array([sims[labels == i].max() for i in range(len(brands))])
        prediction = str(brands[scores.argmax()]) if scores.max() >= float(ref['threshold']) else 'unknown'
        if row['image_id'] in expected_t4:
            assert prediction == expected_t4[row['image_id']]['prediction'], row['image_id']
            correct += prediction == ('unknown' if row['brand_id'] == 'other' else row['brand_id'])
        rows.append({'image_id': row['image_id'], 'asset': 'benchmark-screen.png' if row['split'] == 'benchmark' else 'logo/' + row['image_id'] + '.png',
                     'split': row['split'], 'truth': row['brand_id'], 'prediction': prediction,
                     'scores': scores.tolist(), 'embedding': z.tolist(), 'tensor_samples': x.flatten()[::997].tolist()})
    assert len(expected_t4) == 28 and correct == 16
    (test / 'assets/vp_evaluation.json').write_text(json.dumps(rows, indent=2))
    report = {**info, 'onnx_pytorch_max_abs_error': max_error, 'test_count': 28, 'test_correct': correct,
              'test_prediction_mismatches_vs_T4': [], 'fixture_count': len(rows), 'original_onnx_reused': True,
              'original_reference_vectors_unchanged': True}
    (OUT / 'model_validation.json').write_text(json.dumps(report, indent=2))
    unchanged = ['ScanPipeline.java', 'OcrEngine.java', 'DomainRules.java', 'ImagePreprocessor.java']
    report = {n: sha(APP / 'app/src/main/java/kr/screenmatch/lab' / n) for n in unchanged}
    assert all(sha(BUILD / 'app/src/main/java/kr/screenmatch/lab' / n) == h for n,h in report.items())
    (OUT / 'unchanged_sources.json').write_text(json.dumps(report, indent=2))
    shutil.copy2(OUT / 'VisualSearch.java', BUILD / 'app/src/main/java/kr/screenmatch/lab/VisualSearch.java')
    shutil.copy2(OUT / 'VpStudentParityTest.java', test / 'java/kr/screenmatch/lab/VpStudentParityTest.java')
    print(json.dumps({'project':str(BUILD), 'onnx_max_abs_error':max_error,'correct':correct,'test_count':28,'original_onnx_reused':True}))


if __name__ == '__main__':
    main()
