# Offline framing experiment

The release reference is Stillpoint 1.1.0, commit cc1abb4. This experiment compares translations of a fixed-size frame. Pairs that change zoom, aspect ratio or perspective need different evaluation. The existing object detector is outside the training objective.

## Evaluation specified before fitting

- Split at source-scene level. Where source/creator series are available, keep them together across partitions. Use a seeded hash of group identity for a fixed 70% training, 10% validation and 20% test allocation. Exclude duplicate pairs and repeated copies of the same photo across partitions.
- Keep direct human votes distinct from an editor's chosen frame paired with a generated translation. Report both label provenance and groups per split. A generated alternative has no implied human rejection. If measured human vote ties are supplied, report how many and exclude them from decisive accuracy.
- The neutral input for a pair is the midpoint viewport. Use only information present there. The baseline harness reads the released composition cost. Its application to a supplied pair is an offline comparison. The live finder proposes its own three goals. Report the observable-area and clipping guards, abstentions and eligible-only results.
- The candidate is a regularized linear pairwise logistic model. Give each source scene equal total weight during fitting. Use the training partition to estimate feature scales. Use a fixed 0.35 logit margin before overriding a baseline decision. Keep the fallback on blank, unsafe and unsupported views. Compare raw and gated scores. Credit a predicted tie as one-half against a decisive label.
- Report scene-macro and pair-micro preference accuracy, observed regressions and improvements, and a 95% interval on the paired accuracy difference by resampling independent groups. Report available anchor/lighting/edge slices, group counts, and scoring latency. Tiny slices are descriptive. An estimated millisecond or an emulator test cannot establish S26 Ultra performance.
- Qualify a production change only if there is credible improvement on independent human judgments, adequate supporting scenes, and safe native behavior. A proxy-only improvement does not establish aesthetic preference. Check untouched production behavior when withholding an unqualified candidate.

A crop label cannot validate an instruction to change physical position. Assess panning, tracking stability, alignment and perspective changes separately on authorized footage and in the actual Android camera path. Surface missing hardware or footage explicitly.

## Secondary model for already-observed pixels

Fit a separate 20-coefficient linear model on actual FCDB voter fractions for all geometries having an independently cleared photograph. Its input is four luma samples averaged per cell on a 48×36 grid for each candidate. Compare within each scene. No intercept, body/face classification, target photo identifiers, crop coordinates, resize factor or label-order metadata enter the model. Use the same group split, training-only scale and ridge coefficient 0.15. Report equal-area translations and size-changing pairs separately. Only the translation subset can be compared to the released movement cost. A later, already-observed frame is a valid input; an imagined future camera frame is not.
