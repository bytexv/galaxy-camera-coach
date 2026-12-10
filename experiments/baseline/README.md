# Stillpoint 1.1.0 framing comparison

This desktop harness runs the **released geometry selector** on one neutral view shared by two translations. It also calls the release's own composition cost to compare those external candidates. The released application itself only evaluates three subject placements. It does not expose a general-purpose score for crop pairs.

The launcher reads `Coach.java` from commit `cc1abb4b10d5747f256d3877d30be1aa164a3afd` and checks its SHA-256, `db2d5bb9ec0ef32cc9548f77f17ea8d98a4cb9ccc4a32551a7c00474cec8b720`, before compiling. Reflection reads the release's selected track and calls its private `thirdOrCenter`, `withRoom` and `compositionCost` methods. The harness contains no fitted weights or reproduction of that cost formula. It uses local files and has no network client.

## Run

Use a checkout with the pinned Git object, a JDK 11 or later, Python 3, and a writable temporary directory. Set `JAVA_HOME` or put `java` and `javac` on PATH.

```sh
sh experiments/baseline/run.sh /path/to/pairs.tsv /path/to/comparison.tsv
sh experiments/baseline/run.sh /path/to/pairs.tsv /path/to/semantic-comparison.tsv \
    --subjects /path/to/detections.tsv --tracks /path/to/tracks.tsv
python3 experiments/baseline/test_replay.py
```

The tab-delimited input has this literal header.

```text
scene_id	source_path	ax	ay	bx	by	w	h	preferred
```

Each row specifies one local upright RGB source image and equal-size A/B rectangles. Coordinates are zero-based integer pixel edges `[x,x+w) × [y,y+h)` in the decoded raster. Source paths may be absolute or relative to the input table. If orientation tags are present, normalize the image and rectangles together upstream as Java ImageIO does not apply EXIF display orientation. Both candidate rectangles must fit in the source. Use `A` or `B` for a separately supplied preference. Source paths are omitted from the resulting table. Identical crops and out-of-bounds coordinates are reported as abstentions. Malformed tables or unreadable images are benchmark input errors.

## Neutral view and controls

1. Take the arithmetic midpoint of the two top-left positions, retaining the original crop size and half-pixel midpoints. Sample pixel centers to a grid at most 96 pixels on its longer side. A rendered reference crop is unnecessary. Candidate pixels beyond the neutral viewport are never examined.
2. Run a fresh default-sensitivity Coach at times 1,000 and 1,220 ms on the same static field of view. Its own two-sighting guard, region saliency, subject selection, competing lines and previous target are active. The default mode sends two direct 96-pixel-long-side samples and omits semantic detections. The optional Android detector mode supplies a 320-pixel-long-side sample reduced again to 96 for the first call, then a direct 96 sample for the next call. The first call takes a detector box, the second takes a separately revalidated track. Both modes use upright RGB and omit tap selection. Camera color conversion, detector timing, temporal scene change and physical movement are outside this still-image replay.
3. The release's actual `Result` provides the anchor and selected target. For a confirmed region or semantic subject, the harness calls the release's own feature constructor on the second sampled frame to recover the **unsmoothed** measured track used by the release's cost. It verifies that calling the original selector on that measurement and prior track reproduces the actual returned target exactly, then uses its released helpers to recover the inputs of its three cost calls. `native_current_cost`, `native_thirds_cost` (the release's safe third-or-center), and `native_center_cost` are those three exact cost evaluations. `released_target_x/y` and `released_anchor_x/y` come directly from `Coach.update`. The latter are the smoothed anchor used on screen. Candidate costs use `neutral_anchor_x/y`, the raw measurement from the second frame. `native_goal` identifies a matching target; when multiple assignments have identical coordinates, `stay` takes precedence, then `third_or_center`. `native_goal_crop_x/y_px` translate that suggestion back into a hypothetical source rectangle. `native_goal_in_source` distinguishes an observable source rectangle from a target for which no pixels exist.
4. For each external candidate with origin `c`, move the anchor by `dx=(neutral_x-c_x)/w`, `dy=(neutral_y-c_y)/h` in normalized display coordinates. Apply these coordinates to the **same neutral track**, third-or-center ideal, and measured side/vertical contrast. Lower released cost wins. This external translation comparison is an adaptation. It cannot evaluate a new subject revealed by crop B, perspective changes, zoom, or changes in aspect ratio.
5. A released fallback or line winner does not yield a region translation comparison. The comparison also abstains if either candidate intersects less than 80% of the neutral viewport, clips the measured region, or worsens a previously tight subject margin below the release's `withRoom` margin. These last checks are explicit **evaluation guards**. A safe box only covers the detected pixels and does not guarantee a complete face or body. No box is imputed when detection fails.

## Supplying Android observations

Generate the two tables on the same labeled input rows. Use one-based data row numbers, excluding the header. Both TSVs have the following header.

```text
row	scene_id	scene	left	top	right	bottom
```

`scene_id` must match the original input. `scene` is one of the release's four detected subject labels, `Portrait`, `Cars`, `Food`, or `Animals`. Coordinates are normalized to the upright neutral crop after undoing any detector padding. Omit a row where the detector or tracker provided no usable box. The reader checks scene ID, row uniqueness and box bounds. It passes each observation to the unmodified Coach so the release decides whether a subject qualifies. A missing observation never implicitly inherits the previous box. The result columns `first_subject` and `second_subject` report independently which class was available. Both flags are required together. The evaluation can use the exact released model and tracker outputs or synthetic boxes for a controlled test. Record the origin of the boxes when reporting results.

## Output

All delivered positions, motion, areas and distances are measured in normalized viewport coordinates, except the explicitly pixel-valued crop origins/sizes and resolution fields. Blank numeric fields mean the selector could not provide that measurement. Raw costs for an unsafe candidate are diagnostic only.

- `eligible`, `reason`, `prediction` and `credit` record the pair outcome. Ties within an absolute cost tolerance of `1e-6` and abstentions receive half credit in the all-pairs mean. The eligible-only mean is reported separately. Neutral midpoints make A/B movements equal in magnitude, so movement magnitude alone cannot distinguish paired labels here.
- `feature`, `scene`, `has_target`, `neutral_anchor_x/y` and the four `neutral_*` box edges identify the release's measured anchor. `natural_x/y` are the released third-or-center placement after its headroom check.
- `mean_luma` is average 8-bit luma. `clipped_fraction`, `symmetry`, `side_contrast` and `vertical_contrast` come from the neutral image. `roll_deg` is the measured line angle in screen coordinates. These can support slice analysis.
- Each `a_` or `b_` candidate has its eligibility guard, reason, raw cost, signed translation, visible-overlap fraction, projected anchor, four signed border clearances, lesser clearance on each axis, estimated clipped subject fraction, per-axis absolute distances from the center and nearest third, absolute per-axis movement, and three scene-dependent features (`symmetry_center`, `side_contrast_dx`, `vertical_contrast_dy`). The latter multiply neutral symmetry by horizontal center distance and the respective signed image contrast by signed motion. The result table carries human labels and the baseline outputs; exclude labels, credit, predictions and costs from the inputs of an independent learner.
- The summary counts each row once. During real evaluation, split by source and photographer, report coverage and scene-level uncertainty as well as the overall mean; many pairs from one photo are not independent evidence.

The synthetic controls exercise row order, preference independence, pixel mapping, conservative abstention, clip guards and the native goal/cost correspondence. They do not measure photographic taste or substitute for held-out human preference labels.
