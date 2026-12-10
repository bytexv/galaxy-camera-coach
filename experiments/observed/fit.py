"""Train a fixed, compact visual ranking model on observed crops and human vote fractions."""
import argparse
import csv
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"training"))
from train import credit, split

RIDGE = 0.15


def load_features(path, names=None):
    with path.open() as file:
        reader = csv.DictReader(file, delimiter="\t")
        feature_names = [key[2:] for key in reader.fieldnames if key.startswith("a_")]
        if names is not None and feature_names != names:
            raise ValueError("External feature schema differs")
        rows = list(reader)
    for row in rows:
        row["diff"] = np.array([float(row["a_"+f])-float(row["b_"+f]) for f in feature_names])
        row["group_split"] = split(row["group"])
        row["a_votes"], row["b_votes"] = int(row["votes_a"]), int(row["votes_b"])
        total = row["a_votes"] + row["b_votes"]
        if not total:
            raise ValueError("Missing pair votes")
        row["fraction"] = row["a_votes"] / total
        row["truth"] = int(np.sign(row["a_votes"]-row["b_votes"]))
    return feature_names, rows


def train(rows):
    scenes = Counter(row["scene_id"] for row in rows)
    w = np.array([1.0 / scenes[row["scene_id"]] for row in rows])
    w /= w.sum()
    x = np.stack([r["diff"] for r in rows])
    y = np.array([r["fraction"] for r in rows])
    scale = np.sqrt(w @ (x*x))
    scale[scale<1e-8] = 1
    x /= scale
    beta = np.zeros(x.shape[1])
    for _ in range(60):
        p = 1/(1+np.exp(-np.clip(x@beta,-40,40)))
        gradient = x.T@(w*(p-y)) + RIDGE*beta
        hessian = (x.T*(w*p*(1-p)))@x + RIDGE*np.eye(len(beta))
        step = np.linalg.solve(hessian,gradient)
        beta -= step
        if np.max(np.abs(step))<1e-10:
            break
    return beta/scale


def metrics(rows):
    decisive = [r for r in rows if r["truth"]]
    if not decisive:
        return {"pairs":len(rows),"decisive":0}
    by_scene = defaultdict(list)
    for r in decisive:
        by_scene[r["scene_id"]].append(credit(r["prediction"],r["truth"]))
    return {"pairs":len(rows),"decisive":len(decisive),"scenes":len(by_scene),
            "groups":len({r["group"] for r in decisive}),
            "majority_accuracy":sum(map(sum,by_scene.values()))/len(decisive),
            "scene_macro_accuracy":float(np.mean([np.mean(a) for a in by_scene.values()])),
            "agreement_with_individual_votes":float(np.mean([
                (.5 if not r["prediction"] else r["fraction"] if r["prediction"]>0 else 1-r["fraction"])
                for r in decisive])),
            "model_ties":sum(not r["prediction"] for r in decisive)}


def boot(rows):
    decisive=[r for r in rows if r["truth"]]
    groups=defaultdict(lambda:defaultdict(list))
    for r in decisive:
        groups[r["group"]][r["scene_id"]].append(credit(r["prediction"],r["truth"]))
    if len(groups)<2:
        return None
    totals=np.array([sum(np.mean(a) for a in group.values()) for group in groups.values()])
    counts=np.array([len(group) for group in groups.values()])
    rng=np.random.default_rng(20261210)
    draws=rng.integers(0,len(groups),size=(2000,len(groups)))
    return np.quantile(totals[draws].sum(axis=1)/counts[draws].sum(axis=1),[.025,.975]).tolist()


def predict(rows,model):
    for r in rows:
        r["logit"]=float(r["diff"]@model)
        r["prediction"]=int(np.sign(r["logit"]))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("features",type=Path)
    parser.add_argument("out",type=Path)
    parser.add_argument("--external",type=Path)
    opts=parser.parse_args()
    names,rows=load_features(opts.features)
    train_rows=[r for r in rows if r["group_split"]=="train"]
    if not train_rows:
        raise ValueError("No training scenes")
    model=train(train_rows)
    predict(rows,model)
    sets={s:[r for r in rows if r["group_split"]==s] for s in ("train","validation","test")}
    test=sets["test"]
    slices=defaultdict(list)
    for r in test:
        slices["same_size" if r["equal_size"]=="1" else "size_change"].append(r)
        slices["unanimous" if min(r["a_votes"],r["b_votes"])==0
               else "strong_majority" if max(r["fraction"],1-r["fraction"])>=.8
               else "weak_majority"].append(r)
        intensity=(float(r["a_mean"])+float(r["b_mean"]))/2
        slices["dark" if intensity<.25 else "bright" if intensity>.7 else "mid_luma"].append(r)
    opts.out.mkdir(parents=True,exist_ok=True)
    result={"protocol":"FCDB vote-fraction conditional logistic / visible luminance / group hash split",
            "names":names,"weights":model.tolist(),"ridge":RIDGE,
            "partitions":{k:metrics(v) for k,v in sets.items()},"test_group_bootstrap_95pct":boot(test),
            "test_slices":{k:metrics(v) for k,v in sorted(slices.items())}}
    if opts.external:
        _,external=load_features(opts.external,names)
        predict(external,model)
        result["editorial_external"]=[{k:r[k] for k in ("scene_id","truth","prediction","logit","a_votes","b_votes")}
                                      for r in external]
    (opts.out/"observed.json").write_text(json.dumps(result,indent=2)+"\n")
    (opts.out/"observed.weights").write_text("".join(format(val,".17g")+"\n" for val in model))
    with (opts.out/"observed-predictions.tsv").open("w") as f:
        wr=csv.writer(f,delimiter="\t",lineterminator="\n")
        wr.writerow(("scene_id","group_split","preferred","logit","prediction"))
        for r in rows:
            wr.writerow((r["scene_id"],r["group_split"],r["truth"],r["logit"],r["prediction"]))
    print(json.dumps(result["partitions"],indent=2))


if __name__=="__main__":
    main()
