"""Leave each photographer group out once using unchanged model hyperparameters."""
import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

from fit import boot, credit, load_features, metrics, predict, train


def pair_key(row):
    return (row["scene_id"],) + tuple(int(row[k]) for k in ("ax","ay","aw","ah","bx","by","bw","bh"))


def native_results(predictions, visible_pairs, native_input, replay_path):
    def read(path):
        with path.open() as f:
            return list(csv.DictReader(f,delimiter="\t"))
    observed=read(visible_pairs)
    if len(observed)!=len(predictions):
        raise ValueError("Inconsistent observed rows")
    by_key={}
    for raw,scored in zip(observed,predictions):
        if raw["scene_id"]!=scored["scene_id"] or int(raw["votes_a"])!=scored["a_votes"]:
            raise ValueError("Observed labels or scene mismatch")
        key=pair_key(raw)
        # Equivalent repeated comparisons must keep the same appearance score.
        if key in by_key and scored["prediction"]!=by_key[key]["prediction"]:
            raise ValueError("Ambiguous candidate pair")
        by_key[key]=scored
    native=read(native_input)
    replay=read(replay_path)
    if len(replay)!=len(native):
        raise ValueError("Native row count differs")
    records=[]
    for raw,old in zip(native,replay):
        raw.update(aw=raw["w"],ah=raw["h"],bw=raw["w"],bh=raw["h"])
        scored=by_key[pair_key(raw)]
        if raw["scene_id"]!=old["scene_id"] or (scored["truth"]>0)!=(old["preferred"]=="A"):
            raise ValueError("Mismatched native labels")
        baseline={"A":1,"B":-1,"tie":0}[old["prediction"]]
        eligible=old["eligible"]=="1"
        learned=scored["prediction"]
        guarded=learned if eligible and abs(scored["logit"])>=.35 else baseline
        records.append((scored["truth"],baseline,learned,guarded,eligible))
    def detail(rows):
        if not rows: return {"pairs":0}
        def acc(i): return sum(credit(row[i],row[0]) for row in rows)/len(rows)
        return {"pairs":len(rows),"baseline":acc(1),"observed_both_views":acc(2),"margin_and_baseline_gate":acc(3),
                "overrides":sum(r[1]!=r[3] for r in rows),
                "baseline_abstentions":sum(r[1]==0 for r in rows)}
    return {"all":detail(records),"eligible":detail([r for r in records if r[-1]])}


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("features",type=Path)
    ap.add_argument("output",type=Path)
    ap.add_argument("--observed",type=Path)
    ap.add_argument("--native",type=Path)
    ap.add_argument("--replay",type=Path)
    args=ap.parse_args()
    _,rows=load_features(args.features)
    groups=sorted({r["group"] for r in rows})
    order_hits=[]
    for group in groups:
        fitting=[r for r in rows if r["group"]!=group]
        hold=[r for r in rows if r["group"]==group]
        model=train(fitting)
        predict(hold,model)
        slot=np.sign(sum(r["truth"] for r in fitting))
        order_hits.extend(credit(slot,r["truth"]) for r in hold)
    subsets=defaultdict(list)
    for r in rows:
        subsets["equal_size" if r["equal_size"]=="1" else "size_change"].append(r)
        strength=max(r["fraction"],1-r["fraction"])
        subsets["unanimous" if strength==1 else "strong" if strength>=.8 else "weak"].append(r)
        level=(float(r["a_mean"])+float(r["b_mean"]))/2
        subsets["dark" if level<.25 else "bright" if level>.7 else "mid_luma"].append(r)
    result={"method":"leave-one-photographer-group-out, fixed ridge and features",
            "overall":metrics(rows),"group_interval":boot(rows),"training_majority_slot_accuracy":float(np.mean(order_hits)),
            "slices":{k:metrics(v) for k,v in sorted(subsets.items())},
            "per_group_nonidentifying_accuracy":sorted(metrics([r for r in rows if r["group"]==g])["scene_macro_accuracy"] for g in groups)}
    if args.replay:
        result["matched_native"]=native_results(rows,args.observed,args.native,args.replay)
    args.output.write_text(json.dumps(result,indent=2)+"\n")
    print(json.dumps({k:result[k] for k in ("overall","group_interval","training_majority_slot_accuracy","matched_native") if k in result}))


if __name__=="__main__":
    main()
