# Observed-crop ranker

The input is a rectangle whose pixels have already been observed. Two views are scored by a dot product over 20 measurements of luminance, clipping, gradients and the distribution of visual detail. The weight file is learned from the fraction of human votes for each crop. The sign changes when the order of the two candidates is reversed. No camera movement, title, photographer, vote slot, target identity or crop coordinates appear in the predictor. A score difference is uncalibrated.

The serialized scoring model consists of twenty coefficients with scaling folded in. Its feature order is declared in [ObservedFeatures.java](ObservedFeatures.java). An Android-only test exercises the same class on sampled camera luminance. This research package is outside the production source sets.

## Reproduce

Use JDK 17, Python with the pinned NumPy dependency and the [image reconstruction instructions](../openimages/README.md). Choose a private working directory outside the checkout for source images. In the example, set DATA_DIR to that directory and RUN_DIR to a separate local results directory.

```sh
mkdir -p "$RUN_DIR"
sh experiments/observed/run.sh "$DATA_DIR/observed.tsv" "$RUN_DIR/features.tsv"
python experiments/observed/fit.py "$RUN_DIR/features.tsv" "$RUN_DIR"
sh experiments/baseline/run.sh "$DATA_DIR/image-pairs.tsv" "$RUN_DIR/released.tsv"
python experiments/observed/cross_validate.py "$RUN_DIR/features.tsv" "$RUN_DIR/observed-loo.json" \
    --observed "$DATA_DIR/observed.tsv" --native "$DATA_DIR/image-pairs.tsv" --replay "$RUN_DIR/released.tsv"
python experiments/observed/test_fit.py
```

The first fit is the untouched hash-split model tested on Android. Each leave-one-photographer-out prediction comes from a separate fit that excludes that photographer. Floating-point rounding can vary between BLAS implementations. The native comparison gives a tie half credit against a decisive human label. The external observed model has both candidate crops, whereas the released coach can see only the common midpoint view. It has no direct measurement of newly revealed content.

The four archival comparisons in the [evaluation report](../REPORT.md) are a small independent check. [Rebuild their input TSV](../archival/README.md), extract features with this directory's run script, and pass the features to fit.py with its --external option. Their provenance and permissions appear with the linked nominations. We generated each compared crop from its wider source JPEG to keep exposure and retouching the same between candidates.
