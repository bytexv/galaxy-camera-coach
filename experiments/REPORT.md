# Stillpoint framing ranker experiment

**Stillpoint 1.1.0 remains the recommended build.** We trained a compact visual ranker on actual human votes and ran its learned coefficients on CameraX frames. The available evidence does not establish an improvement in live framing. This research branch contains the training code, coefficients, aggregate results and instructions. The public Android release and its signing identity stay at [1.1.0](https://github.com/bytexv/galaxy-camera-coach/releases/tag/v1.1.0).

## Training and provenance

FCDB annotators compared crops of the same photo. We used the MIT-licensed numeric annotations at a pinned revision. To obtain pixels, we matched photo IDs and asset identities against the separately distributed Open Images corpus. Its records name each creator and give a CC BY 2.0 grant permitting commercial adaptation with attribution. We used only publicly documented archive downloads. Google disclaims a warranty about individual rights. The supplied ledger preserves the publisher's item-level license, title, credit, source and transformation. We did not recheck each original Flickr page. No source photos, raw user footage, or Stillpoint captures are distributed. The authors' research-only photo archive was excluded. [FCDB annotations and MIT license](https://github.com/yiling-chen/flickr-cropping-dataset/tree/546a02124e137be508d52104c667cab05e3aae48) · [Open Images licensing](https://storage.googleapis.com/openimages/web/factsfigures_v7.html#licenses) · [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/) · [Item credits](openimages/credits.tsv)

Of 53 matched photo IDs, four lacked confirmed rotation and 15 had ambiguous reference dimensions. The final set contained 34 photos, each from a different uploader group, with ten comparisons and 50 votes per photo. Crop coordinates were checked against the original reference dimensions. The reproduction script verifies the input and aligned-pixel digests. [Reconstruction](openimages/README.md)

The observed-frame model uses 20 coefficients fitted to the A/B vote fractions. Each training scene has equal weight. Its inputs describe luminance and spatial detail in the actual pixels, including the distribution of edges across the border, center and thirds. The model cannot inspect content outside the current view. The released object detector received no training updates. Candidate ordering, filenames and creator IDs are excluded from the predictor. [Coefficients](results/observed.weights) · [Model and reproduction instructions](observed/README.md) · [Evaluation protocol](training/protocol.md)

## Human preference results

| Evaluation | Result |
| --- | --- |
| Fixed test, disjoint photographer groups | 11/20 majority choices (55.0%) across two photos. Fixed allocation was 28 training, four validation and two test scenes. The corresponding validation score was 27/40. |
| Leave one photographer out, fixed features and regularization | 189/340 (55.6%), 34 scenes. The 95% interval from resampling photographer groups was 49.1–62.1%. Agreement with individual votes was 54.5%. |
| Equal-size translations | 42/82 (51.2%). This is the closest offline proxy for panning at a fixed zoom. |
| Pairs that change crop size | 147/258 (57.0%). |
| Vote-strength slices | 42/56 (75.0%) on unanimous decisions, 62/122 (50.8%) on 4–1 decisions and 85/162 (52.5%) on 3–2 decisions. |
| Lighting slices using crop luminance | 14/28 (50.0%) in the dark slice, drawn from three scenes. The mid-luminance slice was 175/312 (56.1%). The bright slice was empty. These data cannot establish performance for nightlife, portraits or every Galaxy scene preset. |

The originally specified hash split happened to leave only two photographers in test. We added the leave-one-group-out analysis to show uncertainty across all 34 sources. Its hyperparameters were unchanged and the Android test used the original fixed training weights. A diagnostic that always chose the training-majority **array slot** scored 70.6% on the leave-one-group-out task. This is a property of candidate ordering in the dataset. A camera has no corresponding photographic signal. [Fixed model results](results/observed.json) · [Cross-validation results](results/observed-loo.json)

## Comparison to 1.1.0

The released coach sees one neutral viewport and chooses among its current placement, a thirds placement and a centered placement. It has separate logic for lines. We replayed the exact tagged cost on equal-size translations, separately recording the release's native goal. The replay feeds the measured anchor into the cost before the app smooths the displayed reticle. Replaying the released goal selection reproduced the displayed target on every confirmed region/subject row. Applying that cost to an external pair is an offline probe. The observed-pixel model has the informational advantage of seeing both completed crops. A predicted tie earns half credit against a decisive human label. [Pinned baseline and guard definitions](baseline/README.md)

In the replay with visual saliency only, 59 of 82 pairs took a line path, three had no stable anchor and 17 failed the geometric safety gate. Fifteen of those 17 would clip the detected region in at least one candidate, and two would worsen tight clearance. The release cost agreed with all three eligible labels. With half credit on abstentions this is 42.5/82 (51.8%). The observed model scored 42/82 across the same pairs and agreed on only one of the three eligible cases. Restricting overrides to eligible candidates with the prespecified score margin changed zero outcomes. No trainable placement coefficients could be fitted on the fixed training partition of this saliency-only probe. These data do not justify removing its abstentions.

**Detector-assisted replay.** We repeated this comparison with the bundled EfficientDet model and native inference library on an offline Android 15 ARM64 emulator. Both binaries matched the signed release. The actual detector and tracker supplied the subject geometry. Of 82 neutral views, the detector accepted 27 first-frame detections, and the tracker retained 22 tracks in 12 photos. Only eight candidate pairs from six photos were eligible. Forty followed a line path, 10 had no stable anchor and 24 failed a geometric guard. Nineteen of those 24 would clip a detected region, four would worsen clearance without clipping, and one required too much unseen content.

| Decision on the 82 human-rated equal-size pairs | All pairs, half credit for abstaining | Eight eligible decisions |
| --- | ---: | ---: |
| 1.1.0 released cost | 52.44% | 6/8 |
| Learned placement using only neutral-view geometry, gated by safety and margin | 51.22% | 5/8 |
| Observed-pixel rule with out-of-group scores for both crops, gated by the same safety and margin | 52.44% | 6/8 (zero overrides) |

Each learned placement prediction in the human comparison excluded its photographer from model fitting. The single placement override regressed. The paired scene-macro difference was −0.74 percentage points (95% clustered interval −2.21 to 0.00). Applying the fixed human-training placement weights to the 118 independent editorial comparisons also triggered just one override, another regression. Only two of those proxy pairs passed the guard. Perfecting static crop scores alone would leave the evidence for making physical move suggestions unresolved. [Detector-assisted results and weights](results/detector-assisted.json) · [Android detector replay](detector/)

A separate pixel-free diagnostic used 8,504 FCDB equal-size comparisons. On its held-out 684 source photos and 1,635 pairs, a geometry-only logistic model scored 51.46% scene-macro versus 54.20% for a fixed source-center rule. Its paired difference was −2.74 percentage points (95% grouped interval −5.77 to +0.26). The source-center comparator is independent of the shipping camera coach. [Geometry diagnostic](geometry/README.md)

## Independent editorial checks

A Commons editor selected one crop from each of 28 source photographs. We verified CC0 for the source and derivative, registered the crop, then generated 118 feasible translations of the same size. The frozen observed model selected the published crop 74/118 times (62.7%). Those alternatives were never voted on. The photographs formed 17 connected groups after accounting for creator, cropper and series. Thresholded duplicate screening found no match to the primary cohort. This measures agreement with recorded editorial choices. [Editorial reproduction](editorial/) · [Aggregate result](results/editorial-translations.json)

We also identified four archival discussions in which reviewers explicitly compared two framings. The frozen scorer agreed on all three with a decisive preference. It chose the wider frame in the fourth, where reviewers split 1–1. The set was selected for clear rights, geometry and explicit published comparisons. Reviewers were not blinded. All four changed crop size. The evaluation generated the cropped view from the wider source so that restoration and re-encoding could not decide a pair. [Archival verification and tie handling](archival/README.md) The tallies below count only direct preferences, one per reviewer.

| Comparison | Wider / crop / either | Scorer |
| --- | ---: | --- |
| [Eero Saarinen portrait](https://en.wikipedia.org/wiki/Special:PermanentLink/1136150250) | 0 / 2 / 1 | Crop |
| [Falcon 9 landing site](https://commons.wikimedia.org/wiki/Special:PermanentLink/1199410216) | 2 / 0 / 1 | Wider |
| [Ronet railway building](https://commons.wikimedia.org/wiki/Special:PermanentLink/1259658804) | 1 / 1 / 0 | Wider |
| [NOAA aerial photograph](https://commons.wikimedia.org/wiki/Special:PermanentLink/1199500629) | 2 / 1 / 0 | Wider |

A search for a further independently hosted replication cohort found zero FCDB IDs among 118,287 COCO train and 5,000 validation records. The 40,670 COCO test records lacked Flickr URLs. No additional source photos or results were obtained from COCO. [Official COCO distribution](https://github.com/cocodataset/cocodataset.github.io/blob/master/dataset/download.htm)

## Android camera and capture checks

The separate research test launched the real finder on an Android 13 ARM64 emulator and observed its CameraX analysis stream. It evaluated two already-visible, overlapping rectangles and forwarded each camera proxy exactly once to the release analyzer. The observer had no control over guidance, the shutter, capture resolution, filters or the optional updater. It operated locally. Desktop and Android agreed on the same luma fixture's features and trained score within 1e−12.

| Test | Measured result |
| --- | --- |
| Static synthetic room, 40 pairs after 10 warmups | Sampling both views, extracting their features and scoring took 0.197 ms median, 0.625 ms p95 and 2.177 ms maximum. The raw preference sign changed 0 times across 39 transitions. Mean normalized frame-luma change was 0.00703. |
| Moving synthetic room, 50 pairs after 3 warmups | Median 0.208 ms, p95 0.614 ms and maximum 0.869 ms. Preference changed 6 times in 49 transitions. Mean normalized frame-luma change was 0.07634. The emulator motion has no human-rated optimum. |
| Handoff and frame integrity | No invalid view projections in the measured samples. All 600 analysis frames received by the observer were forwarded. Both the baseline and instrumented shutter saved separate, finalized 1280 × 960 JPEGs. The cue for the settled comparison stayed “Aim left.” |
| Shipping regressions | All 49 release JVM tests passed, including the existing tap override, no-subject, near-edge, orientation, dwell, target motion, cadence, thermal and receipt tests. The original signed 1.1.0 APK also passed all 28 Android 13 instrumentation tests, including Studio, receipts, the detector and optional updater. The experimental weights are outside the production build. |

These are emulator timings for a sampled pair. They exclude full sensor-to-display latency, camera startup and the bundled detector's inference cost. Static sign changes and synthetic movement sign changes measure ordering stability. Neither count is a physical false-movement rate. [Android shadow harness](android-shadow/)

## Research context

Same-scene comparisons follow the problem formulation in *Good View Hunting*. The small set of interpretable spatial measurements draws on the compositional goals discussed in *Composing Photos Like a Photographer*. We did not copy either paper's checkpoint or use its data without a verified grant. A fixed-image comparison cannot validate side-stepping, depth, changing occlusion or a safe physical position. We had no authorized real-phone footage with matched stationary, pan and side-step examples or blinded movement ratings. The physical false-movement rate and Galaxy S26 Ultra performance remain unmeasured. [Good View Hunting](https://openaccess.thecvf.com/content_cvpr_2018/html/Wei_Good_View_Hunting_CVPR_2018_paper.html) · [Composing Photos Like a Photographer](https://openaccess.thecvf.com/content/CVPR2021/html/Hong_Composing_Photos_Like_a_Photographer_CVPR_2021_paper.html) · [Photography Perspective Composition](https://vivocameraresearch.github.io/ppc/)
