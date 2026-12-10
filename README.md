# Stillpoint

Stillpoint is an offline camera and composition coach for Android 10 and later. Point it at a scene. A small dot marks the feature it is following and etched corners mark a suggested placement. Follow the short cue, or tap a different subject. When the composition settles, the finder confirms alignment. Press the shutter when you want the shot.

[Download the signed test APK and SHA-256](https://github.com/bytexv/galaxy-camera-coach/releases/tag/v1.1.0) · [Test matrix and release checklist](TESTING.md)

## Install

1. Download `Stillpoint-1.1.0.apk` from the release. The source ZIP is for building the project.
2. To check the download on a computer, place the APK beside `SHA256SUMS.txt` and run `shasum -a 256 -c SHA256SUMS.txt`, or compare the output of `Get-FileHash Stillpoint-1.1.0.apk -Algorithm SHA256` on Windows.
3. Open the APK on the phone. If prompted, allow installation for the app opening the file. You can turn that permission off afterward. An alternative with an authorized Android development device is `adb install -r Stillpoint-1.1.0.apk`.
4. Open **Stillpoint** and allow camera access. Microphone permission is requested when you turn on sound for video. Studio can open a photo through the system picker even when camera access is denied.

## Update an existing installation

If you already have the signed 1.0.0 GitHub build, open the 1.1.0 APK on the same phone and choose **Update** in Android. This keeps the app data and its local receipt key. The first upgrade starts from the GitHub release because 1.0.0 predates the checker. If Android reports a conflicting signature, keep your existing installation and check the APK source. Uninstalling removes the local receipt index and signing key. [How Android app updates work](https://developer.android.com/google/play/app-updates)

From 1.1.0 onward, camera settings include **Check for updates**. It checks once when tapped. You can also opt in to a daily check when you open or return to Stillpoint. When a newer stable APK is available, open its official release page, select the APK and let Android ask you to approve the update.

## In the finder

- **Compose.** The coach compares the current shot with alternative placements. Tap the cue for a short reason that identifies the measured feature, such as a cut-off edge, open space or a strong line. Expand the cue to inspect other suggestions when available. Ambiguous scenes can yield a single fallback. Tap your intended subject to give it priority.
- **Capture.** Choose Photo or Video. Hold the phone upright for vertical video. Tap the shutter to start and stop recording. Zoom chips follow the active camera's reported range. Flip is available on phones that expose both lenses.
- **Control.** Auto uses the camera's normal focus and exposure. Pro offers only supported manual exposure and focus controls. ISO and shutter work as a pair. A fixed-focus camera can still shoot in Auto. The settings drawer contains coaching, grid, video quality, sound and verification controls. Reduce motion and High contrast follow Android by default and can be overridden. The reticle settles on the current target without animation when motion is reduced.
- **Save.** Photos go to `Pictures/Stillpoint` and clips to `Movies/Stillpoint`. A camera look previews a possible grade for the photo. The capture path keeps the camera-produced original. Saving a photo leaves you in the finder.
- **Edit.** Open Studio from the camera, or choose a photo with the system picker. Try Looks, Adjust, Effects and Frames, compare with the original, then save a separate JPEG to `Pictures/Stillpoint/Edits`. Edited output is upright, SDR sRGB, and omits source metadata. Studio shows the intended output dimensions. It caps exports at 16 megapixels or 6400 pixels along the long edge, with a lower limit on small heaps. Video captures keep the encoder's original output. Studio edits still photos.

## How the coach works

On a background executor, CameraX drops older analysis frames and samples a small YUV view. A bundled quantized EfficientDet-Lite0 detector runs occasionally in Photo and recognizes a subset of COCO subjects including people, vehicles, food and animals. A short-lived patch match rechecks the subject between detector calls. The geometry pass also works without a model result. It measures dominant regions, clipping, strong horizontal/vertical edges and image structure. Night and architectural suggestions describe visible lighting or lines.

The engine scores possible placements against the current frame, including retention, edge clearance, room around the subject and the cost of moving. It uses center or thirds targets, directional deadbands, hysteresis and a brief dwell. It can favor the existing shot. It has no depth estimate, physical position sensor or knowledge of safe places to stand. It does not rank people or predict artistic merit.

The camera capture and preview-analysis buffers are separate. Model work is disabled during video and curtailed under thermal load. Video and Photo use different negotiated streams. Older hardware may have to pause coaching to keep capture available. OEM processing, lenses and sensor resolutions exposed to third-party apps vary. Stillpoint offers SDR CameraX capture. Samsung Camera's proprietary modes, 200 MP, RAW, HDR, branded Night modes and lens parity are outside the tested feature set.

The candidate-comparison design draws on [Good View Hunting](https://openaccess.thecvf.com/content_cvpr_2018/papers/Wei_Good_View_Hunting_CVPR_2018_paper.pdf) and [Composing Photos Like a Photographer](https://openaccess.thecvf.com/content/CVPR2021/papers/Hong_Composing_Photos_Like_a_Photographer_CVPR_2021_paper.pdf). Stillpoint uses its own scoring and interaction. For the Android plumbing, see [CameraX transforms](https://developer.android.com/media/camera/camerax/transform-output), [analysis](https://developer.android.com/media/camera/camerax/analyze) and [video capture](https://developer.android.com/media/camera/camerax/video-capture).

## Control appearance

The finder, zoom controls, quick settings and Studio use dark translucent surfaces with thin rims and warm amber indicators. The effect belongs to the controls. Captured media and Studio's image rendering use their own paths. Choose **Reduce transparency** in settings for solid controls. High contrast and device capability fallbacks also use opaque surfaces. See [Apple’s material design guidance](https://developer.apple.com/design/human-interface-guidelines/materials).

## Offline use and capture receipts

Camera capture, analysis, Studio and receipts work offline. Camera and optional microphone permissions are used for capture. The app includes the model, requests no location permission, and has no account or analytics. [Bundled model and license](app/src/main/assets/notices/MODEL.txt)

Version 1.1.0 adds Internet permission for the optional checker. Automatic checking starts off. A check makes an anonymous HTTPS GET to `https://api.github.com/repos/bytexv/galaxy-camera-coach/releases/latest`. The request has no body, credentials, photo, scene information, receipt or installation identifier. GitHub can see the connection IP and standard connection information. Opening a release page is a separate action in your browser. Stillpoint itself downloads release metadata only, and Android handles installation.

**Dev Mode** can record a signed receipt for new originals and Studio exports. Capture first, then open the verification screen to inspect actual encoded dimensions, mode, byte count, SHA-256 and signer. You can export the receipt, verify it against a selected file in the app, or use Python 3 and OpenSSL on a computer.

```sh
python3 tools/verify_receipt.py photo.jpg stillpoint-receipt.txt --trusted-key-sha256 FINGERPRINT
```

A receipt binds a digest to a record signed by a key from that app installation. For camera originals, the digest reflects the app's read of the file after the camera saved it. Anyone assessing the origin should check the signing-key fingerprint against one obtained independently from the capturing installation. Hash and signature checks can detect changed bytes. A photo of a display can pass them, and a self-contained receipt alone cannot establish that a physical scene was authentic or rule out generated content. Imported files do not receive a camera-original receipt. Private keys stay in Android Keystore. Removing app data loses access to that installation's key and local index. Export any receipts you need to keep.

## Build and test

Use JDK 17, Android SDK platform 35 and build-tools 35.0.0. The Gradle wrapper pins the distribution and its hash. An initial build needs dependency downloads. The installed application works offline.

```sh
./gradlew testDebugUnitTest lintRelease assembleDebug
./gradlew connectedDebugAndroidTest
./gradlew assembleRelease
```

The release build produces an unsigned APK for signing with your own key. The project's test release uses a signing key held outside Git. The optional detector positive-control test can load a local photograph as described in [the test notes](TESTING.md).
