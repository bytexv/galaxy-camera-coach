"""Measure a frozen observed model against editor-selected crops and unvoted translations."""
import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path


def read_tsv(path):
    with path.open() as f:
        return list(csv.DictReader(f,delimiter="\t"))


def prepare(pairs, groups, out):
    group={r["scene_id"]:r["group"] for r in read_tsv(groups)}
    with out.open("w") as f:
        wr=csv.writer(f,delimiter="\t",lineterminator="\n")
        wr.writerow("scene_id group source_path ax ay aw ah bx by bw bh votes_a votes_b".split())
        for r in read_tsv(pairs):
            wr.writerow([r["scene_id"],group[r["scene_id"]],r["source_path"],r["ax"],r["ay"],r["w"],r["h"],
                         r["bx"],r["by"],r["w"],r["h"],0,0])


def evaluate(pairs, features, model, output):
    recipe=json.loads(model.read_text())
    choices=read_tsv(pairs)
    observed=read_tsv(features)
    if len(choices)!=len(observed):
        raise ValueError("Predictions and pairs differ in length")
    by_scene=defaultdict(list)
    by_group=defaultdict(list)
    margin_override=0
    for raw,f in zip(choices,observed):
        if raw["scene_id"]!=f["scene_id"] or int(f["votes_a"])+int(f["votes_b"]):
            raise ValueError("Expected unvoted proxy pair")
        delta=sum(w*(float(f["a_"+key])-float(f["b_"+key])) for key,w in zip(recipe["names"],recipe["weights"]))
        margin_override+=abs(delta)>=.35
        credit=.5 if delta==0 else float((delta>0)==(raw["preferred"]=="A"))
        by_scene[f["scene_id"]].append(credit)
        by_group[f["group"]].append(credit)
    means=[sum(v)/len(v) for v in by_scene.values()]
    result={"labels":"human editorial crop vs generated alternative; no pair votes",
            "scenes":len(by_scene),"groups":len(by_group),"pairs":len(choices),
            "model_editorial_agreement":sum(sum(v) for v in by_scene.values())/len(choices),
            "scene_macro":sum(means)/len(means), "above_margin":margin_override}
    output.write_text(json.dumps(result,indent=2)+"\n")
    print(result)


if __name__=="__main__":
    ap=argparse.ArgumentParser(description=__doc__)
    sub=ap.add_subparsers(dest="cmd",required=True)
    a=sub.add_parser("prepare")
    for key in ("pairs","groups","output"): a.add_argument(key,type=Path)
    b=sub.add_parser("evaluate")
    for key in ("pairs","features","model","output"): b.add_argument(key,type=Path)
    o=ap.parse_args()
    if o.cmd=="prepare": prepare(o.pairs,o.groups,o.output)
    else: evaluate(o.pairs,o.features,o.model,o.output)
