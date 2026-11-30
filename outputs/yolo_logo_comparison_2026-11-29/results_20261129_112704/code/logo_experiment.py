"""GPU-only YOLO identity-logo detection and CLIP -> MobileNet retrieval distillation."""
import os
os.environ.setdefault('CUBLAS_WORKSPACE_CONFIG', ':4096:8')
import argparse, csv, hashlib, json, shutil, sys, time, traceback
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path
import numpy as np
import torch
from torch import nn
from PIL import Image
import mobile70_core as core
import mobile140_core as c140
from baseline_fit import seed_all, cpu_state, fit_head, digest

DEVICE = torch.device('cuda:0')
SEED = 20261124
PAD = .05
DETECT = dict(imgsz=640, conf=.25, iou=.5, max_det=5, device=0, half=False,
              rect=False, verbose=False)


def require_gpu():
    if not torch.cuda.is_available():
        raise RuntimeError('GPU REQUIRED: CPU training/inference fallback is prohibited.')


def save(path, value):
    core.save_json(Path(path), value)


def crop_logo(image, box):
    x1,y1,x2,y2 = map(float,box)
    dx,dy=(x2-x1)*PAD,(y2-y1)*PAD
    return image.crop((max(0,int(np.floor(x1-dx))),max(0,int(np.floor(y1-dy))),
                       min(image.width,int(np.ceil(x2+dx))),min(image.height,int(np.ceil(y2+dy)))))


class Crops(torch.utils.data.Dataset):
    def __init__(self, images, teacher=False, augment=False):
        self.images=images
        self.transform=core.image_transform(teacher,augment)
    def __len__(self):return len(self.images)
    def __getitem__(self,i):return self.transform(self.images[i]),i


def annotation_crops(root, rows, annotations):
    kept,images=[],[]
    for row in rows:
        boxes=annotations[row['image_id']]['boxes_xyxy']
        if not boxes:continue
        with Image.open(root/row['file']) as image:
            images.append(crop_logo(image.convert('RGB'),boxes[0]))
        kept.append(row)
    return kept,images


def references(rows,z):
    groups=defaultdict(list)
    for i,row in enumerate(rows):
        assert row['split']=='train'
        if row['label']>=0:groups[row['capture_group']].append(i)
    vecs,labels,ids=[],[],[]
    for group,indices in sorted(groups.items()):
        v=z[indices].mean(0);v/=max(np.linalg.norm(v),1e-12)
        vecs.append(v);labels.append(rows[indices[0]]['label']);ids.append(group)
    assert set(labels)==set(range(len(core.BRANDS))), 'Every target brand needs a training logo.'
    return np.asarray(vecs),np.asarray(labels),ids


def gpu_reference(ref):
    return torch.as_tensor(ref[0],device=DEVICE),torch.as_tensor(ref[1],device=DEVICE)


@torch.inference_mode()
def brand_scores(model, images, ref_gpu):
    """All neural inference and vector similarity computation remain on CUDA."""
    if not images:return np.empty((0,len(core.BRANDS)),np.float32)
    assert next(model.parameters()).is_cuda
    transform=core.image_transform()
    vs,labels=ref_gpu;assert vs.is_cuda
    result=[]
    for start in range(0,len(images),14):
        x=torch.stack([transform(im) for im in images[start:start+14]]).to(DEVICE)
        z=model(x);sim=(z@vs.T).clamp(-1,1)
        s=torch.stack([sim[:,labels==i].max(1).values for i in range(len(core.BRANDS))],1)
        result.append(s.cpu().numpy())
    return np.concatenate(result)


def detected_crops(detector,root,rows,outfile):
    images,owners,counts,records=[],[],[],[]
    for i,row in enumerate(rows):
        prediction=detector.predict(str(root/row['file']),**DETECT)[0]
        boxes=prediction.boxes.xyxy.detach().cpu().numpy().tolist()
        conf=prediction.boxes.conf.detach().cpu().numpy().tolist()
        counts.append(len(boxes))
        with Image.open(root/row['file']) as image:
            rgb=image.convert('RGB')
            for box in boxes:images.append(crop_logo(rgb,box));owners.append(i)
        records.append({'image_id':row['image_id'],'boxes_xyxy':boxes,'confidence':conf})
    save(outfile,records)
    return images,np.asarray(owners,dtype=np.int64),np.asarray(counts,dtype=np.int64)


