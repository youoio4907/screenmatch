# Training functions preserved from the previous matched distillation experiment.
import hashlib, json, random
from pathlib import Path
from datetime import datetime, timezone
import numpy as np
import torch
from torch import nn
import mobile70_core as c70
import mobile140_core as c140

def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()

def seed_all(seed):
    random.seed(seed); np.random.seed(seed); torch.manual_seed(seed)
    torch.cuda.manual_seed_all(seed)

def cpu_state(model):
    return {k:v.detach().cpu().clone() for k,v in model.state_dict().items()}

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
