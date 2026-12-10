# Human crop preferences on matched Open Images photographs

This sample pairs existing human crop votes with independently archived photographs. It contains 34 photographs from 34 uploader groups, 340 pairs and 1,700 votes. Of the 340 pairs, 82 compare different positions at equal width and height. The unequal-size pairs also measure preferences involving zoom or field of view. The original Open Images partitions contribute 32 training photos and two test photos. Use the experiment's held-out author groups for model evaluation.

## Source and credit

[credits.tsv](credits.tsv) records each accepted photograph's public title, creator, creator profile, original page, Open Images ID, source partition, photo license, JPEG SHA-256, dimensions and crop-coordinate transform. It also records the aligned file digest and a digest of its decoded RGB24 image. Google LLC licenses Open Images annotations under CC BY 4.0. The Open Images team lists these individual photographs as CC BY 2.0 and explicitly disclaims warranties about their license status. The ledger reflects the publisher's per-photo metadata. The original photographer pages were not independently rechecked. The author's name, title, landing page and license link in each row preserve the published credit. [Open Images licenses](https://storage.googleapis.com/openimages/web/factsfigures_v7.html#licenses) · [Open Images metadata format](https://storage.googleapis.com/openimages/web/download_v7.html#image-ids) · [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)

Yi-Ling Chen and colleagues collected FCDB crop preferences. The [upstream annotation repository](https://github.com/yiling-chen/flickr-cropping-dataset/tree/546a02124e137be508d52104c667cab05e3aae48) identifies its license as MIT. A copy is in [FCDB-LICENSE.txt](FCDB-LICENSE.txt). Their replacement image archive has research-only terms. This reconstruction uses their numeric ranking annotations and the individually identified Open Images photos. It makes no requests to Flickr or the replacement archive. [FCDB publication](https://arxiv.org/abs/1701.01480)

## Selection and alignment

1. Stream the official [train](https://storage.googleapis.com/openimages/2018_04/train/train-images-boxable-with-rotation.csv), [validation](https://storage.googleapis.com/openimages/2018_04/validation/validation-images-with-rotation.csv), and [test](https://storage.googleapis.com/openimages/2018_04/test/test-images-with-rotation.csv) metadata for the CVDF-hosted subset. Match the FCDB photo ID to the Google original URL. Require the exact Flickr asset identifier and secret in the original or Google-listed thumbnail filename, an original landing-page match, attribution fields, and an individual CC BY 2.0 record. This yielded 50 train, zero validation, and three test ID matches. Four records lacked a known rotation and were excluded.
2. Fetch the remaining 49 photos by Open Images ID from the public CVDF S3 collection. CVDF retains the aspect ratio and caps the long side at 1,024 pixels. All 49 had zero declared rotation and upright or absent file orientation. The larger Open Images URL catalog includes images outside this independent pixel archive. [CVDF archive](https://github.com/cvdfoundation/open-images-dataset)
3. Interpret each FCDB rectangle as zero-based upper-left x, y, width, height. For each photo find raster dimensions consistent with all candidate rectangles and the archive aspect ratio. Test fractional window sizes 0.5, 0.6, 0.7, 0.8, 0.9 with integer truncation, check every candidate stays inside the raster, and require a width-to-height ratio within 0.4% of CVDF's. A Flickr medium-c or large-b image supplies the additional 800 or 1,024 long-side constraint, capped by the available archive dimensions. A short original-size photo must match the archive dimensions. Fifteen records admitted multiple dimensions and were excluded. The remaining sizes are a calibration from these checks. The original FCDB JPEGs were not used for pixel comparison. [FCDB crop viewer](https://github.com/yiling-chen/flickr-cropping-dataset/blob/546a02124e137be508d52104c667cab05e3aae48/scripts/cropping_browser.py) · [Flickr size keys](https://www.flickr.com/services/api/misc.urls.html)
4. Match the entire archive raster to the verified label dimensions, maintaining its orientation and with at most the rounding difference in aspect. The row identifies either identity or full-frame resize. Keep FCDB rectangles in those label coordinates. Count original A/B votes, combine duplicate unordered comparisons within the same source, omit identical or unvoted comparisons, and retain both tied and decisive votes in the observed table. The equal-size table retains decisive comparisons only. Author grouping used normalized public profile IDs, checks for matching original MD5 or archived SHA-256, and a small difference-hash screen for near duplicates.

## Reconstruct the tables

The script uses Python 3.8+ and curl. Reproducing scaled reference pixels uses macOS sips (reference version 316) or the exact prebuilt aligned PNGs. FFmpeg (reference version 8.0.1) checks decoded pixels if PNG metadata differs. Data stays under the supplied directory.

```sh
python3 reconstruct.py --data-dir ./private-data --fetch
```

For a fully offline replay, supply the pinned local FCDB JSON and a directory containing the credited archive JPEGs named by numeric Flickr ID.

```sh
python3 reconstruct.py --data-dir ./private-data \
  --annotations ./inputs/ranking_annotation.json --images-from ./inputs/source
```

Outputs are `observed.tsv` with both crop rectangles and the two vote counts, `image-pairs.tsv` with the equal-size comparisons, and `groups.tsv` with scene-to-group membership. Generated local tables include resolved image paths for the scoring tools. The source images, aligned PNGs, and generated local tables belong outside version control. The script checks the input JSON and source photo hashes, verifies the expected rendered image, and refuses changed inputs.
