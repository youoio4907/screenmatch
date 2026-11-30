"""Matched CLIP / released VisualPhishNet distillation, replaying 70 -> 140 images.

No held-out pixels are decoded until both branches and thresholds are locked.
Historical CLIP results are compared separately, never used to select models.
"""
import argparse
import copy
import hashlib
import json
import os
import random
import shutil
import sys
import time
import traceback
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import open_clip
import torch
import torchvision
from PIL import Image
from torch import nn
from skimage.transform import resize

import mobile70_core as c70
import mobile140_core as c140
from visualphishnet_model import VisualPhishNet


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def seed_all(seed):
    random.seed(seed); np.random.seed(seed); torch.manual_seed(seed)
    torch.cuda.manual_seed_all(seed)


def cpu_state(model):
    return {k:v.detach().cpu().clone() for k,v in model.state_dict().items()}


class VPScreenshots(torch.utils.data.Dataset):
    def __init__(self, root, rows):
        self.images = []
        for r in rows:
            with Image.open(Path(root)/r['file']) as im:
                crop = c70.upper_square(im.convert('RGB'))
                array = resize(np.asarray(crop), (224,224), anti_aliasing=True).astype('float32')
                self.images.append(torch.from_numpy(array.transpose(2,0,1).copy()))

    def __len__(self): return len(self.images)
    def __getitem__(self, i): return self.images[i],i


def build_teacher(name, root, device, weights):
    if name == 'clip':
        model,_,_ = open_clip.create_model_and_transforms('ViT-B-32', pretrained='openai',
                                                         device=device, cache_dir=str(root/'cache/open_clip'))
    else:
        model = VisualPhishNet().to(device)
        model.load_state_dict(torch.load(weights,map_location='cpu')['state_dict'])
    return model.eval().requires_grad_(False)


def raw_features(name, model, root, rows, device):
    ds = c70.Screenshots(root, rows, teacher=True) if name == 'clip' else VPScreenshots(root,rows)
    # Normalize both 512-dimensional backbones before the identical trainable adapter.
    return c70.embed(model, ds, device, clip=name=='clip')


def fit_head(raw, rows, initial, device, status):
    head = c70.TeacherHead().to(device); head.load_state_dict(initial)
    optimizer = torch.optim.AdamW(head.parameters(),lr=1e-3,weight_decay=1e-3)
    train = torch.tensor(raw['train'],device=device); val = torch.tensor(raw['validation'],device=device)
    triplets = c70.triplet_indices(rows['train'],device)
    best_key,best_state,best_epoch,stale = None,None,0,0
    for epoch in range(1,151):
        head.train(); optimizer.zero_grad(set_to_none=True)
        loss = c70.triplet_loss(head(train),triplets)
        assert torch.isfinite(loss)
        loss.backward();optimizer.step()
        if epoch == 1 or epoch % 5 == 0:
            with torch.no_grad(): zt,zv = head(train).cpu().numpy(),head(val).cpu().numpy()
            ref = c70.references(rows['train'],zt)
            threshold = c70.calibrate(rows['validation'],zv,ref)
            m = c70.evaluate(rows['validation'],zv,ref,threshold)
            key = c70.selection_key(m,float(loss))
            if best_key is None or key > best_key:
                best_key,best_state,best_epoch,stale = key,cpu_state(head),epoch,0
            else: stale += 5
            status('teacher_head',epoch=epoch,loss=float(loss),best_epoch=best_epoch,
                   validation_target_accepted=m['target_correct_accepted'])
            if stale >= 40: break
    head.load_state_dict(best_state);head.eval().requires_grad_(False)
    return head,best_epoch,epoch


