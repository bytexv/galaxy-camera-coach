"""Reproduce the pixel-free, scene-disjoint FCDB geometry diagnostic."""
import argparse
import csv
import hashlib
import json
import math
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlsplit

import numpy as np

RANKING_SHA256 = '686429927d1e017cd5b135f9fc616b2558b02d4d0602c475e98f45a80d77e743'
RIDGE = 0.15
SEED = 20261210


def digest(data):
    return hashlib.sha256(data).hexdigest()


def tsv(path, rows):
    with path.open('w', newline='') as file:
        writer = csv.writer(file, delimiter='\t', lineterminator='\n')
        writer.writerows(rows)


def collect(scenes):
    rows = []
    exclusions = Counter()
    groups = defaultdict(list)
    for scene in scenes:
        sid = str(scene['flickr_photo_id'])
        groups['id', sid].append(sid)
        groups['filename', Path(urlsplit(scene['url']).path).name.lower()].append(sid)
        pattern = []
        seen = set()
        for index, record in enumerate(scene['crops']):
            a, b = tuple(record['crop_0']), tuple(record['crop_1'])
            va, vb = record['vote_for_0'], record['vote_for_1']
            if (len(a) != 4 or len(b) != 4 or
                    any(type(v) != int or v < 0 for v in a + b + (va, vb)) or
                    min(*a[2:], *b[2:]) < 1):
                exclusions['malformed'] += 1
                continue
            pair = tuple(sorted((a, b)))
            pattern.append(pair)
            if a[2:] != b[2:]:
                exclusions['unequal_size'] += 1
            elif a == b:
                exclusions['coincident'] += 1
            elif va == vb:
                exclusions['vote_tie'] += 1
            elif pair in seen:
                exclusions['duplicate_pair'] += 1
            else:
                seen.add(pair)
                rows.append((sid, index, *a[:2], *b[:2], *a[2:], va, vb))
        if pattern:
            groups['geometry', tuple(sorted(pattern))].append(sid)
    return rows, groups, exclusions


def make_split(source_ids, shared_keys, metadata):
    parents = {sid: sid for sid in source_ids}
    known = set()
    for row in metadata:
        sid = str(row['fcdb_photo_id'])
        if sid not in parents:
            continue
        for field in ('AuthorProfileURL', 'OriginalMD5'):
            value = (row.get(field) or '').strip()
            if value:
                if field == 'AuthorProfileURL':
                    value = value.rstrip('/').lower()
                    known.add(sid)
                shared_keys[field, value].append(sid)

    def root(sid):
        while parents[sid] != sid:
            parents[sid] = parents[parents[sid]]
            sid = parents[sid]
        return sid

    repeated = Counter()
    for (kind, _), members in shared_keys.items():
        unique = sorted(set(members))
        if len(unique) > 1:
            repeated[kind] += 1
            for other in unique[1:]:
                parents[root(other)] = root(unique[0])
    members = defaultdict(list)
    for sid in sorted(source_ids):
        members[root(sid)].append(sid)
    result = {}
    for sids in members.values():
        group = ','.join(sids)
        hashed = hashlib.sha256(('stillpoint-pair-v1/' + group).encode()).digest()
        bucket = int.from_bytes(hashed[:8], 'big') % 10
        split = 'test' if bucket < 2 else 'validation' if bucket == 2 else 'train'
        group_hash = digest(group.encode())
        result.update((sid, (split, group_hash)) for sid in sids)
    return result, known, repeated


def features(x, y, w, h):
    u, v = x / w, y / h
    return np.column_stack((u, v, u * u, v * v, u * v))


def fit(x, y, weights):
    weights = weights / weights.sum()
    scale = np.sqrt(weights @ (x * x))
    scale[scale < 1e-8] = 1
    signed = y[:, None] * x / scale
    beta = np.zeros(signed.shape[1])
    for _ in range(50):
        p = 1 / (1 + np.exp(np.clip(signed @ beta, -40, 40)))
        gradient = RIDGE * beta - signed.T @ (weights * p)
        hessian = (signed.T * (weights * p * (1-p))) @ signed + RIDGE * np.eye(len(beta))
        step = np.linalg.solve(hessian, gradient)
        beta -= step
        if np.max(np.abs(step)) < 1e-10:
            break
    return beta / scale


def summarize(selected, sids, group_ids, score):
    idx = np.flatnonzero(selected)
    if not idx.size:
        return {'pairs': 0, 'scenes': 0}
    unique, scene_idx, n = np.unique(sids[idx], return_inverse=True, return_counts=True)
    macro = (np.stack([np.bincount(scene_idx, weights=s, minlength=len(unique)) for s in score[idx].T]) / n).mean(axis=1)
    means = lambda values: dict(zip(('learned', 'fixed', 'slot', 'neutral'), values.tolist()))
    return {'pairs': len(idx), 'scenes': len(unique), 'groups': len(np.unique(group_ids[idx])),
            'scene_macro_accuracy': means(macro), 'pair_micro_accuracy': means(score[idx].mean(axis=0))}


