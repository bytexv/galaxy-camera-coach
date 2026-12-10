"""Print ScoreCrops-compatible TSV from verified local JPEGs. No network access."""

import argparse
import csv
import hashlib
import json
from pathlib import Path
import sys


def verify(cache, item):
    path = (cache / item["cache_name"]).resolve(strict=True)
    if any(c in str(path) for c in "\t\r\n"):
        raise ValueError("ScoreCrops paths cannot contain tabs or newlines")
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest() != item["sha256"]:
        raise ValueError(f"Unexpected SHA-256 for {item['cache_name']}")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path, help="Directory with JPEGs named as in ledger.json")
    parser.add_argument("--verify-crops", action="store_true", help="Also require and verify the B reference files")
    args = parser.parse_args()
    ledger = json.loads(Path(__file__).with_name("ledger.json").read_text(encoding="utf-8"))
    rows = []
    for pair in ledger["pairs"]:
        source = verify(args.cache, pair["a"])
        if args.verify_crops:
            verify(args.cache, pair["b"])
        scene = pair["scene_id"]
        rows.append([scene, scene, source, *pair["rect_a"], *pair["rect_b"],
                     pair["votes"]["a"], pair["votes"]["b"]])
    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE, quotechar=None)
    writer.writerow("scene_id group source_path ax ay aw ah bx by bw bh votes_a votes_b".split())
    writer.writerows(rows)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        sys.exit(str(error))