def fit_student(stage, data_root, rows, targets, initial, out, device, seed, status):
    core = c70 if stage == 70 else c140
    out.mkdir(parents=True)
    student = c70.Student(pretrained=False).to(device);student.load_state_dict(initial)
    train_clean = c70.Screenshots(data_root,rows['train'])
    val_clean = c70.Screenshots(data_root,rows['validation'])
    target = torch.tensor(targets['train'],device=device)
    best_key,best_state,best_epoch,stale = None,None,0,0

    def validation():
        zt,zv = c70.embed(student,train_clean,device),c70.embed(student,val_clean,device)
        loss = float(1-(zv*targets['validation']).sum(-1).mean())
        ref = core.references(rows['train'],zt)
        threshold = c70.calibrate(rows['validation'],zv,ref)
        metrics = c70.evaluate(rows['validation'],zv,ref,threshold)
        return loss,ref,threshold,metrics

    if stage == 140:
        loss,_,_,m = validation();best_key=c70.selection_key(m,loss);best_state=cpu_state(student)
        c70.save_json(out/'epoch0_validation.json',m)
    optimizer = torch.optim.AdamW([
        {'params':student.features.parameters(),'lr':1e-4 if stage==70 else 1e-5},
        {'params':student.projection.parameters(),'lr':1e-3 if stage==70 else 1e-4}],weight_decay=1e-4)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer,T_max=80,eta_min=1e-6)
    loader = torch.utils.data.DataLoader(c70.Screenshots(data_root,rows['train'],augment=True),
             batch_size=14,shuffle=True,num_workers=0,generator=torch.Generator().manual_seed(seed))
    # Reset after model construction and epoch-0 evaluation: both branches see identical augmentation RNG.
    seed_all(seed)
    history = []
    for epoch in range(1,81):
        student.train()
        for layer in student.modules():
            if isinstance(layer,nn.BatchNorm2d):layer.eval()
        for p in student.features.parameters():p.requires_grad_(stage==140 or epoch>5)
        total = 0.
        for x,ids in loader:
            optimizer.zero_grad(set_to_none=True)
            z = student(x.to(device));loss=(1-(z*target[ids.to(device)]).sum(-1)).mean()
            assert torch.isfinite(loss)
            loss.backward();torch.nn.utils.clip_grad_norm_(student.parameters(),5.)
            optimizer.step();total+=float(loss)*len(ids)
        scheduler.step()
        if epoch==1 or epoch%5==0:
            vl,_,threshold,m=validation();key=c70.selection_key(m,vl)
            if best_key is None or key>best_key:
                best_key,best_state,best_epoch,stale=key,cpu_state(student),epoch,0
            else: stale=stale+5 if stage==70 else epoch-best_epoch
            event={'epoch':epoch,'loss':total/len(rows['train']),'validation_loss':vl,
                   'validation_target_accepted':m['target_correct_accepted'],
                   'validation_top1':m['target_top1_correct_without_rejection'],
                   'best_epoch':best_epoch,'threshold':threshold}
            history.append(event);status('student_training',dataset_stage=stage,**event)
            if stale>=25:break
    student.load_state_dict(best_state);student.eval()
    vl,ref,threshold,m=validation()
    torch.save({'state_dict':best_state,'best_epoch':best_epoch,'embedding_dim':256},out/'student_fp32.pt')
    c70.save_reference(out/'student_fp32_reference.npz',ref,threshold,'student_fp32')
    c70.save_json(out/'student_validation.json',m);c70.save_json(out/'history.json',history)
    c70.save_json(out/'selection_lock.json',{'best_epoch':best_epoch,'epochs_run':epoch,
        'threshold':threshold,'checkpoint_sha256':digest(out/'student_fp32.pt'),
        'time_utc':datetime.now(timezone.utc).isoformat(),'tests_used_for_selection':False})
    return best_state


