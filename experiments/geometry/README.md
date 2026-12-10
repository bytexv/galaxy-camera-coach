# Geometry-only FCDB pilot

This diagnostic asks whether crop coordinates alone predict the majority of five human votes between equal-size translated windows of the same FCDB source. It reads no photo bytes. It uses only the MIT ranking annotations from [Yi-Ling Chen and colleagues](https://github.com/yiling-chen/flickr-cropping-dataset/tree/546a02124e137be508d52104c667cab05e3aae48). The released Stillpoint 1.1.0 visual scorer needs image evidence and is evaluated separately.

## Protocol specified before fitting

Use the SHA-256-pinned ranking JSON. Exclude invalid dimensions, coincident or unequal-size rectangles, tied votes, and repeated pairs within a source. Deduplicate by Flickr source ID and normalized source URL. A repeated exact coordinate sequence, known original-image MD5, or known shared creator profile groups scenes into a single partition. The optional independently referenced [Open Images metadata](https://storage.googleapis.com/openimages/web/download_v7.html#image_info) provides source IDs, original digests and creator URLs for its matched FCDB subset. Use a hash of the sorted member scene IDs of each connected group, with the common stillpoint-pair-v1/ split salt and a 70/10/20 train/validation/test allocation. Freeze dataset and metadata digests and write the exact split manifest. Unmatched photographers, similar scenes, and re-encoded duplicates cannot be checked from the crop annotations.

Each crop has normalized distances from the source's left and top boundaries, u=x/w and v=y/h. Its fixed feature vector is (u, v, u², v², uv). Fit one scalar utility with no intercept such that its difference between two candidates predicts the majority. Regularize the five coefficients with ridge 0.15 after scaling feature differences on training scenes. Each scene has equal total training weight. No source extents, crop index, alternative candidate windows, vote counts, or labels from the other splits enter features or fitting. There is no hyperparameter selection.

The fixed geometry comparator prefers the top-left offset closest to (0.25,0.25) in crop units. This equals centering a crop that spans two-thirds of the hypothetical parent width and height. It does not estimate the actual source frame dimensions. Also report a neutral 50% tie comparator, and the frequency of the training-majority proposal slot as a dataset-order diagnostic only. A tie prediction receives half credit. Report scene macro and pair micro accuracy. Estimate a 95% percentile interval for scene-macro accuracy and its paired difference against the fixed comparator with 5,000 group bootstrap samples and a fixed seed. Report descriptive test slices for majority strength, crop orientation, and translation magnitude measured as hypot(dx/w,dy/h), with fixed cutoffs of 0.10 and 0.25. One photographer may be overrepresented among the scenes lacking metadata.

These coordinates are available when editing a known larger photo or translating a crop within an already measured frame. A live finder also sees real pixels, and cannot infer unseen areas or their absolute offsets from these labels. FCDB used saliency-guided proposals, and an individual vote records a preference between two such proposals. Source position biases and crop generation can produce apparent signal without a model recognizing any subject. This diagnostic measures no horizon, edge, lighting, motion, device performance, or live composition improvement.

## Reproduce

Use a Python environment with NumPy installed. Place the pinned ranking JSON and optional Open Images match metadata in a private input directory and write results outside the checkout.

    python experiments/geometry/pilot.py --ranking /path/to/ranking_annotation.json --oi-metadata /path/to/oi-candidates.json --output /path/to/private-results

The optional metadata is a JSON array with fcdb_photo_id, AuthorProfileURL and OriginalMD5 columns. Use the identical metadata digest to reproduce the recorded split and results. The script writes only opaque group IDs, coordinates, votes, split labels and numeric results. Input image URLs and photographer profiles stay in the source metadata.

## Recorded result

The pinned ranking JSON contains 3,362 distinct sources and 33,620 voted pairs. Excluding the 25,116 unequal-size comparisons leaves 8,504 majority decisions across all 3,362 scenes. The retained labels consist of 4,147 three-to-two votes, 3,191 four-to-one votes and 1,166 unanimous decisions. Open Images supplies creator and original-digest metadata for 53 sources. No two of those 53 share a known creator or original digest. No two FCDB entries have the same source filename or complete crop-coordinate pattern.

| Partition | Scenes | Pairs | Learned scene accuracy | Fixed scene accuracy | Learned pair accuracy | Fixed pair accuracy |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Train | 2,368 | 6,097 | 52.74% | 54.00% | 52.57% | 53.63% |
| Validation | 310 | 772 | 53.95% | 54.84% | 55.57% | 54.66% |
| Test | 684 | 1,635 | 51.46% | 54.20% | 50.70% | 53.27% |

On held-out scenes the learned-minus-fixed difference is −2.74 percentage points, with a group-bootstrap 95% interval from −5.77 to +0.26 points. The learned scorer's scene-macro interval is 48.36–54.50%, and the fixed scorer's is 51.13–57.09%. Learning improved 285 test-pair decisions and worsened 327 compared with the fixed geometry rule. Always choosing the more frequent training slot, B, scored 59.98% scene-macro and 56.70% pair-micro on test. This measures proposal ordering and makes slot-based performance unsuitable as evidence for framing advice.

| Test slice | Scenes | Pairs | Learned scene accuracy | Fixed scene accuracy |
| --- | ---: | ---: | ---: | ---: |
| Three-to-two votes | 490 | 820 | 48.35% | 51.90% |
| Four-to-one votes | 396 | 594 | 54.25% | 53.14% |
| Unanimous votes | 179 | 221 | 54.84% | 60.15% |
| Portrait crops | 158 | 359 | 49.37% | 52.85% |
| Landscape crops | 516 | 1,254 | 52.13% | 54.36% |
| Square crops | 10 | 22 | 50.00% | 67.50% |
| Movement under 0.10 | 65 | 70 | 42.31% | 46.15% |
| Movement from 0.10 to under 0.25 | 431 | 1,192 | 50.93% | 54.49% |
| Movement of at least 0.25 | 350 | 373 | 51.57% | 53.86% |

A scene can contribute to more than one vote or movement slice. Small slices have substantial uncertainty. The geometry-only result gives no evidence to replace the fixed comparator or change the camera coach.

The ranking file SHA-256 is `686429927d1e017cd5b135f9fc616b2558b02d4d0602c475e98f45a80d77e743`. The optional matched metadata SHA-256 is `19881f9b36e96dadcfa3ace8c19eb3534dc329a5532cccc3b8434a4de2f84b28`. The generated split manifest SHA-256 is `511d8fc3b01cff656c5e66bacd52d6567ca08e1332ef36ee22b6a116a6900545`. With the pinned ranking set and these 53 distinct creators, omitting optional metadata leaves scene assignments unchanged and changes the manifest's known-creator flags.
