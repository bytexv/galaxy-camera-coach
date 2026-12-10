"""Arithmetic, selector-path and symmetry controls. These are not human preference labels."""
import csv
import math
from pathlib import Path
import struct
import subprocess
import tempfile
import zlib

HERE = Path(__file__).resolve().parent


def png(path, color):
    width, height = 144, 112
    data = b"".join(b"\0" + bytes(v for x in range(width) for v in color(x,y)) for y in range(height))
    def chunk(name, value):
        payload = name + value
        return struct.pack(">I", len(value)) + payload + struct.pack(">I", zlib.crc32(payload))
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(data)) + chunk(b"IEND", b""))


with tempfile.TemporaryDirectory(prefix="stillpoint-check-") as tmp:
    tmp = Path(tmp)
    png(tmp/"subject.png", lambda x,y: (205,70,44) if 43<=x<58 and 40<=y<57 else (40,46,52))
    png(tmp/"near-edge.png", lambda x,y: (205,70,44) if 32<=x<47 and 40<=y<57 else (40,46,52))
    png(tmp/"flat.png", lambda x,y: (80,80,80))
    png(tmp/"edge.png", lambda x,y: (157,157,157) if y<56 else (36,36,36))
    rows = [
        ("toward_target","subject.png",16,16,32,16,96,80,"A"),
        ("reverse","subject.png",32,16,16,16,96,80,"B"),
        ("label_flip","subject.png",16,16,32,16,96,80,"B"),
        ("half_pixel","subject.png",16,16,33,16,96,80,"A"),
        ("flat","flat.png",16,16,32,16,96,80,"A"),
        ("line","edge.png",16,16,32,16,96,80,"A"),
        ("invalid","subject.png",143,0,0,0,96,80,"B"),
        ("identical","subject.png",24,16,24,16,96,80,"B"),
        ("clips_subject","near-edge.png",14,16,34,16,96,80,"A"),
        ("tight_margin","near-edge.png",20,16,28,16,96,80,"A"),
        ("too_far","subject.png",0,16,48,16,96,80,"B"),
    ]
    table=tmp/"pairs.tsv"
    with table.open("w",newline="") as dst:
        w=csv.writer(dst,delimiter="\t",lineterminator="\n")
        w.writerow("scene_id source_path ax ay bx by w h preferred".split())
        w.writerows(rows)
    out=tmp/"out.tsv"
    command=["sh", str(HERE/"run.sh"), str(table), str(out)]
    subprocess.run(command, check=True)
    first=out.read_bytes()
    subprocess.run(command, check=True)
    assert first==out.read_bytes(), "Repeated replays must be byte-identical"
    with out.open() as f:
        scored={row["scene_id"]:row for row in csv.DictReader(f,delimiter="\t")}
    good=scored["toward_target"]
    assert good["eligible"]=="1" and good["feature"]=="region",good
    assert good["prediction"]=="A" and float(good["a_cost"])<float(good["b_cost"]),good
    reverse=scored["reverse"]
    assert reverse["prediction"]=="B" and good["a_cost"]==reverse["b_cost"] and good["b_cost"]==reverse["a_cost"]
    assert scored["label_flip"]["prediction"]==good["prediction"] and float(scored["label_flip"]["credit"])==0
    assert float(scored["half_pixel"]["neutral_x_px"])==24.5
    assert scored["flat"]["reason"]=="no_stable_anchor" and scored["line"]["reason"]=="non_translation_cost_path"
    assert scored["invalid"]["reason"]=="out_of_bounds" and scored["identical"]["reason"]=="identical_crop"
    assert scored["too_far"]["reason"]=="safety_gate" and scored["too_far"]["a_safety"]=="excess_unseen_area"
    assert scored["clips_subject"]["b_safety"]=="clips_region" and float(scored["clips_subject"]["b_subject_clipped"])>0
    assert scored["tight_margin"]["b_safety"]=="worsens_tight_clearance"
    for k in ("clips_subject","tight_margin","flat","line","invalid","identical","too_far"):
        assert scored[k]["prediction"]=="tie" and float(scored[k]["credit"])==.5 and scored[k]["eligible"]=="0"
    native=good["native_goal"]
    native_costs={k:float(good[col]) for k,col in (
        ("stay","native_current_cost"),("third_or_center","native_thirds_cost"),("center","native_center_cost"))}
    assert native in native_costs and math.isclose(native_costs[native],min(native_costs.values()),abs_tol=1e-6)
    expected=float(good["neutral_x_px"])+(float(good["neutral_anchor_x"])-float(good["released_target_x"]))*96
    assert math.isclose(expected,float(good["native_goal_crop_x_px"]),abs_tol=1e-5)
    header="row\tscene_id\tscene\tleft\ttop\tright\tbottom\n"
    detect=tmp/"first.tsv";track=tmp/"second.tsv"
    entries="5\tflat\tPortrait\t0.23\t0.3\t0.53\t0.76\n"
    detect.write_text(header+entries);track.write_text(header+entries)
    subprocess.run(command+["--subjects",str(detect),"--tracks",str(track)],check=True)
    with out.open() as f:
        sem={r["scene_id"]:r for r in csv.DictReader(f,delimiter="\t")}
    assert sem["flat"]["feature"]=="subject" and sem["flat"]["second_subject"]=="Portrait"
    assert abs(float(sem["flat"]["natural_y"])-1/3)<1e-6
    # Shift the revalidated subject while retaining identity; the app smooths its displayed
    # anchor after ranking. The second raw measurement must remain the cost input.
    track.write_text(header+"5\tflat\tPortrait\t0.33\t0.3\t0.63\t0.76\n")
    subprocess.run(command+["--subjects",str(detect),"--tracks",str(track)],check=True)
    with out.open() as f:
        shifted=next(r for r in csv.DictReader(f,delimiter="\t") if r["scene_id"]=="flat")
    assert math.isclose(float(shifted["neutral_anchor_x"]),.48,abs_tol=1e-6)
    assert .38 < float(shifted["released_anchor_x"]) < .48
    assert math.isclose(float(shifted["a_anchor_x"]),.48+8/96,abs_tol=1e-6)
    track.write_text(header)
    subprocess.run(command+["--subjects",str(detect),"--tracks",str(track)],check=True)
    with out.open() as f:
        lost={r["scene_id"]:r for r in csv.DictReader(f,delimiter="\t")}
    assert lost["flat"]["feature"]=="none" and lost["flat"]["second_subject"]==""
    print("PASS: separate detector and tracker observations; portrait goal; drop a lost track.")
    print("PASS: eleven synthetic controls, cost symmetry, native goal and deterministic repeat.")
