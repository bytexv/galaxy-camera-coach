"""Fit and audit a compact antisymmetric ranker on a frozen baseline replay TSV."""
import argparse
import csv
import hashlib
import json
from collections import Counter, defaultdict
from pathlib import Path
from time import perf_counter_ns

import numpy as np

FEATURES = ("center_dist_x", "center_dist_y", "third_dist_x", "third_dist_y",
            "room_x", "room_y", "anchor_y", "symmetry_center", "side_contrast_dx",
            "vertical_contrast_dy", "motion_x", "motion_y")
MARGIN = 0.35
RIDGE = 0.15
SEED = 20261210


def split(group):
    value = int.from_bytes(hashlib.sha256(("stillpoint-pair-v1/" + group).encode()).digest()[:8], "big") % 10
    if value < 2:
        return "test"
    return "validation" if value == 2 else "train"


def load(replay, groups):
    with groups.open() as file:
        owners = {row["scene_id"]: row["group"] for row in csv.DictReader(file, delimiter="\t")}
    with replay.open() as file:
        rows = list(csv.DictReader(file, delimiter="\t"))
    if not rows:
        raise ValueError("No pair rows")
    for row in rows:
        row["group"] = owners[row["scene_id"]]
        row["split"] = split(row["group"])
        row["eligible"] = row["eligible"] == "1"
        row["truth"] = {"A": 1, "B": -1}[row["preferred"].upper()]
        row["baseline"] = {"A": 1, "B": -1, "tie": 0}[row["prediction"]]
        if row["eligible"]:
            row["difference"] = np.array([float(row["a_" + name]) - float(row["b_" + name])
                                          for name in FEATURES])
            if not np.isfinite(row["difference"]).all():
                raise ValueError("Non-finite eligible feature")
    return rows


def fit(train):
    if not train:
        raise ValueError("No eligible training pairs")
    counts = Counter(row["scene_id"] for row in train)
    weights = np.array([1.0 / counts[row["scene_id"]] for row in train])
    weights /= weights.sum()
    x = np.stack([row["truth"] * row["difference"] for row in train])
    scale = np.sqrt(weights @ (x * x))
    scale[scale < 1e-8] = 1
    x = x / scale
    beta = np.zeros(len(FEATURES))
    for _ in range(60):
        probability_wrong = 1 / (1 + np.exp(np.clip(x @ beta, -40, 40)))
        gradient = RIDGE * beta - x.T @ (weights * probability_wrong)
        curvature = weights * probability_wrong * (1 - probability_wrong)
        hessian = (x.T * curvature) @ x + RIDGE * np.eye(len(beta))
        step = np.linalg.solve(hessian, gradient)
        beta -= step
        if np.max(np.abs(step)) < 1e-10:
            break
    return beta / scale


def credit(prediction, truth):
    return 0.5 if prediction == 0 else float(prediction == truth)


def describe(rows):
    if not rows:
        return {"pairs": 0, "scenes": 0, "groups": 0}
    by_scene = defaultdict(list)
    for row in rows:
        by_scene[row["scene_id"]].append(row)
    def mean(items, model):
        return sum(credit(r[model], r["truth"]) for r in items) / len(items)
    names = ("baseline", "learned", "guarded")
    return {"pairs": len(rows), "scenes": len(by_scene), "groups": len({r["group"] for r in rows}),
            "eligible": sum(r["eligible"] for r in rows),
            "pair_accuracy": {key: mean(rows, key) for key in names},
            "scene_accuracy": {key: sum(mean(s, key) for s in by_scene.values()) / len(by_scene) for key in names},
            "overrides": sum(r["guarded"] != r["baseline"] for r in rows),
            "improved": sum(credit(r["guarded"],r["truth"]) > credit(r["baseline"],r["truth"]) for r in rows),
            "regressed": sum(credit(r["guarded"],r["truth"]) < credit(r["baseline"],r["truth"]) for r in rows),
            "baseline_ties": sum(r["baseline"] == 0 for r in rows)}


def interval(rows):
    groups = defaultdict(lambda: defaultdict(list))
    for row in rows:
        groups[row["group"]][row["scene_id"]].append(
            credit(row["guarded"],row["truth"]) - credit(row["baseline"],row["truth"]))
    if len(groups) < 2:
        return None
    scene_means = [[np.mean(x) for x in group.values()] for group in groups.values()]
    sums = np.array([sum(g) for g in scene_means])
    counts = np.array([len(g) for g in scene_means])
    rng = np.random.default_rng(SEED)
    draws = []
    for _ in range(2000):
        sample = rng.integers(0, len(groups), size=len(groups))
        draws.append(sums[sample].sum()/counts[sample].sum())
    return np.quantile(draws, [0.025, 0.975]).tolist()


def slices(rows):
    result = defaultdict(list)
    for r in rows:
        result["eligibility/" + r["reason"]].append(r)
        if r["feature"]:
            result["feature/" + r["feature"]].append(r)
        if r["scene"]:
            result["coach_scene/" + r["scene"]].append(r)
        if r["mean_luma"]:
            luma = float(r["mean_luma"])
            result["lighting/" + ("dark" if luma < 55 else "bright" if luma > 180 else "middle")].append(r)
        if r["eligible"]:
            edge = min(float(r[key]) for key in ("a_room_x","b_room_x","a_room_y","b_room_y"))
            result["clearance/" + ("near_edge" if edge < 0.08 else "interior")].append(r)
    return {key: describe(value) for key, value in sorted(result.items())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("replay", type=Path)
    parser.add_argument("groups", type=Path, help="TSV with scene_id and group")
    parser.add_argument("output", type=Path)
    parser.add_argument("--label-source", required=True)
    opts = parser.parse_args()
    rows = load(opts.replay, opts.groups)
    training_rows = [r for r in rows if r["eligible"] and r["split"]=="train"]
    # With no fit evidence the exact released decisions form the only candidate.
    coef = fit(training_rows) if training_rows else None
    for row in rows:
        row["learned"] = row["guarded"] = row["baseline"]
        if row["eligible"] and coef is not None:
            score = float(row["difference"] @ coef)
            row["learned"] = int(np.sign(score))
            if abs(score) >= MARGIN:
                row["guarded"] = row["learned"]
    parts = {name: [r for r in rows if r["split"]==name] for name in ("train","validation","test")}
    result = {"label_source": opts.label_source, "model": dict(zip(FEATURES,coef.tolist())) if coef is not None else None,
              "fit_status": "trained" if coef is not None else "no eligible training rows; released behavior retained",
              "ridge": RIDGE, "fallback_margin": MARGIN, "partition": {k: describe(v) for k,v in parts.items()},
              "test_eligible": describe([r for r in parts["test"] if r["eligible"]]),
              "test_paired_scene_delta_95pct": interval(parts["test"]), "test_slices": slices(parts["test"])}
    if coef is not None:
        sample = training_rows[0]["difference"]
        times = []
        for repeat in range(11):
            start = perf_counter_ns()
            for iteration in range(10000):
                _ = sample @ coef
            times.append((perf_counter_ns()-start)/10000)
        result["host_numpy_dot_median_ns"] = float(np.median(times))
    opts.output.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps({k:result[k] for k in ("label_source","partition","test_paired_scene_delta_95pct")},indent=2))


if __name__ == "__main__":
    main()