def pipeline_scores(model,cached,ref):
    images,owners,counts=cached
    scores=brand_scores(model,images,gpu_reference(ref))
    frame=np.full((len(counts),len(core.BRANDS)),-2.,dtype=np.float32)
    for i,s in zip(owners,scores):frame[i]=np.maximum(frame[i],s)
    return frame,counts


def calibrate(rows,scores,counts):
    other=np.asarray([r['label']<0 for r in rows])
    assert other.any()
    if not (counts[other]>0).any():return 1.0  # Predeclared conservative fallback, never use test scores.
    return float(scores[other].max())+1e-6


def evaluate(rows,scores,counts,threshold):
    labels=np.asarray([r['label'] for r in rows]);best=scores.max(1);pred=scores.argmax(1)
    present=counts>0;accepted=present&(best>=threshold);predicted=np.where(accepted,pred,-1)
    correct=predicted==labels;known=labels>=0;other=~known
    items=[];groups=defaultdict(list)
    for i,r in enumerate(rows):
        groups[r['capture_group']].append(bool(correct[i]))
        items.append({'image_id':r['image_id'],'capture_group':r['capture_group'],'truth':r['brand_id'],
          'nearest_brand':core.BRANDS[int(pred[i])] if present[i] else None,
          'prediction':core.BRANDS[int(predicted[i])] if accepted[i] else 'unknown',
          'cosine_similarity':float(best[i]) if present[i] else None,'threshold':threshold,
          'detections':int(counts[i]),'accepted':bool(accepted[i]),'correct':bool(correct[i])})
    return {'samples':len(rows),'target_samples':int(known.sum()),'other_samples':int(other.sum()),
      'target_top1_correct_without_rejection':int((known&present&(pred==labels)).sum()),
      'target_correct_accepted':int((known&correct).sum()),'other_false_accepts':int((other&accepted).sum()),
      'other_correct_rejected':int((other&correct).sum()),'overall_correct':int(correct.sum()),
      'overall_accuracy':float(correct.mean()),'no_detections':int((~present).sum()),
      'target_no_detections':int((known&~present).sum()),'threshold':threshold,
      'page_groups':len(groups),'page_groups_all_views_correct':sum(all(v) for v in groups.values()),
      'per_brand':{b:{'correct':int(correct[labels==i].sum()),'total':int((labels==i).sum())} for i,b in enumerate(core.BRANDS)},
      'predictions':items}


def prepare_detector_data(root,rows,anns,out):
    dest=out/'detector_data'
    for split in ['train','validation']:
        (dest/'images'/split).mkdir(parents=True);(dest/'labels'/split).mkdir(parents=True)
        for r in rows[split]:
            source=root/r['file'];w,h=r['image_size'];name=r['image_id']
            (dest/'images'/split/(name+source.suffix)).symlink_to(source)
            lines=[]
            for x1,y1,x2,y2 in anns[name]['boxes_xyxy']:
                lines.append(f'0 {(x1+x2)/2/w:.9f} {(y1+y2)/2/h:.9f} {(x2-x1)/w:.9f} {(y2-y1)/h:.9f}')
            (dest/'labels'/split/(name+'.txt')).write_text('\n'.join(lines)+'\n' if lines else '')
    config=dest/'data.yaml'
    config.write_text(f'path: {dest}\ntrain: images/train\nval: images/validation\nnames:\n  0: identity_logo\n')
    return config


