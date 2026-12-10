# Android detector-assisted release replay

This experiment invokes the released Stillpoint 1.1.0 SubjectDetector and SubjectTrack on a local Android API 35 ARM64 emulator. Model weights, score threshold, COCO categories, letterboxing, runner-up suppression, template contrast and revalidation, and interpreter options are the production implementation. The application and the signed release have byte-identical ARM64 LiteRT JNI and model assets. The private fixture runner has no Internet permission. Airplane mode, disabled Wi-Fi and disabled cellular were verified before frames reached the device. No source photos or sampled frames are included here.

| Verified component | SHA-256 |
| --- | --- |
| Bundled EfficientDet-Lite0 | 2e04c53bfeac0ac2a30c057c7e2a777594ce39baaac35a92f74fb1e8c4fc4e0b |
| ARM64 libtensorflowlite_jni.so | e2328caf39606382a13dc08f06ed03eb0119a490208d375e3f42b80e4dabc465 |
| v1.1.0 SubjectDetector.java | d1d00dd4e2bccd8f598c04924177cfb51b2613c233fb88e6600926558b0af9ea |
| v1.1.0 SubjectTrack.java | 58bd9a861b910fa3261d7c329d4059aeeaf6ec84ecca749bdcde3d5ee72c45a5 |

## Input and scope

PackFrames reads the reviewed nine-field human/editorial pair TSV used by the baseline replay. It center-samples each fixed-size, midpoint viewport at a maximum 320 pixels on its long side, with a second independent 96-pixel sample of the same viewport. It uses Java ImageIO and the release replay's displayed-image convention. Only these samples, sequential pair numbers and source IDs enter the application. Each frame bundle's SHA-256 is matched on the host and emulator before use. The real model accepts the first sample and the production tracker receives the second. Both get a fresh tracking state per pair. The device test emits separate first/second-box TSVs, leaving rejected observations absent. After both host tables are recovered it removes the device fixture.

The JVM replay feeds 320-to-96 downsampled pixels and the detection to the pinned Coach for its first update. It feeds the directly sampled 96-pixel frame and real tracked box, if any, on the second. Its two timestamps are 220 ms apart. Android's actual tracker was called immediately on the two samples, well within its 2,100 ms validity window. A pair is scored only when both translated alternatives meet the fixed overlap and clearance guards and the active release path uses a stable subject or region. Line, tap, missing-anchor and unsafe paths retain release handling. All-pair accuracy gives half credit to comparator abstentions. The replay sees decoded RGB still photographs and a static scene. CameraX YUV conversion, thermal/cadence transitions, temporal motion, physical repositioning and S26 Ultra behavior require separate validation. A detector category indicates its model output and does not supply a human-verified object class in these images.

## Results

| Dataset | Photos | Pairs | Accepted detector / tracker | Scorable pairs | Release scorable accuracy | Release all-pair credit |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| FCDB direct human votes, verified image subset | 34 | 82 | 27 / 22 | 8 | 6/8 | 52.44% |
| CC0 editorial frame versus a generated translation | 28 | 118 | 17 / 17 | 2 | 1/2 | 50.00% |

The FCDB signal generated 13 portrait, ten animal and four car detections. Eleven portrait, ten animal and one car box survived revalidation. The scorer retained 40 non-translation paths, declined 24 unsafe comparisons and abstained on ten missing anchors. The CC0 input produced 17 animal detections across three scenes. It retained 65 non-translation paths, declined 22 unsafe comparisons and abstained on 29 missing anchors. Editorial labels encode a chosen crop and an unreviewed alternate translation.

The neutral-view comparison uses the [fixed feature and fallback protocol](../training/protocol.md). In 34 leave-one-photographer-out folds, a gated learned model changed one released decision and turned a correct call into an error. Its all-pair credit was 51.22% against 52.44% for the release. Its scene-macro paired bootstrap interval for the difference was −2.21 to 0.00 percentage points. A frozen fit using the human training split, which contained just three eligible pairs from two scenes, changed one of the external 118 editorial decisions for the worse. The result was 49.15% against the 50.00% release score. The editorial paired scene-macro interval was −2.17 to 0.00 points. Limited coverage leaves these intervals highly sensitive to a single source.

The [separate model using both observed crops](../observed/cross_validate.py) achieved 51.22% raw credit on the same 82 comparisons. Its released-eligibility and 0.35 margin gate changed zero release decisions. All these results leave the shipped release as the supported choice.

## Reproduction

From the experiment checkout, set PRIVATE to an empty private output directory and SERIAL to the identifier of a dedicated local API 35 ARM64 AVD. Ensure it is in airplane mode with Wi-Fi and cellular disabled. This research-only build variant has a separate application ID and uses only previously verified Gradle dependencies. Record the input manifests and their SHA-256 before sampling. Repeat the host packaging and device commands for the separate human and editorial manifests.

    mkdir -p "$PRIVATE/host"
    javac -d "$PRIVATE/host" experiments/detector/PackFrames.java
    java -Djava.awt.headless=true -cp "$PRIVATE/host" PackFrames "$PAIRS" "$PRIVATE/samples.bin.gz"
    ./gradlew --offline --project-cache-dir "$PRIVATE/project-cache" -Ddetector.output="$PRIVATE/gradle-build" -I experiments/detector/detector.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s "$SERIAL" install -r -t "$PRIVATE/gradle-build/outputs/apk/debug/app-debug.apk"
    adb -s "$SERIAL" install -r -t "$PRIVATE/gradle-build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    sh experiments/detector/replay-device.sh "$SERIAL" "$PRIVATE/samples.bin.gz" "$PRIVATE" "$NAME"
    sh experiments/baseline/run.sh "$PAIRS" "$PRIVATE/$NAME.native.tsv" --subjects "$PRIVATE/$NAME.detections.tsv" --tracks "$PRIVATE/$NAME.tracks.tsv"
    python experiments/detector/compare.py "$PRIVATE/human.native.tsv" "$HUMAN_GROUPS" "$PRIVATE/editorial.native.tsv" "$EDITORIAL_GROUPS" "$PRIVATE/comparison.json"

The input manifests for the recorded run have SHA-256 0cfb9aa88d98cc3e46888014e55afa07f70ea3de917523bc909da4c338ddea00 (human) and 9803bed6341b15d44e73c0a933b9938162a5ac517a115df2c64e650054c4d9a0 (editorial). They include private filesystem paths, so independently reproduced checkout paths may have a different manifest digest.
