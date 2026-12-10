# Archival framing comparisons

Four published discussions compare a wider source photograph (A) to a crop (B). Three took place on Wikimedia Commons and one on English Wikipedia. The ledger pins each discussion revision, the source file revisions and hashes, attribution and rights evidence. These four families are reserved for qualitative evaluation.

Count a reviewer once when they explicitly compare these frames. The ledger records “either acceptable” separately from directional preferences. The Ronet reviewers split one vote apiece. The TSV preserves the two directional counts, since the scorer has no column for indifference. Assessment should report the split separately and keep the four scene families independent. The photos have unequal frame sizes and provide no measurements of camera movement.

## Reproduce locally

Place the wider JPEGs in a private directory using each A entry’s `cache_name`. Each B entry pins the published comparison image for inspection. Both boxes in the scoring table refer to A, which isolates composition from minor differences in JPEG processing. This matters most for the NOAA pair.

```sh
python3 experiments/archival/emit_observed.py "$CACHE" > "$OUTPUT/archival-observed.tsv"
sh experiments/observed/run.sh "$OUTPUT/archival-observed.tsv" "$OUTPUT/archival-features.tsv"
```

The Python command uses the standard library and checks the four wider-file SHA-256 hashes before emitting rows. Add `--verify-crops` to check all eight files when the published crops are also cached. Use a private output directory because the generated TSV includes resolved local image paths.
