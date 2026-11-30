"""v2 dataset adapters; v1 model/preprocessing/evaluation remain unchanged."""
from mobile70_core import *
from collections import Counter


def load_records(data_root):
    root = Path(data_root)
    rows = [json.loads(s) for s in (root / 'manifest.jsonl').read_text().splitlines()]
    assert len(rows) == 140
    groups, digests = defaultdict(set), set()
    for r in rows:
        digest = hashlib.sha256((root / r['file']).read_bytes()).hexdigest()
        assert digest == r['sha256'] and digest not in digests
        digests.add(digest)
        groups[r['capture_group']].add(r['split'])
        r['label'] = BRANDS.index(r['brand_id']) if r['brand_id'] in BRANDS else -1
    assert len(groups) == 70 and all(len(s) == 1 for s in groups.values())
    assert Counter(r['split'] for r in rows) == {'train':88,'validation':24,'test':14,'test_new':14}
    return rows


def references(rows, embeddings):
    groups = defaultdict(list)
    for i, r in enumerate(rows):
        assert r['split'] == 'train'
        if r['label'] >= 0:
            groups[r['capture_group']].append(i)
    vectors, labels, ids = [], [], []
    for group, indexes in sorted(groups.items()):
        v = embeddings[indexes].mean(0)
        vectors.append(v / max(np.linalg.norm(v), 1e-12))
        labels.append(rows[indexes[0]]['label'])
        ids.append(group)
    assert len(vectors) == 30
    return np.stack(vectors), np.asarray(labels), ids