def fit_retrieval(stage,train_rows,train_images,val_images,targets,full_val_rows,val_cache,initial,out,log):
    out.mkdir(parents=True)
    student=core.Student(pretrained=False).to(DEVICE);student.load_state_dict(initial)
    clean=Crops(train_images);val_clean=Crops(val_images)
    def validation():
        zt=core.embed(student,clean,DEVICE);zv=core.embed(student,val_clean,DEVICE)
        vl=float(1-(zv*targets['validation']).sum(-1).mean())
        ref=references(train_rows,zt)
        s,counts=pipeline_scores(student,val_cache,ref)
        threshold=calibrate(full_val_rows,s,counts)
        m=evaluate(full_val_rows,s,counts,threshold)
        return vl,ref,threshold,m
    best_key,best_state,best_epoch,stale=None,None,0,0
    if stage==140:
        vl,_,_,m=validation();best_key=core.selection_key(m,vl);best_state=cpu_state(student)
        save(out/'epoch0_validation.json',m)
    optimizer=torch.optim.AdamW([
      {'params':student.features.parameters(),'lr':1e-4 if stage==70 else 1e-5},
      {'params':student.projection.parameters(),'lr':1e-3 if stage==70 else 1e-4}],weight_decay=1e-4)
    scheduler=torch.optim.lr_scheduler.CosineAnnealingLR(optimizer,T_max=80,eta_min=1e-6)
    loader=torch.utils.data.DataLoader(Crops(train_images,augment=True),batch_size=14,shuffle=True,
             num_workers=0,generator=torch.Generator().manual_seed(SEED))
    target=torch.as_tensor(targets['train'],device=DEVICE)
    seed_all(SEED);history=[]
    for epoch in range(1,81):
        student.train()
        for layer in student.modules():
            if isinstance(layer,nn.BatchNorm2d):layer.eval()
        for p in student.features.parameters():p.requires_grad_(stage==140 or epoch>5)
        total=0.
        for x,ids in loader:
            optimizer.zero_grad(set_to_none=True)
            z=student(x.to(DEVICE));loss=(1-(z*target[ids.to(DEVICE)]).sum(-1)).mean()
            assert torch.isfinite(loss)
            loss.backward();torch.nn.utils.clip_grad_norm_(student.parameters(),5.)
            optimizer.step();total+=loss.detach().item()*len(ids)
        scheduler.step()
        if epoch==1 or epoch%5==0:
            vl,_,threshold,m=validation();key=core.selection_key(m,vl)
            if best_key is None or key>best_key:
                best_key,best_state,best_epoch,stale=key,cpu_state(student),epoch,0
            else:stale=stale+5 if stage==70 else epoch-best_epoch
            e={'stage':stage,'epoch':epoch,'loss':total/len(train_rows),'validation_loss':vl,
               'validation_target_accepted':m['target_correct_accepted'],
               'validation_top1':m['target_top1_correct_without_rejection'],
               'validation_target_no_detections':m['target_no_detections'],
               'best_epoch':best_epoch,'threshold':threshold}
            history.append(e);log('retrieval_training',**e)
            if stale>=25:break
    student.load_state_dict(best_state);student.eval()
    vl,ref,threshold,m=validation()
    torch.save({'state_dict':best_state,'best_epoch':best_epoch,'embedding_dim':256},out/'student_fp32.pt')
    core.save_reference(out/'student_fp32_reference.npz',ref,threshold,'logo_student_fp32')
    save(out/'student_validation.json',m);save(out/'history.json',history)
    save(out/'selection_lock.json',{'best_epoch':best_epoch,'epochs_run':epoch,'threshold':threshold,
         'reference_count':len(ref[0]),'checkpoint_sha256':digest(out/'student_fp32.pt'),
         'time_utc':datetime.now(timezone.utc).isoformat(),'tests_used_for_selection':False})
    return best_state


def load_reference(path):
    with np.load(path) as d:
        return (d['embeddings'].copy(),d['labels'].copy(),d['groups'].tolist()),float(d['threshold'])


def load_student(path):
    require_gpu()
    model=core.Student(pretrained=False).to(DEVICE)
    model.load_state_dict(torch.load(path,map_location='cpu',weights_only=True)['state_dict'])
    return model.eval()


def gpu_core_scores(z,ref):
    z=torch.as_tensor(z,device=DEVICE);v,l=gpu_reference(ref)
    sim=(z@v.T).clamp(-1,1)
    s=torch.stack([sim[:,l==i].max(1).values for i in range(len(core.BRANDS))],1)
    val,pred=s.max(1)
    return val.cpu().numpy(),pred.cpu().numpy(),s.cpu().numpy()


def baseline_images(root,rows,region):
    images=[]
    for row in rows:
        with Image.open(root/row['file']) as im:
            im=im.convert('RGB');images.append(core.upper_square(im) if region=='upper' else im)
    return images


