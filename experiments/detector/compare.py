"""Evaluate the preregistered neutral-geometry ranker across contributor groups."""
import argparse
import json
import sys
from collections import Counter
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'training'))
from train import FEATURES, MARGIN, RIDGE, describe, fit, interval, load


def score(rows, fitting):
    eligible = [r for r in fitting if r['eligible']]
    weights = fit(eligible) if eligible else None
    for row in rows:
        row['learned'] = row['guarded'] = row['baseline']
        if not row['eligible'] or weights is None:
            continue
        assert row['feature'] in ('subject', 'region')
        assert row['a_safe']=='1' and row['b_safe']=='1'
        margin = float(row['difference'] @ weights)
        row['learned'] = int(np.sign(margin))
        if abs(margin) >= MARGIN:
            row['guarded'] = row['learned']
    return weights


def summary(rows):
    return {'all':describe(rows), 'eligible_only':describe([r for r in rows if r['eligible']]),
            'reason_counts':dict(Counter(r['reason'] for r in rows)),
            'guarded_minus_release_scene_macro_95pct':interval(rows)}


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    for name in ('human_replay','human_groups','editorial_replay','editorial_groups','output'):
        ap.add_argument(name,type=Path)
    args=ap.parse_args()
    human=load(args.human_replay,args.human_groups)
    editorial=load(args.editorial_replay,args.editorial_groups)
    for group in sorted({r['group'] for r in human}):
        score([r for r in human if r['group']==group],[r for r in human if r['group']!=group])
    human_result=summary(human)
    frozen_train=[r for r in human if r['split']=='train']
    weights=score(editorial,frozen_train)
    report={'margin':MARGIN,'ridge':RIDGE,'human_leave_one_group_out':human_result,
            'editorial_external':summary(editorial),'editorial_weights_fit':'fixed human training split only',
            'human_fit_pairs':sum(r['eligible'] for r in frozen_train),
            'human_fit_scenes':len({r['scene_id'] for r in frozen_train if r['eligible']}),
            'weights':dict(zip(FEATURES,weights)) if weights is not None else {}}
    args.output.write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps({k:report[k] for k in ('human_leave_one_group_out','editorial_external')},indent=2))
