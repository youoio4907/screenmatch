"""Create a reproducible numerical comparison against historical CLIP run02."""
import argparse
import csv
import json
from collections import defaultdict
from pathlib import Path


FIELDS=['samples','overall_correct','target_samples','target_top1_correct_without_rejection',
        'target_correct_accepted','other_samples','other_false_accepts',
        'page_groups','page_groups_all_views_correct']


def aggregate(metrics):
    result={k:sum(m[k] for m in metrics) for k in FIELDS}
    result['overall_accuracy']=result['overall_correct']/result['samples']
    result['per_brand']={b:{k:sum(m['per_brand'][b][k] for m in metrics) for k in ['correct','total']}
                         for b in metrics[0]['per_brand']}
    return result


def ratio(m,num,den):
    return f"{m[num]}/{m[den]} ({m[num]/m[den]:.1%})"


def main(args):
    out=Path(args.output);root=Path(args.root)
    historical=json.loads((root/'outputs/mobile140_training_2026-11-24/run02/metrics.json').read_text())['student_fp32']
    branch={n:json.loads((out/n/'stage140/metrics.json').read_text()) for n in ['clip','visualphishnet']}
    models={'historical_clip_student':historical,'matched_clip_student':branch['clip']['student_fp32'],
            'visualphishnet_student':branch['visualphishnet']['student_fp32'],
            'matched_clip_teacher':branch['clip']['teacher'],'visualphishnet_teacher':branch['visualphishnet']['teacher'],
            'clip_backbone_cosine':branch['clip']['backbone_cosine'],'visualphishnet_backbone_cosine':branch['visualphishnet']['backbone_cosine']}
    students=list(models)[:3]
    summary={name:{s:{k:m[k] for k in FIELDS+['overall_accuracy','threshold','per_brand']}
                   for s,m in splits.items() if s in ['validation','test','test_new']} for name,splits in models.items()}
    for name in models:summary[name]['test_combined']=aggregate([models[name]['test'],models[name]['test_new']])
    predictions={name:{p['image_id']:{**p,'split':s} for s in ['test','test_new'] for p in models[name][s]['predictions']}
                 for name in students}
    assert all(set(predictions[name])==set(predictions[students[0]]) for name in students)
    comparisons={}
    for baseline in students[:2]:
        gains,losses,same=[],[],[]
        group=defaultdict(lambda:[0,0,0])
        for image_id,p in predictions['visualphishnet_student'].items():
            before=predictions[baseline][image_id]
            assert before['truth']==p['truth'] and before['capture_group']==p['capture_group']
            (gains if p['correct'] and not before['correct'] else losses if before['correct'] and not p['correct'] else same).append(image_id)
            g=group[p['capture_group']];g[0]+=int(before['correct']);g[1]+=int(p['correct']);g[2]+=1
        comparisons[baseline]={'vp_only_correct':len(gains),'baseline_only_correct':len(losses),'same_correctness':len(same),
                              'gained_image_ids':gains,'lost_image_ids':losses,
                              'groups':dict(group),'accuracy_delta_percentage_points':100*(len(gains)-len(losses))/28}
    payload={'models':summary,'paired_comparisons':comparisons,
             'limits':['One seed per matched branch, 28 test images from 14 page groups; widths are correlated.',
                       'Both tests were previously inspected in historical experiments, but not used for this selection.',
                       'No actual phishing samples: these metrics measure target brand retrieval and rejection of other sites.',
                       'Public PhishingBaseline reproduction weights, not verified author-original checkpoint.',
                       'VisualPhishNet preprocessing retained; top crop, normalized cosine and adapter are experiment adaptations.']}
    (out/'comparison_summary.json').write_text(json.dumps(payload,ensure_ascii=False,indent=2)+'\n')
    with (out/'comparison.csv').open('w',newline='') as f:
        writer=csv.DictWriter(f,fieldnames=['model','split']+FIELDS+['overall_accuracy']);writer.writeheader()
        for name,splits in summary.items():
            for split,m in splits.items():writer.writerow({'model':name,'split':split,**{k:m[k] for k in FIELDS+['overall_accuracy']}})
    with (out/'student_test_predictions.csv').open('w',newline='') as f:
        fields=['image_id','capture_group','split','truth']+[f'{n}_{v}' for n in students for v in ['prediction','nearest_brand','accepted','correct','cosine_similarity']]
        writer=csv.DictWriter(f,fieldnames=fields);writer.writeheader()
        for image_id,p in predictions[students[0]].items():
            row={k:p[k] for k in fields[:4]}
            for n in students:
                for v in ['prediction','nearest_brand','accepted','correct','cosine_similarity']:row[f'{n}_{v}']=predictions[n][image_id][v]
            writer.writerow(row)
    labels={'historical_clip_student':'기존 CLIP 학생(run02)','matched_clip_student':'동일 초기화 CLIP 학생','visualphishnet_student':'VisualPhishNet 학생',
            'matched_clip_teacher':'CLIP 교사(변환층 포함)','visualphishnet_teacher':'VisualPhishNet 교사(변환층 포함)',
            'clip_backbone_cosine':'CLIP 원 특징+코사인','visualphishnet_backbone_cosine':'VisualPhishNet 원 특징+코사인'}
    lines=['VisualPhishNet 공개 재현 모델 교사 vs CLIP 교사 — 학생 증류 비교','실험일: 2026-11-28 (KST)','',
           '1. 합산 테스트: 28장 / 14페이지 그룹',
           '모델 | 전체 정답 | 브랜드 Top-1(거절 전) | 브랜드 정답 수락 | 기타 사이트 오수락']
    for n in students:
        m=summary[n]['test_combined']
        lines.append(' | '.join([labels[n],ratio(m,'overall_correct','samples'),ratio(m,'target_top1_correct_without_rejection','target_samples'),ratio(m,'target_correct_accepted','target_samples'),ratio(m,'other_false_accepts','other_samples')]))
    lines+=['','2. 테스트 세트별 전체 정답','모델 | 기존 test 14장 | test_new 14장 | validation 24장']
    for n in students:lines.append(' | '.join([labels[n]]+[ratio(summary[n][s],'overall_correct','samples') for s in ['test','test_new','validation']]))
    lines+=['','3. 같은 초기화 비교 및 기존 결과와의 차이']
    for n,c in comparisons.items():
        lines.append(f"{labels[n]} 대비 VP 학생: {c['accuracy_delta_percentage_points']:+.1f}%p; VP만 정답 {c['vp_only_correct']}장, 상대만 정답 {c['baseline_only_correct']}장.")
    lines+=['이번 단일 seed/고정 프로토콜의 최종 학생 성능에서는 CLIP이 우세했다. test_new에서는 세 학생 모두10/14로 같았고 차이는 기존 test에서 발생했다.',
            'VP 학생의 추가 오수락2장은 같은 기상청 페이지의 두 너비다. 동일 초기화 CLIP 대비 추가 정답 손실2장은 정부24 생활안내 페이지의 두 너비다.',
            '교사 자체 전체 정확도는 VP(22/28)가 CLIP(20/28)보다 높았지만 VP의 기타 사이트 오수락도 더 많았다. 이 교사의 성능이 현재 증류 조건에서 학생으로 그대로 이어지지 않았다.',
            '원 VP 특징+코사인24/28 → 256차원 변환 교사22/28 → 학생16/28. 변환층과 증류 과정에서 성능이 낮아졌다는 관찰이며, 어느 설계가 원인인지는 이 실험만으로 확정할 수 없다.']
    lines+=['','4. 교사 자체 성능(동일 28장, 실험용 코사인 참조 검색)','모델 | 전체 정답 | 브랜드 Top-1 | 브랜드 정답 수락 | 기타 오수락']
    for n in list(models)[3:]:
        m=summary[n]['test_combined'];lines.append(' | '.join([labels[n],ratio(m,'overall_correct','samples'),ratio(m,'target_top1_correct_without_rejection','target_samples'),ratio(m,'target_correct_accepted','target_samples'),ratio(m,'other_false_accepts','other_samples')]))
    lines+=['','5. 통제 조건',
           '- 동일 mobile70/mobile140 manifest와 이미지 해시 검증. 70장 단계(train42/val14/test14) 후 140장 단계(train88/val24/test14/test_new14).',
           '- 두 분기 학생은 동일 ImageNet MobileNetV3-Small + 576→256 정규화 투영층, 동일 초기 가중치. seed=20261124.',
           '- 교사는 고정. 각 512차원 특징을 L2 정규화한 뒤 같은 초기값의 512→256 변환층을 70장 학습 분할의 triplet loss로 학습. 140장 단계에서는 변환층도 고정.',
           '- 기존과 같은 최대150 교사 변환층 epoch, 최대80+80 학생 epoch, AdamW/cosine 학습률, BN 통계 고정, 배치14, 증강 및 조기 종료 규칙.',
           '- 두 분기 학생 학습 직전에 RNG를 동일하게 재설정. 140장 단계에는 각 분기의 70장 최적 학생을 이어 학습.',
           '- 모든 모델의 입력 영역: 상단 정사각형. 학생 입력224×224 및 ImageNet 정규화 동일.',
           '- CLIP 교사: bicubic+CLIP 정규화. VP 교사: 공개 코드의 skimage bilinear/antialias+RGB[0,1]. 이 모델별 전처리 차이는 유지.',
           '- 참조 DB: 학습 이미지의 페이지별 2개 너비 특징 평균. 70장 단계15개, 140장 단계30개 참조.',
           '- 임계값: 각 모델의 validation 기타 사이트 최대 유사도+1e-6. 동일한 규칙이며 임계값 숫자는 모델별로 다름.',
           '- 검증 브랜드 정답 수락 수, Top-1, 증류 오차 순으로 선택. 두 분기와 임계값을 저장한 뒤 테스트 픽셀을 처음 디코딩.',
           '- 기존 run02는 이전 초기화/RNG 흐름을 사용하므로 보존된 역사적 비교군. 교사 교체 비교는 동일 초기화 CLIP vs VP가 더 직접적.',
           '', '6. 가중치 출처와 재현 범위',
           '- https://github.com/lindsey98/PhishingBaseline (commit 0c83ae27d514627f8b047d78f59a5ea4c00edc13)',
           '- 공개 pretrained HDF5: https://drive.google.com/file/d/1uCQWaOs2zFR1oAqbd7lZh_73N89YUaHy/view',
           '- HDF5 SHA256: c55e15d218176eca3d2401b9e29d3afed00b21295e34bf90ea50efe8937d6bab',
           '- 사용 구조: VGG16 + 학습된 3×3 Conv512/ReLU + GlobalAveragePooling. 14개 합성곱 모두 배포 가중치 로드.',
           '- 원 저자 코드의 5×5 Conv/GlobalMaxPooling과 다름. 원 논문의 정확한 모델/수치 재현으로 해석하지 않음.',
           '- 원 공개 VP의 raw MSE 검색 대신 기존 학생 실험에 맞춘 정규화·256차원 변환·코사인 검색을 적용. 원 모델의 모든 사용법을 비교한 실험은 아님.',
           '', '7. 검증 및 한계',
           '- TensorFlow2.15.1에서 안전하게 구조를 재구성한 결과와 변환된 PyTorch 출력 일치 확인. 학습 분할 6개 라벨에서 각1장 사용.',
           '- 로컬 변환 최대 절대 오차 2.48e-5, 최소 코사인 0.99999994. 서버 GPU 변환 최대 절대 오차 9.54e-6.',
           '- FP32 ONNX를 내보낸 뒤 검증 이미지24장으로 PyTorch 출력과 비교. 상세 onnx_check.json 참조.',
           '- 28장은 독립적인 28개 페이지가 아니라14개 페이지의 두 너비. 단일 seed의 작은 실험으로 일반적 우열을 단정할 수 없음.',
           '- 이전 실험에서 두 테스트 결과 모두 확인한 이력이 있음. 이번 학습/선택에는 사용하지 않았지만 완전히 새로운 최종 검증 세트는 아님.',
           '- 실제 피싱 이미지가 없는 데이터. 전체 정확도는 등록 브랜드 식별 및 기타 사이트 거절 정확도이며 피싱 탐지율이 아님.',
           '- 상단 영역은 원 VP의 전체 스크린샷 입력과 분포가 다름. 공개 가중치의 원 학습 데이터 상세와 중복 여부를 독립 검증할 수 없음.',
           '- validation 오수락0은 임계값 보정의 결과이며 실제 환경의 오탐률 보장은 아님.',
           '', '8. 파일', 'comparison_summary.json / comparison.csv: 수치 비교',
           'student_test_predictions.csv: 이미지별 세 학생의 예측',
           'clip/stage140, visualphishnet/stage140: student_fp32.pt, student_fp32.onnx, student_fp32_reference.npz, metrics.json, selection_lock.json',
           '각 stage70: 70장 학습 체크포인트 및 평가. shared_initialization.pt: 공통 초기 상태.',
           'code/: 실제 실행 코드 스냅샷, config.json/log.jsonl/all_selections_locked.json: 조건·로그·선택 잠금',
           '기존 outputs/mobile140_training_2026-11-24/run02 파일은 수정하지 않음.','']
    for name in ['clip','visualphishnet']:
        for n in [70,140]:
            lock=json.loads((out/name/f'stage{n}/selection_lock.json').read_text())
            lines.append(f"{name} stage{n}: 선택 epoch{lock['best_epoch']}, 실행 epoch{lock['epochs_run']}, 임계값{lock['threshold']:.8f}")
    (out/'REPORT.txt').write_text('\n'.join(lines)+'\n')
    import matplotlib
    matplotlib.use('Agg')
    import matplotlib.pyplot as plt
    import numpy as np
    fig,axes=plt.subplots(1,2,figsize=(12,5),layout='constrained')
    colors=['#94a3b8','#2563eb','#e17233'];names=['Historical CLIP','Matched CLIP','VisualPhishNet']
    for ax,metric,den,title in [(axes[0],'overall_correct','samples','Overall accuracy (brand + rejection)'),
                               (axes[1],'target_correct_accepted','target_samples','Correct brand accepted')]:
        for i,n in enumerate(students):
            ms=[summary[n][s] for s in ['test','test_new','test_combined']]
            x=np.arange(3)+(i-1)*.25;values=[100*m[metric]/m[den] for m in ms]
            bars=ax.bar(x,values,width=.23,color=colors[i],label=names[i])
            ax.bar_label(bars,labels=[f"{m[metric]}/{m[den]}" for m in ms],fontsize=8,padding=3)
        ax.set_xticks(range(3),['Test','Test_new','Combined']);ax.set_ylim(0,112)
        ax.set_yticks([0,25,50,75,100],[f'{v}%' for v in [0,25,50,75,100]])
        ax.set_title(title,fontsize=11);ax.spines[['top','right']].set_visible(False)
    axes[0].legend(loc='upper left',fontsize=8)
    fig.suptitle('Same 140-image dataset; MobileNetV3-Small students',fontsize=14)
    fig.savefig(out/'comparison.png',dpi=180);plt.close(fig)
    print(json.dumps({n:summary[n]['test_combined'] for n in students},indent=2))


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--root',required=True);p.add_argument('--output',required=True)
    main(p.parse_args())