def benchmark(detector,models,refs,images,out):
    """GPU FP32, batch1 screenshot; includes host preprocessing and synchronization."""
    cached_refs={name:gpu_reference(ref) for name,ref in refs.items()}
    timing={name:[] for name in models};names=list(models)
    with torch.inference_mode():
        for i in range(110):
            for name in names[i%3:]+names[:i%3]:
                im=images[i%len(images)]
                torch.cuda.synchronize();start=time.perf_counter()
                if name=='logo':
                    result=detector.predict(im,**DETECT)[0]
                    boxes=result.boxes.xyxy.detach().cpu().numpy()
                    torch.cuda.synchronize();det_end=time.perf_counter()
                    crops=[crop_logo(im,b) for b in boxes]
                else:
                    det_end=start;crops=[core.upper_square(im) if name=='upper' else im]
                scores=brand_scores(models[name],crops,cached_refs[name])
                if len(scores):_float=float(scores.max())
                torch.cuda.synchronize();end=time.perf_counter()
                if i>=10:timing[name].append([(det_end-start)*1000,(end-det_end)*1000,(end-start)*1000])
    report={'device':torch.cuda.get_device_name(0),'backend':'PyTorch CUDA FP32; YOLO Ultralytics predict CUDA',
      'scope':'Decoded PIL screenshot -> preprocessing -> detector if applicable -> crop -> student -> CUDA reference search -> synchronization',
      'excluded':['image decoding','screen capture','OCR','network','model/DB initial loading'],
      'cpu_model_inference':False,'physical_phone':False,'warmup_per_condition':10,
      'samples_per_condition':100,'rotating_condition_order':True,'conditions':{}}
    for name,vals in timing.items():
        arr=np.asarray(vals)
        report['conditions'][name]={key:{'median_ms':float(np.median(arr[:,j])),
          'p95_ms':float(np.percentile(arr[:,j],95))} for j,key in enumerate(['detector','crop_student_search','total'])}
    save(out/'benchmark_gpu.json',report)
    return report


def write_report(out,metrics,timing,config):
    names={'upper':'기존 상단 모델','full':'기존 전체 화면 모델','logo':'YOLO11n + 로고 검색 증류'}
    summary={n:{k:v for k,v in m.items() if k not in ('predictions','per_brand')} for n,m in metrics.items()}
    save(out/'comparison_summary.json',summary)
    records=[{'model':n,**p} for n,m in metrics.items() for p in m['predictions']]
    with (out/'test_predictions.csv').open('w',encoding='utf-8-sig',newline='') as f:
        w=csv.DictWriter(f,fieldnames=list(records[0]));w.writeheader();w.writerows(records)
    lines=['YOLO 로고 검출 + 검색 증류 / 기존 상단·전체 화면 비교',
      'GPU: '+config['gpu']+'; 모든 모델 추론·검색을 동일 GPU에서 재측정.',
      '모델 | 최종 정답 | 브랜드 Top-1 | 브랜드 정답 수락 | 기타 오수락 | 처리시간 중앙값']
    for name,m in metrics.items():
        ms=timing['conditions'][name]['total']['median_ms']
        lines.append(f"{names[name]} | {m['overall_correct']}/{m['samples']} ({m['overall_accuracy']:.1%}) | "
          f"{m['target_top1_correct_without_rejection']}/{m['target_samples']} | "
          f"{m['target_correct_accepted']}/{m['target_samples']} | {m['other_false_accepts']}/{m['other_samples']} | {ms:.3f}ms")
    lines += ['',f"로고 방식 검출 없음: {metrics['logo']['no_detections']}/28장, 대상 브랜드 중 {metrics['logo']['target_no_detections']}/20장.",
      '미검출도 테스트에서 제외하지 않았다. 로고 검색 DB는 학습 화면의 대표 로고만 사용한다.',
      '상단/전체 모델은 이전에 저장한 체크포인트를 그대로 평가했다. 새 모델만 GPU에서 학습했다.',
      '속도는 모델·DB를 재사용하고 전처리·검출·crop·추론·검색·GPU 동기화를 포함한다. 휴대폰 측정이 아니다.',
      '브랜드 식별/기타 거절의 소규모 단일 seed 실험이다. 28장은 14페이지의 두 너비이며 이전 실험에서도 확인한 테스트다.',
      '학습/검증 로고 박스는 어시스턴트의 화면 검토로 작성한 초기 라벨이다. 독립된 사람의 정밀 박스 검증은 수행하지 않았다.',
      '라벨 대상은 사이트의 대표 로고/워드마크이며, 장식·배너 속 로고와 일반 페이지 제목은 제외한다.',
      '브라우저 주소창 없는 기존 모바일 웹 화면을 사용했다. 실제 피싱 판정률을 뜻하지 않는다.']
    (out/'REPORT.txt').write_text('\n'.join(lines)+'\n',encoding='utf-8')
    print('\n'.join(lines),flush=True)