def intervals(sids, group_ids, score):
    group_by_scene = {}
    by_scene = defaultdict(list)
    for sid, gid, scores in zip(sids, group_ids, score):
        group_by_scene[sid] = gid
        by_scene[sid].append(scores[:2])
    by_group = defaultdict(list)
    for sid, scores in by_scene.items():
        by_group[group_by_scene[sid]].append(np.mean(scores, axis=0))
    sums = np.array([np.sum(items, axis=0) for items in by_group.values()])
    sizes = np.array([len(items) for items in by_group.values()])
    rng = np.random.default_rng(SEED)
    samples = []
    # Each cluster draw includes every scene and pair in that group.
    for _ in range(50):
        draws = rng.integers(len(sums), size=(100, len(sums)))
        pooled = sums[draws].sum(axis=1) / sizes[draws].sum(axis=1)[:, None]
        samples.extend(np.column_stack((pooled, pooled[:, 0] - pooled[:, 1])))
    bands = np.percentile(samples, [2.5, 97.5], axis=0)
    return dict(zip(('learned', 'fixed', 'learned_minus_fixed'), bands.T.tolist()))


def run(args):
    data = args.ranking.read_bytes()
    if digest(data) != RANKING_SHA256:
        raise ValueError('Unexpected annotation SHA-256')
    scenes = json.loads(data)
    scene_ids = {str(s['flickr_photo_id']) for s in scenes}
    if len(scene_ids) != len(scenes):
        raise ValueError('Duplicate source ID in pinned manifest')
    rows, keys, excluded = collect(scenes)
    md = args.oi_metadata.read_bytes() if args.oi_metadata else b'[]'
    split, known, repeated = make_split(scene_ids, keys, json.loads(md))
    args.output.mkdir(parents=True, exist_ok=True)
    split_path = args.output / 'split.tsv'
    tsv(split_path, [('scene_id', 'split', 'group_id', 'known_creator'),
                     *((sid, *split[sid], int(sid in known)) for sid in sorted(scene_ids))])
    sids = np.array([r[0] for r in rows])
    parts = np.array([split[s][0] for s in sids])
    group_ids = np.array([split[s][1] for s in sids])
    xy = np.array([r[2:] for r in rows], dtype=float)
    ax, ay, bx, by, w, h, va, vb = xy.T
    truth = np.sign(va - vb)
    x = features(ax, ay, w, h) - features(bx, by, w, h)
    train = parts == 'train'
    test = parts == 'test'
    counts = Counter(sids[train])
    weights = np.array([1 / counts[s] for s in sids[train]])
    beta = fit(x[train], truth[train], weights)
    margin = x @ beta
    learned = np.sign(margin)
    fixed_margin = ((bx/w - 0.25)**2 + (by/h - 0.25)**2) - ((ax/w - 0.25)**2 + (ay/h - 0.25)**2)
    fixed = np.where(np.abs(fixed_margin) < 1e-12, 0, np.sign(fixed_margin))
    slot = np.sign(truth[train].sum())
    predictions = np.column_stack((learned, fixed, np.full(len(x), slot), np.zeros(len(x))))
    score = (1 + truth[:, None] * predictions) / 2
    movement = np.hypot((ax-bx)/w, (ay-by)/h)
    slices = {'majority_3_2': np.maximum(va,vb)==3, 'majority_4_1': np.maximum(va,vb)==4,
              'unanimous_5_0': np.maximum(va,vb)==5, 'portrait': w<h, 'landscape': w>h, 'square': w==h,
              'move_under_0.10': movement<0.10, 'move_0.10_to_under_0.25': (movement>=0.10)&(movement<0.25),
              'move_at_least_0.25': movement>=0.25}
    result = {'ranking_sha256': digest(data), 'oi_metadata_sha256': digest(md), 'split_sha256': digest(split_path.read_bytes()),
              'source_scenes': len(scenes), 'eligible_pairs': len(x), 'excluded': dict(excluded),
              'known_creator_scenes':len(known), 'shared_identity_keys':dict(repeated), 'ridge': RIDGE,
              'features':['u','v','u_squared','v_squared','u_v'], 'weights': beta.tolist(),
              'majority_training_slot': 'A' if slot > 0 else 'B' if slot < 0 else 'tie',
              'parts': {s:summarize(parts==s, sids, group_ids, score) for s in ('train','validation','test')},
              'test_scene_macro_95pct_cluster_bootstrap':intervals(sids[test],group_ids[test],score[test]),
              'test_slices':{s:summarize(test & selected,sids,group_ids,score) for s,selected in slices.items()},
              'test_fixed_to_learned_improved':int((score[test,0]>score[test,1]).sum()),
              'test_fixed_to_learned_regressed':int((score[test,0]<score[test,1]).sum())}
    tsv(args.output/'predictions.tsv',[('scene_id','pair_index','split','votes_A','votes_B','learned_margin','fixed_margin'),
        *((r[0],r[1],s,r[-2],r[-1],round(m,12),round(f,12)) for r,s,m,f in zip(rows,parts,margin,fixed_margin))])
    (args.output/'report.json').write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps({k:result[k] for k in ('eligible_pairs','known_creator_scenes','shared_identity_keys','parts','test_scene_macro_95pct_cluster_bootstrap')},indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ranking', type=Path, required=True)
    parser.add_argument('--oi-metadata', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    run(parser.parse_args())