def main(args):
    root,out=Path(args.root).resolve(),Path(args.output).resolve()
    out.mkdir(parents=True,exist_ok=False)
    started=time.time()
    def status(event,**details):
        item={'event':event,'time_utc':datetime.now(timezone.utc).isoformat(),
              'elapsed_seconds':round(time.time()-started,2),**details}
        c70.save_json(out/'status.json',item)
        with (out/'log.jsonl').open('a') as f:f.write(json.dumps(item)+'\n')
        print(json.dumps(item),flush=True)
    try:
        torch.set_num_threads(4);torch.backends.cudnn.deterministic=True;torch.backends.cudnn.benchmark=False
        assert torch.cuda.is_available();device=torch.device('cuda:0')
        torch.hub.set_dir(str(root/'cache/torch'))
        paths={70:Path(args.data70),140:Path(args.data140)}
        allrows={70:c70.load_records(paths[70]),140:c140.load_records(paths[140])}
        # Hash checks read bytes, but no held-out image decoding/features/model selection occur here.
        rows={n:{s:[r for r in rs if r['split']==s] for s in ['train','validation','test','test_new']}
              for n,rs in allrows.items()}
        old={r['sha256']:(r['split'],r['capture_group']) for r in allrows[70]}
        new={r['sha256']:(r['split'],r['capture_group']) for r in allrows[140]}
        assert all(new[k]==v for k,v in old.items())
        seed_all(args.seed);initial_head=cpu_state(c70.TeacherHead())
        seed_all(args.seed);initial_student=cpu_state(c70.Student(pretrained=True))
        torch.save({'head':initial_head,'student':initial_student},out/'shared_initialization.pt')
        config={**vars(args),'teacher_backbones_frozen':True,'teacher_adapter':'512->256 normalized linear; triplet margin0.2 on 70 training split; frozen in140',
                'student':'MobileNetV3-Small ImageNet + Linear576->256 + L2 normalization',
                'shared_initialization_sha256':digest(out/'shared_initialization.pt'),
                'student_augmentation_rng':'same reset seed and batch shuffle in each branch and stage',
                'protocol':'Replay train_mobile70.py then continue_mobile140.py schedules; validation-only checkpoint and threshold selection',
                'vp_model':'PhishingBaseline pretrained VGG16 + Conv3x3/ReLU + GlobalAveragePooling; differs from original 5x5/max-pool notebook',
                'vp_weights_sha256':digest(args.weights),'crop':'top square then224; all models see same region',
                'teacher_preprocessing':{'clip':'PIL bicubic, CLIP RGB mean/std','visualphishnet':'skimage bilinear antialias, RGB[0,1] as released implementation'},
                'student_preprocessing':'unchanged PIL bicubic/ImageNet normalization and training augmentation',
                'evaluation':'train page prototypes, cosine similarity, per-model max(validation other)+1e-6; differs from original VP raw MSE retrieval',
                'split_sizes':{n:{s:len(rs) for s,rs in split.items()} for n,split in rows.items()},
                'manifest_hashes':{n:digest(p/'manifest.jsonl') for n,p in paths.items()},
                'test_policy':'Both branches locked before decoding either test. Both test sets have been inspected in prior historical experiments.',
                'torch':torch.__version__,'torchvision':torchvision.__version__,'python':sys.version,
                'gpu':torch.cuda.get_device_name(0),'visible_gpu':os.getenv('CUDA_VISIBLE_DEVICES')}
        c70.save_json(out/'config.json',config)
        (out/'code').mkdir()
        for filename in ['compare_visualphishnet.py','visualphishnet_model.py','mobile70_core.py','mobile140_core.py']:
            shutil.copy2(Path(__file__).parent/filename,out/'code'/filename)
        for name in ['clip','visualphishnet']:
            branch=out/name;branch.mkdir()
            log=lambda event,**kw:status(event,branch=name,**kw)
            log('extracting_train_validation',tests='not decoded')
            model=build_teacher(name,root,device,args.weights)
            raw={n:{s:raw_features(name,model,paths[n],rows[n][s],device) for s in ['train','validation']} for n in [70,140]}
            del model;torch.cuda.empty_cache()
            for n in [70,140]:np.savez_compressed(branch/f'raw_{n}_train_validation.npz',**raw[n])
            seed_all(args.seed)
            head,head_epoch,head_epochs=fit_head(raw[70],rows[70],initial_head,device,log)
            torch.save({'head_state_dict':cpu_state(head),'best_epoch':head_epoch,'epochs_run':head_epochs},branch/'teacher_head.pt')
            targets={}
            with torch.no_grad():
                for n in [70,140]:targets[n]={s:head(torch.tensor(z,device=device)).cpu().numpy() for s,z in raw[n].items()}
            teacher_locks={}
            for n in [70,140]:
                core=c70 if n==70 else c140
                teacher_locks[str(n)]={}
                for kind,z in [('backbone_cosine',raw[n]),('teacher',targets[n])]:
                    ref=core.references(rows[n]['train'],z['train'])
                    threshold=c70.calibrate(rows[n]['validation'],z['validation'],ref)
                    teacher_locks[str(n)][kind]={'threshold':threshold,
                        'validation':c70.evaluate(rows[n]['validation'],z['validation'],ref,threshold)}
            c70.save_json(branch/'teacher_selection_lock.json',{
                'time_utc':datetime.now(timezone.utc).isoformat(),'head_sha256':digest(branch/'teacher_head.pt'),
                'models':teacher_locks,'tests_used_for_selection':False})
            del head;torch.cuda.empty_cache()
            state=initial_student
            for n in [70,140]:
                state=fit_student(n,paths[n],rows[n],targets[n],state,branch/f'stage{n}',device,args.seed,log)
        locks={name:{str(n):json.loads((out/name/f'stage{n}/selection_lock.json').read_text())
                     for n in [70,140]} for name in ['clip','visualphishnet']}
        c70.save_json(out/'all_selections_locked.json',{'time_utc':datetime.now(timezone.utc).isoformat(),'selections':locks})
        status('final_evaluation',all_branches_locked=True)
        for name in ['clip','visualphishnet']:
            branch=out/name
            model=build_teacher(name,root,device,args.weights)
            head=c70.TeacherHead().to(device)
            head.load_state_dict(torch.load(branch/'teacher_head.pt',map_location='cpu')['head_state_dict']);head.eval()
            result={}
            for n in [70,140]:
                core=c70 if n==70 else c140
                with np.load(branch/f'raw_{n}_train_validation.npz') as f:raw={s:f[s].copy() for s in f.files}
                raw.update({s:raw_features(name,model,paths[n],rs,device) for s,rs in rows[n].items() if rs and s.startswith('test')})
                with torch.no_grad():adapted={s:head(torch.tensor(z,device=device)).cpu().numpy() for s,z in raw.items()}
                student=c70.Student(pretrained=False).to(device)
                stage=branch/f'stage{n}'
                student.load_state_dict(torch.load(stage/'student_fp32.pt',map_location='cpu')['state_dict']);student.eval()
                student_z={s:c70.embed(student,c70.Screenshots(paths[n],rows[n][s]),device) for s in raw}
                metrics={}
                for kind,z in [('backbone_cosine',raw),('teacher',adapted),('student_fp32',student_z)]:
                    ref=core.references(rows[n]['train'],z['train']);threshold=c70.calibrate(rows[n]['validation'],z['validation'],ref)
                    if kind=='student_fp32':assert threshold==locks[name][str(n)]['threshold']
                    else:
                        teacher_lock=json.loads((branch/'teacher_selection_lock.json').read_text())
                        assert threshold==teacher_lock['models'][str(n)][kind]['threshold']
                    c70.save_reference(stage/f'{kind}_reference.npz',ref,threshold,kind)
                    metrics[kind]={s:c70.evaluate(rows[n][s],features,ref,threshold) for s,features in z.items() if s!='train'}
                c70.save_json(stage/'metrics.json',metrics);result[str(n)]=metrics
                if n==140:
                    student.cpu()
                    torch.onnx.export(student,torch.zeros(1,3,224,224),stage/'student_fp32.onnx',opset_version=17,
                         input_names=['image'],output_names=['embedding'],dynamic_axes={'image':{0:'batch'},'embedding':{0:'batch'}})
                    import onnxruntime as ort
                    session=ort.InferenceSession(str(stage/'student_fp32.onnx'),providers=['CPUExecutionProvider'])
                    ds=c70.Screenshots(paths[n],rows[n]['validation']);x=torch.stack([ds[i][0] for i in range(len(ds))])
                    with torch.no_grad():expected=student(x).numpy()
                    observed=session.run(None,{'image':x.numpy()})[0]
                    np.testing.assert_allclose(observed,expected,rtol=1e-4,atol=2e-5)
                    c70.save_json(stage/'onnx_check.json',{'passed':True,'samples':len(ds),'max_absolute_error':float(np.max(np.abs(expected-observed)))})
                del student
            c70.save_json(branch/'metrics.json',result)
            del model,head;torch.cuda.empty_cache()
        status('complete',gpu_peak_allocated_mb=torch.cuda.max_memory_allocated()/1024**2)
    except BaseException as e:
        status('failed',error=str(e),traceback=traceback.format_exc());raise


if __name__=='__main__':
    p=argparse.ArgumentParser()
    for key in ['root','output','data70','data140','weights']:p.add_argument('--'+key,required=True)
    p.add_argument('--seed',type=int,default=20261124)
    main(p.parse_args())
