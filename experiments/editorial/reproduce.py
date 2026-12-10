#!/usr/bin/env python3
"""Rebuild the frozen Wikimedia Commons editorial crop pilot in a local directory.

Run `python3 reproduce.py --output DATA_DIR --verify-pixels` to retrieve the 56
pinned CC0 image revisions (~199 MiB), check content hashes and pixel correspondence,
and write pairs.tsv plus source/editor-disjoint groups.tsv. With a complete cache,
`--offline` performs no HTTP requests. Only pixel verification requires ffmpeg.

Each scene contains one published CropTool crop. Candidate alternatives are same-size
translations generated for this experiment. Nobody voted on those comparisons.
Coordinates are integer pixels from the top left of the unrotated original. Both
competing windows use the same width and height. Keep every scene and split group in one fold.

Ledger description_revision IDs resolve at https://commons.wikimedia.org/w/index.php?oldid=ID
and identify the attribution and CC0 declarations used in the audit. The current
file page is https://commons.wikimedia.org/?curid=PAGE_ID. Copyright and other
rights guidance: https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia
and https://creativecommons.org/publicdomain/zero/1.0/.
"""
import argparse
import csv
import hashlib
import io
import json
import math
from pathlib import Path
import random
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://commons.wikimedia.org/w/api.php"
USER_AGENT = "Stillpoint-CropResearch/1.0 (https://github.com/bytexv/galaxy-camera-coach)"
PAIR_FIELDS = "scene_id source_path ax ay bx by w h preferred".split()
HERE = Path(__file__).resolve().parent


def get(url, maximum):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    for attempt in range(2):
        try:
            with urllib.request.urlopen(request, timeout=40) as response:
                data = response.read(maximum + 1)
                if len(data) > maximum:
                    raise ValueError("Response exceeds the expected size")
                return data
        except urllib.error.HTTPError as error:
            if attempt or error.code not in (429, 503):
                raise
            delay = int(error.headers.get("Retry-After", "10"))
            if delay > 60:
                raise
            time.sleep(max(5, delay))
    raise RuntimeError("Download incomplete")


def check_bytes(data, item):
    if (len(data) != item["bytes"] or hashlib.sha256(data).hexdigest() != item["sha256"]
            or hashlib.sha1(data).hexdigest() != item["sha1"]):
        raise ValueError(f"Pinned bytes differ for Commons file {item['page_id']}")


def cached_image(path, item, offline):
    if path.is_file():
        data = path.read_bytes()
        check_bytes(data, item)
        return data
    if offline:
        raise FileNotFoundError(path.name)
    params = {
        "action": "query", "format": "json", "formatversion": 2, "maxlag": 5,
        "pageids": item["page_id"], "prop": "imageinfo", "iilimit": 1,
        "iistart": item["file_timestamp"], "iiprop": "url|sha1|timestamp|extmetadata",
        "iiextmetadatafilter": "LicenseShortName|LicenseUrl"
    }
    answer = json.loads(get(API + "?" + urllib.parse.urlencode(params), 256_000))
    info = answer["query"]["pages"][0]["imageinfo"][0]
    if info["timestamp"] != item["file_timestamp"] or info["sha1"] != item["sha1"]:
        raise ValueError("File revision no longer matches the ledger")
    metadata = info["extmetadata"]
    license_url = urllib.parse.urlparse(metadata["LicenseUrl"]["value"])
    if (metadata["LicenseShortName"]["value"] != "CC0" or license_url.hostname != "creativecommons.org"
            or not license_url.path.startswith("/publicdomain/zero/1.0")):
        raise ValueError("Commons no longer reports the verified CC0 dedication")
    url = urllib.parse.urlparse(info["url"])
    if url.scheme != "https" or url.hostname != "upload.wikimedia.org":
        raise ValueError("Expected an official Wikimedia media URL")
    time.sleep(.3)
    data = get(info["url"], item["bytes"])
    check_bytes(data, item)
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(data)
    Path(tmp.name).replace(path)
    return data


def decode_gray(data, width, height):
    proc = subprocess.run(["ffmpeg", "-v", "error", "-noautorotate", "-i", "pipe:0",
                           "-frames:v", "1", "-threads", "1", "-pix_fmt", "gray",
                           "-f", "rawvideo", "pipe:1"], input=data, stdout=subprocess.PIPE, check=True)
    if len(proc.stdout) != width * height:
        raise ValueError("Decoded dimensions differ from the ledger")
    return proc.stdout


