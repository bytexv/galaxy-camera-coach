"""Reconstruct the fixed Open Images / FCDB crop-preference sample in a data directory."""
import argparse
import csv
import hashlib
import json
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REVISION = "546a02124e137be508d52104c667cab05e3aae48"
ANNOTATIONS = f"https://raw.githubusercontent.com/yiling-chen/flickr-cropping-dataset/{REVISION}/ranking_annotation.json"
ANNOTATION_SHA = "686429927d1e017cd5b135f9fc616b2558b02d4d0602c475e98f45a80d77e743"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def aligned_matches(path, row):
    if sha(path) == row["aligned_sha256"]:
        return True
    # PNG metadata chunks can vary across repeat encodes, with identical decoded pixels.
    rgb = subprocess.check_output(["ffmpeg", "-v", "error", "-noautorotate", "-i", str(path),
                                   "-pix_fmt", "rgb24", "-frames:v", "1", "-f", "rawvideo", "pipe:1"])
    return (len(rgb) == 3 * int(row["label_width"]) * int(row["label_height"])
            and hashlib.sha256(rgb).hexdigest() == row["aligned_rgb_sha256"])


def ensure_file(path, expected, url, fetch):
    if not path.is_file():
        if not fetch:
            raise ValueError(f"Missing {path.name}. Supply the file or use --fetch.")
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
            incoming = Path(tmp.name)
        try:
            subprocess.run(["curl", "--proto", "=https", "--fail", "--silent", "--show-error",
                            "--max-time", "90", "--retry", "2", "--output", str(incoming), url], check=True)
            if sha(incoming) != expected:
                raise ValueError(f"Upstream bytes changed for {path.name}.")
            incoming.replace(path)
        finally:
            incoming.unlink(missing_ok=True)
    if sha(path) != expected:
        raise ValueError(f"SHA-256 mismatch for {path.name}.")


def local_image(row, scene, args):
    photo, oid, split = row["scene_id"], row["open_images_id"], row["oi_source_split"]
    if not re.fullmatch(r"[0-9]+", photo) or not re.fullmatch(r"[0-9a-f]{16}", oid) or split not in {"train","test","validation"}:
        raise ValueError("Unexpected image id or partition")
    archive = f"https://open-images-dataset.s3.amazonaws.com/{split}/{oid}.jpg"
    if (row["archive_url"] != archive or row["image_license"].rstrip("/") != "https://creativecommons.org/licenses/by/2.0"
            or float(row["oi_rotation_ccw"]) != 0 or not row["author"] or not row["original_landing_page"].rstrip("/").endswith("/" + photo)
            or scene["url"].split("/")[-1].split("_")[0] != photo):
        raise ValueError(f"Failed source identity or license record for {photo}")
    source = (args.images_from or args.data_dir / "source") / (photo + ".jpg")
    ensure_file(source, row["archive_sha256"], archive, args.fetch)
    width, height = int(row["label_width"]), int(row["label_height"])
    if row["transform"] == "identity":
        result = source
    elif row["transform"] == "resize-full-frame":
        result = args.data_dir / "annotation-size" / (photo + ".png")
        result.parent.mkdir(parents=True, exist_ok=True)
        if not result.exists():
            if not shutil.which("sips"):
                raise ValueError("Exact reproduction of the resized PNGs requires macOS sips or matching pregenerated PNGs.")
            with tempfile.TemporaryDirectory(dir=result.parent) as tmp:
                staged = Path(tmp) / (photo + ".png")
                subprocess.run(["sips", "-s", "format", "png", "-z", str(height), str(width), str(source),
                                "--out", str(staged)], check=True, stdout=subprocess.DEVNULL)
                if not aligned_matches(staged, row):
                    raise ValueError(f"Rasterizer output differs for {photo}")
                staged.replace(result)
    else:
        raise ValueError("Unknown transform")
    if not aligned_matches(result, row):
        raise ValueError(f"Aligned image differs for {photo}")
    return result.resolve(), width, height


def write_table(root, name, fields, rows):
    with (root / name).open("w", newline="", encoding="utf-8") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(fields.split())
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data-dir", type=Path, required=True, help="Private output and cache directory")
    parser.add_argument("--annotations", type=Path, help="Use an existing pinned FCDB JSON")
    parser.add_argument("--images-from", type=Path, help="Existing hash-verified <Flickr id>.jpg files")
    parser.add_argument("--fetch", action="store_true", help="Retrieve missing pinned JSON and listed S3 images")
    args = parser.parse_args()
    args.data_dir.mkdir(parents=True, exist_ok=True)
    annotations = args.annotations or args.data_dir / "ranking_annotation.json"
    ensure_file(annotations, ANNOTATION_SHA, ANNOTATIONS, args.fetch)
    scenes = {str(row["flickr_photo_id"]): row for row in json.loads(annotations.read_bytes())}
    observed, equal, groups = [], [], []
    with (HERE / "credits.tsv").open(encoding="utf-8", newline="") as credits:
        seen = set()
        for row in csv.DictReader(credits, delimiter="\t"):
            photo, group = row["scene_id"], row["group"]
            if photo in seen:
                raise ValueError(f"Duplicate source id {photo}")
            seen.add(photo)
            scene = scenes[photo]
            path, width, height = local_image(row, scene, args)
            pairs = {}
            for candidate in scene["crops"]:
                a, b = tuple(candidate["crop_0"]), tuple(candidate["crop_1"])
                va, vb = candidate["vote_for_0"], candidate["vote_for_1"]
                for x, y, w, h in (a, b):
                    if min(x,y) < 0 or min(w,h) < 1 or x+w > width or y+h > height:
                        raise ValueError(f"Invalid crop for {photo}")
                if a == b or va + vb == 0:
                    continue
                key = tuple(sorted((a,b)))
                if key in pairs:
                    aa, bb, old_a, old_b = pairs[key]
                    pairs[key] = (aa, bb, old_a + (va if aa == a else vb), old_b + (vb if aa == a else va))
                else:
                    pairs[key] = (a,b,va,vb)
            groups.append((photo, group))
            for a,b,va,vb in pairs.values():
                observed.append((photo, group, str(path), *a, *b, va, vb))
                if a[2:] == b[2:] and va != vb:
                    equal.append((photo, str(path), *a[:2], *b[:2], *a[2:], "A" if va > vb else "B"))
    write_table(args.data_dir,"observed.tsv","scene_id group source_path ax ay aw ah bx by bw bh votes_a votes_b",observed)
    write_table(args.data_dir,"image-pairs.tsv","scene_id source_path ax ay bx by w h preferred",equal)
    write_table(args.data_dir,"groups.tsv","scene_id group",groups)
    print(f"{len(groups)} photos, {len(observed)} voted pairs, {len(equal)} equal-size pairs")


if __name__ == "__main__":
    main()