def main(args):
    require_gpu()
    import open_clip,ultralytics,torchvision
    from ultralytics import YOLO
    root=Path(args.root).resolve();out=Path(args.output).resolve();out.mkdir(parents=True,exist_ok=False)
    started=time.time()
    def log(event,**kw):
        record={'event':event,'time_utc':datetime.now(timezone.utc).isoformat(),
                'elapsed_seconds':round(time.time()-started,2),**kw}
        save(out/'status.json',record)
        with (out/'log.jsonl').open('a') as f:f.write(json.dumps(record)+'\n')
        print(json.dumps(record),flush=True)
    try:
        seed_all(SEED);torch.set_num_threads(2)
        torch.backends.cudnn.deterministic=True;torch.backends.cudnn.benchmark=False
        torch.backends.cuda.matmul.allow_tf32=False;torch.backends.cudnn.allow_tf32=False
        roots={n:root/f'datasets/mobile{n}' for n in [70,140]}
        allrows={70:core.load_records(roots[70]),140:c140.load_records(roots[140])}
        rows={n:{s:[r for r in rs if r['split']==s] for s in ['train','validation','test','test_new']} for n,rs in allrows.items()}
        annotation_doc=json.loads((root/'logo_annotations.json').read_text())
        annotations={a['image_id']:a for a in annotation_doc['images']}
        assert {a['split'] for a in annotations.values()}=={'train','validation'}
        for r in rows[140]['train']+rows[140]['validation']:
            a=annotations[r['image_id']];assert a['sha256']==r['sha256'] and a['split']==r['split']
        config={'seed':SEED,'device':str(DEVICE),'gpu':torch.cuda.get_device_name(0),
          'torch':str(torch.__version__),'torchvision':str(torchvision.__version__),
          'ultralytics':ultralytics.__version__,'open_clip':open_clip.__version__,
          'cpu_model_training':False,'cpu_model_inference':False,
          'detector':'YOLO11n COCO pretrained -> one primary identity_logo class',
          'detector_train':{'epochs':80,'patience':20,'imgsz':640,'batch':8,'optimizer':'AdamW','lr0':.001,'amp':False},
          'detector_inference':DETECT,'logo_crop_padding_fraction':PAD,
          'teacher':'frozen OpenAI CLIP ViT-B/32 + separately trained 512->256 head',
          'student':'MobileNetV3-Small + Linear576->256 + L2; shared prior initialization',
          'retrieval_train':'same prior 70->140 schedule, optimizers, cosine loss, BN freezing, augmentations; only visible annotated training logos',
          'student_selection':'real YOLO validation detections; max correct target accepts, then Top1, then GT-crop distillation loss',
          'threshold':'max validation-other score across all detections + 1e-6; 1.0 if every validation-other frame has no detections',
          'reference':'normalized per-page prototype from GT primary-logo crops of training targets only',
          'baseline_policy':'reuse prior saved upper/full checkpoints and thresholds; re-evaluate on same GPU',
          'test_policy':'no test pixels until detector+student selections locked; prior experiment tests already known',
          'shared_initialization_sha256':digest(root/'shared_initialization.pt'),
          'annotation_sha256':digest(root/'logo_annotations.json'),
          'annotation_counts':{s:{'frames':len(rows[140][s]),'logo_frames':sum(bool(annotations[r['image_id']]['boxes_xyxy']) for r in rows[140][s])} for s in ['train','validation']},
          'manifest_hashes':{str(n):digest(p/'manifest.jsonl') for n,p in roots.items()}}
        save(out/'config.json',config);shutil.copy2(root/'logo_annotations.json',out/'logo_annotations.json')
        shutil.copytree(Path(__file__).parent,out/'code',ignore=shutil.ignore_patterns('__pycache__'))
        data=prepare_detector_data(roots[140],rows[140],annotations,out)
        log('detector_training_start',gpu=config['gpu'])
        detector=YOLO('yolo11n.pt')
        def train_start(trainer):
            assert next(trainer.model.parameters()).is_cuda
            log('detector_cuda_verified',device=str(next(trainer.model.parameters()).device))
        def detector_epoch(trainer):
            if trainer.epoch==0 or (trainer.epoch+1)%5==0:
                log('detector_training',epoch=trainer.epoch+1,metrics={k:float(v) for k,v in trainer.metrics.items()})
        detector.add_callback('on_train_start',train_start);detector.add_callback('on_fit_epoch_end',detector_epoch)
        trained=detector.train(data=str(data),device=0,epochs=80,patience=20,imgsz=640,batch=8,
          optimizer='AdamW',lr0=.001,lrf=.01,weight_decay=.0005,warmup_epochs=3,cos_lr=True,
          seed=SEED,deterministic=True,workers=2,amp=False,cache=False,
          degrees=0,translate=.05,scale=.1,shear=0,perspective=0,fliplr=0,flipud=0,
          mosaic=0,mixup=0,copy_paste=0,hsv_h=.01,hsv_s=.1,hsv_v=.1,
          project=str(out),name='detector',exist_ok=True,plots=True,verbose=False)
        best=out/'detector/weights/best.pt';assert best.exists()
        save(out/'detector_selection_lock.json',{'checkpoint_sha256':digest(best),
          'selection':'validation detection mAP fitness from Ultralytics','tests_used_for_selection':False,
          'time_utc':datetime.now(timezone.utc).isoformat(),
          'validation_metrics':{k:float(v) for k,v in trained.results_dict.items()}})
        del detector;torch.cuda.empty_cache();detector=YOLO(str(best)).to(DEVICE)
        assert next(detector.model.parameters()).is_cuda
        log('preparing_logo_crops',test_pixels='not read')
        caches={n:detected_crops(detector,roots[n],rows[n]['validation'],out/f'validation_detections_{n}.json') for n in [70,140]}
        gt={n:{s:annotation_crops(roots[n],rows[n][s],annotations) for s in ['train','validation']} for n in [70,140]}
        save(out/'retrieval_data_counts.json',{str(n):{s:dict(Counter(r['brand_id'] for r in gt[n][s][0])) for s in gt[n]} for n in gt})
        log('teacher_features_start')
        teacher,_,_=open_clip.create_model_and_transforms('ViT-B-32',pretrained='openai',device=DEVICE,cache_dir=str(root/'cache'))
        teacher.eval().requires_grad_(False)
        raw={n:{s:core.embed(teacher,Crops(gt[n][s][1],teacher=True),DEVICE,clip=True) for s in gt[n]} for n in gt}
        del teacher;torch.cuda.empty_cache()
        initial=torch.load(root/'shared_initialization.pt',map_location='cpu',weights_only=True)
        core.references=references;core.scores=gpu_core_scores
        seed_all(SEED)
        head,ep,epochs=fit_head(raw[70],{s:gt[70][s][0] for s in gt[70]},initial['head'],DEVICE,log)
        torch.save({'head_state_dict':cpu_state(head),'best_epoch':ep,'epochs_run':epochs},out/'teacher_head.pt')
        with torch.inference_mode():
            targets={n:{s:head(torch.as_tensor(z,device=DEVICE)).cpu().numpy() for s,z in raw[n].items()} for n in raw}
        del head;torch.cuda.empty_cache()
        state=initial['student']
        for n in [70,140]:
            state=fit_retrieval(n,gt[n]['train'][0],gt[n]['train'][1],gt[n]['validation'][1],
                     targets[n],rows[n]['validation'],caches[n],state,out/f'logo/stage{n}',log)
        locks={'detector':json.loads((out/'detector_selection_lock.json').read_text()),
               'student':json.loads((out/'logo/stage140/selection_lock.json').read_text())}
        save(out/'all_selections_locked.json',{'time_utc':datetime.now(timezone.utc).isoformat(),'selections':locks})
        log('final_evaluation',all_conditions_locked=True)
        test=rows[140]['test']+rows[140]['test_new'];metrics={};models={};refs={};thresholds={}
        for region in ['upper','full','logo']:
            source=root/'baselines'/region if region!='logo' else out/'logo/stage140'
            models[region]=load_student(source/'student_fp32.pt')
            refs[region],thresholds[region]=load_reference(source/'student_fp32_reference.npz')
            if region=='logo':
                cached=detected_crops(detector,roots[140],test,out/'test_detections.json')
                s,counts=pipeline_scores(models[region],cached,refs[region])
            else:
                images=baseline_images(roots[140],test,region)
                s=brand_scores(models[region],images,gpu_reference(refs[region]));counts=np.ones(len(test),dtype=int)
            metrics[region]=evaluate(test,s,counts,thresholds[region])
            save(out/f'{region}_test_metrics.json',metrics[region])
        save(out/'reference_counts.json',{name:len(ref[0]) for name,ref in refs.items()})
        log('gpu_benchmarking')
        images=baseline_images(roots[140],test,'full')
        timing=benchmark(detector,models,refs,images,out)
        write_report(out,metrics,timing,config)
        log('complete',gpu=config['gpu'],gpu_peak_allocated_mb=torch.cuda.max_memory_allocated()/1024**2)
    except BaseException as e:
        log('failed',error=str(e),traceback=traceback.format_exc());raise


if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--root',required=True);parser.add_argument('--output',required=True)
    main(parser.parse_args())
