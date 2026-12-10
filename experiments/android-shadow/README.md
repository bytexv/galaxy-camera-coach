# Scoring two observed crops on a live CameraX preview

This instrumentation experiment runs the research scorer on frames delivered by the v1.1.0 Launcher camera. It opens the camera's usual entry point, wraps the existing CameraX analyzer on its own worker, and delegates each original image to that analyzer. It reports aggregate measurements from the wrapper. The scores have no connection to the viewfinder, camera controls, recording, or photo writer. The Gradle init script adds the extra sources to the test APK and gives the debug app a separate package ID, `dev.stillpoint.camera.experiment`.

## Run on a disposable emulator

Use a JDK and Android SDK suitable for this checkout. Make the project's pinned Gradle dependencies available locally before running with `--offline`. Add the SDK platform tools to PATH and set `ANDROID_HOME`. Use an Android 13/API 33 AVD named `Stillpoint_API33`, with port 5558 available. An emulator distribution containing the SDK-supplied `Reset_position` and `Track_horizontal_plane` macros is required.

```sh
"$ANDROID_HOME/emulator/emulator" @Stillpoint_API33 -port 5558 -no-window -no-audio \
    -no-snapshot -no-boot-anim -gpu swiftshader_indirect -camera-back virtualscene -camera-front emulated
```

After Android finishes booting, run the following from a separate shell at the project root. The input is a text file containing 20 finite linear weights in the order of `ObservedFeatures.NAMES`, one number per line, with training-time scaling baked in. Use a separate writable output directory. The script installs the debug and instrumentation APKs beside the released app, grants the research app camera access, and takes two photos of the synthetic virtual scene on the test AVD. It verifies the serial, emulator flag, API level and AVD name before installation. At exit it restores the prior rotation settings and resets the virtual scene position.

```sh
sh experiments/android-shadow/run.sh /path/to/observed.weights /path/to/private/run-output
```

## What is sampled

Each comparison uses two 80%-width by 80%-height crops entirely inside the current visible view. Their left edges sit at 2% and 18% and both top edges sit at 10%. For each of the 48 × 36 cells in each crop, the observer takes four Y-plane samples at the centers of the quarter cells. It maps display coordinates through CameraX's sensor and image-buffer transforms, respects row and pixel stride, and rejects out-of-bounds pairs. It assumes limited-range luma (16–235) and maps to 0–255. The host extractor starts from decoded RGB, so absolute sensor and host image values can differ. An identical synthetic luma matrix checks host/Android extractor and score parity to `1e-12`.

The observer attempts a comparison at most once per 220 ms and skips the attempt if the app reports thermal level 2 or higher. It records 40 pairs after 10 warmups at the initial pose and 50 pairs after 3 warmups while an SDK macro moves the virtual camera. Between those phases it actuates the same enabled shutter control again with the observer active. Both finalized MediaStore JPEGs must have positive file size and matching dimensions. The log reports the original coach cue before and during observation, and counts analyzer proxies received and delegated. It contains no frame bytes.

## Reading the outputs

- `metrics.log` records aggregate frame timing, rejected mappings, model score-order changes, mean absolute frame luma change, highlight/shadow clipping fraction, the static coach cue and finalized photo dimensions. The timing starts just before coordinate mapping and ends after the two feature extractions and scores. Per-metric bookkeeping, full app frame time and storage latency are outside this interval. The separate shutter measurement includes callback polling.
- `instrumentation.log` records the Android test outcome. `motion.log` records SDK macro acknowledgement. The macro is scripted physical camera motion in a synthetic scene. The test has no labels for preferred composition, safe movement or correct suggested direction, so score-order flips measure temporal variability only.
- `inputs.sha256` pins the actual model input and feature implementation. It contains local paths. The output directory also contains host and test build inputs. Keep it private when local paths, learned coefficients or filesystem details are sensitive.

The runner reads the research log tag for the unique current run ID. It leaves other log buffers intact. Timings depend on the host, emulator load and Android runtime. Samsung hardware, real-world tracking, recording effects, sustained thermals and battery impact require separate measurements.