def verify_geometry(original, derivative, scene):
    x, y, w, h = scene["editorial_crop_px"]
    width, height = scene["source"]["width"], scene["source"]["height"]
    src = decode_gray(original, width, height)
    dst = decode_gray(derivative, w, h)
    rng = random.Random(408)
    textured = 0
    for row in (0, 1):
        for col in (0, 1):
            joined = []
            for _ in range(1800):
                j = rng.randrange(row * h // 2 + 1, (row + 1) * h // 2 - 1)
                i = rng.randrange(col * w // 2 + 1, (col + 1) * w // 2 - 1)
                joined.append((src[(y+j)*width+x+i], dst[j*w+i]))
            n = len(joined)
            mean_a = sum(a for a, _ in joined) / n
            mean_b = sum(b for _, b in joined) / n
            mae = sum(abs(a-b) for a,b in joined) / n
            var_a = sum((a-mean_a)**2 for a,_ in joined)
            var_b = sum((b-mean_b)**2 for _,b in joined)
            if mae > 6:
                raise ValueError("Photometric match failed in a crop quadrant")
            if var_b > 25*n:
                textured += 1
                dot = sum((a-mean_a)*(b-mean_b) for a,b in joined)
                if dot / math.sqrt(max(1, var_a*var_b)) < .99:
                    raise ValueError("Spatial match failed in a textured crop quadrant")
    if not textured:
        raise ValueError("No textured quadrant supports spatial verification")


def pair_rows(scene, source_path):
    x, y, w, h = scene["editorial_crop_px"]
    for i, (bx, by) in enumerate(scene["unvoted_translations_px"]):
        a, b = ((x, y), (bx, by)) if i % 2 else ((bx, by), (x, y))
        yield [scene["scene_id"], str(source_path), *a, *b, w, h, "A" if i % 2 else "B"]


def tsv(header, rows):
    value = io.StringIO()
    writer = csv.writer(value, delimiter="\t", lineterminator="\n")
    writer.writerow(header)
    writer.writerows(rows)
    return value.getvalue()


def main():
    cmd = argparse.ArgumentParser(description=__doc__)
    cmd.add_argument("--output", required=True, type=Path, help="Local data directory outside the source tree")
    cmd.add_argument("--offline", action="store_true", help="Use already cached images; no requests")
    cmd.add_argument("--verify-pixels", action="store_true", help="Check spatial correspondence with ffmpeg")
    args = cmd.parse_args()
    if args.verify_pixels and not shutil.which("ffmpeg"):
        cmd.error("--verify-pixels requires ffmpeg")
    ledger = json.loads((HERE/"ledger.json").read_text(encoding="utf-8"))
    output = args.output.expanduser().resolve()
    output.mkdir(parents=True, exist_ok=True)
    all_pairs, canonical, groups = [], [], []
    for scene in ledger["scenes"]:
        scene_id = scene["scene_id"]
        original = output / "images" / (scene_id + "-source.jpg")
        crop = output / "images" / (scene_id + "-crop.jpg")
        source_bytes = cached_image(original, scene["source"], args.offline)
        crop_bytes = cached_image(crop, scene["derivative"], args.offline)
        if args.verify_pixels:
            verify_geometry(source_bytes, crop_bytes, scene)
        all_pairs.extend(pair_rows(scene, original))
        canonical.extend(pair_rows(scene, original.name))
        groups.append([scene_id, scene["split_group"]])
    digest = hashlib.sha256(tsv(PAIR_FIELDS, canonical).encode("utf-8")).hexdigest()
    if digest != ledger["canonical_pair_sha256"]:
        raise ValueError("The reconstructed geometry does not match the frozen ledger")
    for name, text in [("pairs.tsv", tsv(PAIR_FIELDS, all_pairs)), ("groups.tsv", tsv(["scene_id", "group"], groups))]:
        path = output/name
        if path.exists() and path.read_bytes() != text.encode("utf-8"):
            raise FileExistsError(f"{name} exists with different contents; choose a new output directory")
        path.write_bytes(text.encode("utf-8"))
    print(f"{len(groups)} scenes, {len(all_pairs)} editorial proxy pairs, canonical SHA-256 {digest}")


if __name__ == "__main__":
    main()
