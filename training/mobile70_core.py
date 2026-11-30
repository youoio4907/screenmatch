"""Shared image preprocessing, metric learning, and reference-based evaluation."""
import hashlib
import json
from collections import defaultdict
from pathlib import Path

import numpy as np
import torch
from PIL import Image
from torch import nn
from torch.nn import functional as F
from torchvision import transforms as T
from torchvision.models import MobileNet_V3_Small_Weights, mobilenet_v3_small

BRANDS = ['naver', 'police', 'nhis', 'gov24', 'cjlogistics']
CLIP_MEAN = (0.48145466, 0.4578275, 0.40821073)
CLIP_STD = (0.26862954, 0.26130258, 0.27577711)
IMAGENET_MEAN = (0.485, 0.456, 0.406)
IMAGENET_STD = (0.229, 0.224, 0.225)


def save_json(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def load_records(data_root):
    root = Path(data_root)
    rows = [json.loads(s) for s in (root / 'manifest.jsonl').read_text().splitlines()]
    assert len(rows) == 70
    group_splits = defaultdict(set)
    for r in rows:
        assert hashlib.sha256((root / r['file']).read_bytes()).hexdigest() == r['sha256']
        group_splits[r['capture_group']].add(r['split'])
        r['label'] = BRANDS.index(r['brand_id']) if r['brand_id'] in BRANDS else -1
    assert len(group_splits) == 35 and all(len(s) == 1 for s in group_splits.values())
    return rows


def upper_square(image):
    """Keep the top width-by-width square; there is no browser address bar to remove."""
    w, h = image.size
    side = min(w, h)
    return image.crop((0, 0, side, side))


def image_transform(teacher=False, augment=False):
    operations = [T.Resize((224, 224), interpolation=T.InterpolationMode.BICUBIC, antialias=True)]
    if augment:
        # Preserve text orientation and the header. No flips, rotations, or large random crops.
        operations += [T.RandomAffine(degrees=0, translate=(0.015, 0.015), scale=(0.97, 1.03),
                                      interpolation=T.InterpolationMode.BILINEAR, fill=255),
                       T.ColorJitter(brightness=0.12, contrast=0.12, saturation=0.08),
                       T.RandomApply([T.GaussianBlur(3, sigma=(0.1, 0.6))], p=0.15)]
    operations += [T.ToTensor(), T.Normalize(CLIP_MEAN if teacher else IMAGENET_MEAN,
                                           CLIP_STD if teacher else IMAGENET_STD)]
    return T.Compose(operations)


class Screenshots(torch.utils.data.Dataset):
    def __init__(self, root, rows, teacher=False, augment=False):
        self.rows = rows
        self.transform = image_transform(teacher, augment)
        self.images = []
        for r in rows:
            with Image.open(Path(root) / r['file']) as im:
                self.images.append(upper_square(im.convert('RGB')))

    def __len__(self):
        return len(self.rows)

    def __getitem__(self, index):
        return self.transform(self.images[index]), index


class TeacherHead(nn.Module):
    def __init__(self, input_dim=512, embedding_dim=256):
        super().__init__()
        self.projection = nn.Linear(input_dim, embedding_dim)

    def forward(self, x):
        return F.normalize(self.projection(x), dim=-1)


class Student(nn.Module):
    def __init__(self, pretrained=True, embedding_dim=256):
        super().__init__()
        base = mobilenet_v3_small(weights=MobileNet_V3_Small_Weights.DEFAULT if pretrained else None)
        self.features = base.features
        self.pool = nn.AdaptiveAvgPool2d(1)
        self.projection = nn.Linear(576, embedding_dim)

    def forward(self, x):
        x = self.pool(self.features(x)).flatten(1)
        return F.normalize(self.projection(x), dim=-1)


def triplet_indices(rows, device):
    """Other sites are negatives only; positives must come from another page group."""
    triplets = []
    for a, anchor in enumerate(rows):
        if anchor['label'] < 0:
            continue
        positives = [p for p, r in enumerate(rows)
                     if r['label'] == anchor['label'] and r['capture_group'] != anchor['capture_group']]
        negatives = [n for n, r in enumerate(rows) if r['label'] != anchor['label']]
        triplets.extend((a, p, n) for p in positives for n in negatives)
    assert triplets, 'Need at least two distinct training pages per target brand'
    return torch.tensor(triplets, dtype=torch.long, device=device).T


def triplet_loss(z, indices, margin=0.2):
    a, p, n = indices
    positive = (z[a] * z[p]).sum(-1)
    negative = (z[a] * z[n]).sum(-1)
    return F.relu(margin - positive + negative).mean()


@torch.inference_mode()
def embed(model, dataset, device, batch_size=14, clip=False):
    model.eval()
    result = []
    loader = torch.utils.data.DataLoader(dataset, batch_size=batch_size, shuffle=False, num_workers=0)
    for x, _ in loader:
        x = x.to(device)
        z = model.encode_image(x, normalize=True) if clip else model(x)
        result.append(F.normalize(z.float(), dim=-1).cpu())
    return torch.cat(result).numpy()


def references(rows, embeddings):
    groups = defaultdict(list)
    for i, r in enumerate(rows):
        assert r['split'] == 'train', 'Reference DB must use training samples only'
        if r['label'] >= 0:
            groups[r['capture_group']].append(i)
    vectors, labels, ids = [], [], []
    for group, indexes in sorted(groups.items()):
        v = embeddings[indexes].mean(0)
        vectors.append(v / max(np.linalg.norm(v), 1e-12))
        labels.append(rows[indexes[0]]['label'])
        ids.append(group)
    assert len(vectors) == 15
    return np.stack(vectors), np.asarray(labels), ids


def scores(embeddings, reference):
    vectors, labels, _ = reference
    similarities = np.clip(embeddings @ vectors.T, -1.0, 1.0)
    per_brand = np.stack([similarities[:, labels == i].max(1) for i in range(len(BRANDS))], 1)
    return per_brand.max(1), per_brand.argmax(1), per_brand


def calibrate(rows, embeddings, reference):
    assert all(r['split'] == 'validation' for r in rows), 'Threshold uses validation only'
    best, pred, _ = scores(embeddings, reference)
    labels = np.asarray([r['label'] for r in rows])
    negative = labels < 0
    assert negative.any()
    # Small pilot operating point: zero observed false accepts on the four validation negatives.
    # The threshold is not a confidence probability or a guaranteed population FPR.
    threshold = float(best[negative].max()) + 1e-6
    return threshold


def evaluate(rows, embeddings, reference, threshold):
    best, pred, per_brand = scores(embeddings, reference)
    labels = np.asarray([r['label'] for r in rows])
    accepted = best >= threshold
    predicted = np.where(accepted, pred, -1)
    known, other = labels >= 0, labels < 0
    correct = predicted == labels
    by_brand = {b: {'correct': int(correct[labels == i].sum()), 'total': int((labels == i).sum())}
                for i, b in enumerate(BRANDS)}
    group_correct = defaultdict(list)
    items = []
    for i, r in enumerate(rows):
        group_correct[r['capture_group']].append(bool(correct[i]))
        items.append({'image_id': r['image_id'], 'capture_group': r['capture_group'],
                      'truth': r['brand_id'], 'nearest_brand': BRANDS[int(pred[i])],
                      'cosine_similarity': float(best[i]), 'threshold': threshold,
                      'accepted': bool(accepted[i]),
                      'prediction': BRANDS[int(predicted[i])] if predicted[i] >= 0 else 'unknown',
                      'correct': bool(correct[i]),
                      'brand_scores': {b: float(per_brand[i, j]) for j, b in enumerate(BRANDS)}})
    return {'samples': len(rows), 'threshold': threshold,
            'target_top1_correct_without_rejection': int((pred[known] == labels[known]).sum()),
            'target_samples': int(known.sum()),
            'target_correct_accepted': int(correct[known].sum()),
            'other_false_accepts': int(accepted[other].sum()), 'other_samples': int(other.sum()),
            'other_correct_rejected': int(correct[other].sum()),
            'overall_correct': int(correct.sum()),
            'overall_accuracy': float(correct.mean()), 'per_brand': by_brand,
            'page_group_accuracy_mean': float(np.mean([np.mean(v) for v in group_correct.values()])),
            'page_groups_all_views_correct': sum(all(v) for v in group_correct.values()),
            'page_groups': len(group_correct), 'predictions': items}


def selection_key(metrics, loss):
    return (metrics['target_correct_accepted'], metrics['target_top1_correct_without_rejection'], -float(loss))


def save_reference(path, reference, threshold, model_name):
    vectors, labels, groups = reference
    np.savez_compressed(path, embeddings=vectors.astype('float32'), labels=labels,
                        groups=np.asarray(groups), brands=np.asarray(BRANDS),
                        threshold=np.asarray(threshold), model=np.asarray(model_name))
