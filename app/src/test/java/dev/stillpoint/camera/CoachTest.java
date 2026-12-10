package dev.stillpoint.camera;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

/** Small synthetic previews in display coordinates; no Android or camera is required. */
public class CoachTest {
    private static final int W = 96;
    private static final int H = 72;
    private static final int BACKGROUND = 0xff414446;
    private static final int SUBJECT = 0xfff5a544;
    private static final long INTERVAL = 250;

    private static int[] solid(int width, int height, int color) {
        int[] image = new int[width * height];
        Arrays.fill(image, color);
        return image;
    }

    private static int[] region(int width, int height, int centerX, int centerY) {
        int[] image = solid(width, height, BACKGROUND);
        for (int y = Math.max(0, centerY - 8); y < Math.min(height, centerY + 8); y++) {
            Arrays.fill(image, y * width + Math.max(0, centerX - 7),
                    y * width + Math.min(width, centerX + 7), SUBJECT);
        }
        return image;
    }

    private static int[] boundary(boolean vertical, double angleDegrees) {
        int[] image = new int[W * H];
        double slope = Math.tan(Math.toRadians(angleDegrees));
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                boolean first = vertical
                        ? x < W * .42 + (y - H * .5) * slope
                        : y < H * .44 + (x - W * .5) * slope;
                image[y * W + x] = first ? 0xffb6cde1 : 0xff405d48;
            }
        }
        return image;
    }

    private static Coach.Result stable(Coach coach, int width, int height, int[] frame, long start) {
        Coach.Result result = null;
        for (int i = 0; i < 5; i++) {
            result = coach.update(width, height, frame, start + i * INTERVAL);
            assertUsable(result);
        }
        return result;
    }

    private static Coach.Result stable(int[] frame) {
        return stable(new Coach(), W, H, frame, 0);
    }

    private static void assertUsable(Coach.Result result) {
        assertNotNull(result.scene);
        assertNotNull(result.cue);
        assertFalse("A cue should remain useful without a target", result.cue.trim().isEmpty());
        assertNotNull(result.choices);
        assertTrue("At most three suggestions", result.choices.length <= 3);
        assertNotNull(result.reasons);
        assertTrue(result.choices.length >= 1);
        assertEquals("Every composition choice has one rationale", result.choices.length, result.reasons.length);
        assertEquals(result.choices[0], result.cue);
        assertEquals(result.reasons[0], result.reason);
        for (String detail : result.reasons) {
            assertNotNull(detail);
            assertFalse("The rationale should be readable without the guide", detail.trim().isEmpty());
        }
        for (String choice : result.choices) {
            assertNotNull(choice);
            assertFalse(choice.trim().isEmpty());
        }
        if (result.hasTarget) {
            assertTrue(result.anchorX >= 0 && result.anchorX <= 1);
            assertTrue(result.anchorY >= 0 && result.anchorY <= 1);
            assertTrue(result.targetX >= 0 && result.targetX <= 1);
            assertTrue(result.targetY >= 0 && result.targetY <= 1);
        }
    }

    @Test public void featurelessFramesOfferFallbackWithoutAnAnchor() {
        for (int color : new int[]{0xff050505, 0xff888888, 0xffffffff, 0xff0000ff}) {
            Coach.Result result = stable(solid(W, H, color));
            assertFalse(result.hasTarget);
            assertFalse(result.aligned);
            assertEquals("none", result.feature);
        }
    }

    @Test public void clippingReflectsMeasuredAreaNotAverageBrightness() {
        int[] bright = solid(W, H, 0xfffefeff);
        assertEquals(1f, stable(bright).clippedFraction, .001f);
        int[] partial = solid(W, H, 0xff808080);
        Arrays.fill(partial, 0, W * H / 4, 0xffffff16);
        assertEquals(.25f, stable(partial).clippedFraction, .025f);
        assertEquals(0f, stable(solid(W, H, 0xffeeeeee)).clippedFraction, .001f);
    }

    @Test public void measuredAnchorAndMirrorSuggestInwardFramingOnOppositeSides() {
        Coach.Result left = stable(region(W, H, 15, 36));
        Coach.Result right = stable(region(W, H, W - 15, 36));
        assertTrue(left.hasTarget);
        assertTrue(right.hasTarget);
        assertEquals("region", left.feature);
        assertEquals(15f / W, left.anchorX, .055f);
        assertEquals(.5f, left.anchorY, .08f);
        assertEquals(1f - left.anchorX, right.anchorX, .045f);
        assertEquals(1f - left.targetX, right.targetX, .045f);
        assertTrue("Bring the left region away from the edge", left.targetX > left.anchorX + .06f);
        assertTrue("Bring the right region away from the edge", right.targetX < right.anchorX - .06f);
        assertFalse("Cue should depend on the measured side", left.cue.equals(right.cue));
    }

    @Test public void portraitAspectRegionsUseThePreviewVerticalAxis() {
        Coach.Result r = stable(new Coach(), H, W, region(H, W, 36, 15), 0);
        assertTrue(r.hasTarget);
        assertEquals(.5f, r.anchorX, .08f);
        assertEquals(15f / W, r.anchorY, .07f);
        assertTrue("Provide room above a high subject", r.targetY > r.anchorY);
    }

    @Test public void trackingFollowsMotionWithoutOvershootingOrSwappingSides() {
        Coach coach = new Coach();
        Coach.Result r = stable(coach, W, H, region(W, H, 12, 36), 0);
        float start = r.anchorX;
        for (int i = 0; i < 8; i++) {
            int x = 14 + i * 2;
            Coach.Result next = coach.update(W, H, region(W, H, x, 36), (5 + i) * INTERVAL);
            assertTrue(next.hasTarget);
            assertTrue("Track rightward motion", next.anchorX >= r.anchorX - .02f);
            assertTrue("Anchor must stay over the measured region", next.anchorX <= (x + 7f) / W);
            assertTrue("Target must stay on the selected side", next.targetX <= .55f);
            r = next;
        }
        assertTrue(r.anchorX > start + .08f);
    }

    @Test public void targetSettlesWhenMeasuredRegionReachesIt() {
        Coach coach = new Coach();
        Coach.Result first = stable(coach, W, H, region(W, H, 15, 36), 0);
        assertTrue(first.hasTarget);
        assertFalse(first.aligned);
        int x = Math.round(first.targetX * W);
        int y = Math.round(first.targetY * H);
        Coach.Result arrived = stable(coach, W, H, region(W, H, x, y), 5 * INTERVAL);
        assertTrue(arrived.hasTarget);
        assertTrue("The visible framing target should lock at the suggested placement", arrived.aligned);
    }

    @Test public void losingAFeatureClearsTheStaleAnchor() {
        Coach coach = new Coach();
        assertTrue(stable(coach, W, H, region(W, H, 15, 36), 0).hasTarget);
        Coach.Result empty = coach.update(W, H, solid(W, H, BACKGROUND), 5 * INTERVAL);
        assertFalse(empty.hasTarget);
        assertFalse(empty.aligned);
    }

    @Test public void distantNewAnchorNeverInterpolatesAcrossSceneCutOrPause() {
        for (long gap : new long[]{INTERVAL, 15000}) {
            Coach coach = new Coach();
            assertTrue(stable(coach, W, H, region(W, H, 14, 36), 0).hasTarget);
            int[] replacement = region(W, H, 83, 36);
            long t = 4 * INTERVAL + gap;
            Coach.Result cut = coach.update(W, H, replacement, t);
            assertFalse("Wait for a fresh stable measurement", cut.hasTarget);
            Coach.Result acquired = coach.update(W, H, replacement, t + INTERVAL);
            assertTrue(acquired.hasTarget);
            assertEquals(83f / W, acquired.anchorX, .055f);
        }
    }

    @Test public void horizonAngleFollowsTheBoundaryInScreenCoordinates() {
        for (int degrees : new int[]{-8, 8}) {
            Coach.Result r = stable(boundary(false, degrees));
            assertTrue(r.hasTarget);
            assertEquals("horizontal", r.feature);
            assertEquals("Angle of a full-width edge", degrees, r.rollDegrees, 3f);
            assertEquals(.44f, r.anchorY, .07f);
            assertFalse("A tilted edge should not lock", r.aligned);
        }
    }

    @Test public void verticalAngleUsesTheSameRotationConvention() {
        for (int degrees : new int[]{-8, 8}) {
            Coach.Result r = stable(boundary(true, degrees));
            assertTrue(r.hasTarget);
            assertEquals("vertical", r.feature);
            assertEquals(-degrees, r.rollDegrees, 3f);
        }
    }

    @Test public void nearCenterJitterDoesNotFlipTargetBetweenThirds() {
        Coach coach = new Coach();
        Coach.Result start = stable(coach, W, H, region(W, H, W / 2 - 1, 34), 0);
        assertTrue(start.hasTarget);
        for (int i = 0; i < 12; i++) {
            int centerX = W / 2 + (i % 2 == 0 ? 1 : -1);
            Coach.Result r = coach.update(W, H, region(W, H, centerX, 34), (5 + i) * INTERVAL);
            assertTrue(r.hasTarget);
            assertEquals("Keep the target stable across small centroid changes",
                    start.targetX, r.targetX, .07f);
        }
    }

    @Test public void angleSettlesWhenTheCameraLevelsOut() {
        Coach coach = new Coach();
        Coach.Result start = stable(coach, W, H, boundary(false, 9), 0);
        assertTrue(start.hasTarget);
        assertTrue(start.rollDegrees > 5f);
        int[] angles = {8, 6, 4, 2, 0, 0, 0, 0};
        Coach.Result r = null;
        for (int i = 0; i < angles.length; i++) {
            r = coach.update(W, H, boundary(false, angles[i]), (5 + i) * INTERVAL);
            assertUsable(r);
        }
        assertTrue(r.hasTarget);
        assertEquals("horizontal", r.feature);
        assertEquals("The old tilt must clear after the camera levels out", 0, r.rollDegrees, 2f);
    }

    /** Two equally salient, separate components leave the automatic choice ambiguous. */
    private static int[] twinRegions() {
        return twinRegions(20);
    }

    private static int[] twinRegions(int leftCenter) {
        int[] left = region(W, H, leftCenter, 36);
        int[] right = region(W, H, 76, 36);
        for (int i = 0; i < left.length; i++) {
            if (right[i] == SUBJECT) left[i] = SUBJECT;
        }
        return left;
    }

    @Test public void equallyStrongRegionsAbstainUntilUserPicksOne() {
        Coach coach = new Coach();
        assertFalse(stable(coach, W, H, twinRegions(), 0).hasTarget);
    }

    @Test public void pinChoosesTheTappedRegionAndCanBeCleared() {
        int[] frame = twinRegions();
        for (int center : new int[]{20, 76}) {
            Coach coach = new Coach();
            assertFalse(stable(coach, W, H, frame, 0).hasTarget);
            // Tap inside the component near its left edge so a local patch has contrast.
            coach.pin((center - 5f) / W, .5f);
            coach.update(W, H, frame, 5 * INTERVAL);
            Coach.Result picked = coach.update(W, H, frame, 6 * INTERVAL);
            assertTrue(picked.hasTarget);
            assertEquals("pinned", picked.feature);
            assertEquals(center / (float) W, picked.anchorX, .09f);
            assertEquals(.5f, picked.anchorY, .11f);
            coach.clearPin();
            assertFalse("Clearing the pin restores automatic ambiguity handling",
                    stable(coach, W, H, frame, 7 * INTERVAL).hasTarget);
        }
    }

    @Test public void vanishedPinDoesNotReacquireAnOldScreenCoordinate() {
        Coach coach = new Coach();
        int[] frame = twinRegions();
        stable(coach, W, H, frame, 0);
        coach.pin(15f / W, .5f);
        assertEquals("pinned", stable(coach, W, H, frame, 5 * INTERVAL).feature);
        assertFalse(stable(coach, W, H, solid(W, H, BACKGROUND), 10 * INTERVAL).hasTarget);
        assertFalse("A disappeared pin cannot silently choose a new subject at the same pixel",
                stable(coach, W, H, frame, 15 * INTERVAL).hasTarget);
    }

    @Test public void frontCueDescribesScreenDirectionAndRearCueDescribesCameraAim() {
        for (int center : new int[]{15, W - 15}) {
            int[] frame = region(W, H, center, H / 2);
            String requiredMotion = center < W / 2 ? "right" : "left";
            String requiredAim = center < W / 2 ? "left" : "right";
            Coach front = new Coach();
            front.setMirrored(true);
            Coach.Result selfie = stable(front, W, H, frame, 0);
            String selfieCue = selfie.cue.toLowerCase(java.util.Locale.ROOT);
            assertTrue(selfie.hasTarget);
            assertTrue(selfieCue, selfieCue.contains("guide the subject"));
            assertTrue(selfieCue, selfieCue.contains(requiredMotion));
            Coach rear = new Coach();
            rear.setMirrored(false);
            Coach.Result back = stable(rear, W, H, frame, 0);
            String rearCue = back.cue.toLowerCase(java.util.Locale.ROOT);
            assertTrue(back.hasTarget);
            assertTrue(rearCue, rearCue.contains("aim"));
            assertTrue(rearCue, rearCue.contains(requiredAim));
        }
    }

    @Test public void centeredSymmetricSubjectCanStayPreciselyWhereItIs() {
        Coach coach = new Coach();
        int[] centered = region(W, H, W / 2, H / 2);
        for (int i = 0; i < 7; i++) {
            Coach.Result r = coach.update(W, H, centered, i * INTERVAL);
            if (i < 2) continue;
            assertTrue(r.hasTarget);
            assertTrue("A centered, stable frame should lock without requesting motion", r.aligned);
            assertEquals(r.anchorX, r.targetX, .015f);
            assertEquals(r.anchorY, r.targetY, .015f);
        }
    }

    @Test public void twoAxisCuesMoveTowardTheTargetOnBothAxes() {
        int[] corner = region(W, H, 15, 10);
        for (boolean mirrored : new boolean[]{false, true}) {
            Coach coach = new Coach();
            coach.setMirrored(mirrored);
            Coach.Result r = stable(coach, W, H, corner, 0);
            assertTrue(r.hasTarget);
            assertTrue(r.targetX > r.anchorX + .08f);
            assertTrue(r.targetY > r.anchorY + .08f);
            String cue = r.cue.toLowerCase(java.util.Locale.ROOT);
            assertTrue(cue, cue.contains(mirrored ? "right" : "left"));
            assertTrue(cue, cue.contains(mirrored ? "down" : "up"));
        }
    }

    @Test public void aBoxSlopedEdgeAndClippedSkyOfferThreeMeasuredChoices() {
        int[] frame = boundary(false, 10);
        // Clip six sky rows (8.3% of the frame) while leaving the dominant horizon visible.
        Arrays.fill(frame, 0, 6 * W, 0xffffffff);
        Coach coach = new Coach();
        Coach.Subject box = new Coach.Subject("Cars", .08f, .55f, .28f, .79f);
        Coach.Result r = null;
        for (int i = 0; i < 5; i++) {
            r = coach.update(W, H, frame, i * INTERVAL, box);
            assertUsable(r);
        }
        assertEquals("subject", r.feature);
        assertTrue(r.clippedFraction > .05f);
        assertTrue(Math.abs(r.rollDegrees) > 4f);
        assertEquals(3, r.choices.length);
        assertFalse(r.reasons[1].equals(r.reasons[2]));
    }

    @Test public void looksFollowSemanticSubjectOrMeasuredSceneFeatures() {
        Coach.Result food = boxed(new Coach.Subject("Food", .35f, .36f, .65f, .66f));
        assertEquals("Food", food.scene);
        assertEquals("Warm film", food.look);

        int[] dim = solid(W, H, 0xff151515);
        Coach.Result unlit = stable(dim);
        assertEquals("Low light", unlit.scene);
        assertEquals("Moody", unlit.look);
        for (int y = 21; y < 28; y++) {
            Arrays.fill(dim, y * W + 43, y * W + 50, 0xffffffd2);
        }
        Coach.Result lit = stable(dim);
        assertEquals("Night lights", lit.scene);
        assertEquals("Night color", lit.look);

        Coach.Result landscape = stable(boundary(false, -8));
        assertEquals("Open landscape", landscape.scene);
        assertEquals("Editorial", landscape.look);
    }

    @Test public void highSensitivityAdmitsSmallerCorrectionsThanLowSensitivity() {
        boolean changed = false;
        for (int x = 36; x <= 46; x++) {
            int[] image = region(W, H, x, H / 2);
            Coach relaxed = new Coach();
            Coach sensitive = new Coach();
            relaxed.setSensitivity(0f);
            sensitive.setSensitivity(1f);
            Coach.Result low = stable(relaxed, W, H, image, 0);
            Coach.Result high = stable(sensitive, W, H, image, 0);
            assertTrue(low.hasTarget && high.hasTarget);
            assertEquals("Sensitivity must not change the measured anchor", low.anchorX, high.anchorX, .001f);
            if (low.aligned && !high.aligned && Math.abs(high.targetX - high.anchorX) > .02f) {
                changed = true;
            }
        }
        assertTrue("A sensitivity change should admit a smaller framing correction", changed);
    }

    @Test public void nearSidePlacementsStayAlignedWhenTheyAlreadyFit() {
        for (int x : new int[]{W / 3, 2 * W / 3}) {
            Coach coach = new Coach();
            assertTrue(stable(coach, W, H, region(W, H, x, 36), 0).aligned);
            for (int i = 0; i < 6; i++) {
                int jittered = x + (i % 2 == 0 ? 1 : -1);
                Coach.Result r = coach.update(W, H, region(W, H, jittered, 36), (5 + i) * INTERVAL);
                assertTrue(r.hasTarget);
                assertTrue("Preserve a framing lock through a one-pixel change", r.aligned);
                assertEquals(x / (float) W, r.targetX, .025f);
            }
        }
    }

    @Test public void tappedRegionFollowsSmallMovesWhileItsTwinStaysStill() {
        Coach coach = new Coach();
        int[] frame = twinRegions(20);
        stable(coach, W, H, frame, 0);
        coach.pin(15f / W, .5f);
        Coach.Result locked = stable(coach, W, H, frame, 5 * INTERVAL);
        assertEquals("pinned", locked.feature);
        Coach.Result moving = locked;
        for (int i = 1; i <= 8; i++) {
            int activeCenter = 20 + 2 * i;
            moving = coach.update(W, H, twinRegions(activeCenter), (9 + i) * INTERVAL);
            assertEquals("pinned", moving.feature);
            assertEquals("Track the moving region in front of its stationary twin",
                    activeCenter / (float) W, moving.anchorX, .048f);
        }
        assertTrue(moving.anchorX > locked.anchorX + .10f);
        coach.clearPin();
        assertFalse(stable(coach, W, H, twinRegions(36), 18 * INTERVAL).hasTarget);
    }

    @Test public void aSingleSemanticReadingCannotChangeAnEstablishedLook() {
        Coach coach = new Coach();
        int[] detail = region(W, H, 20, 36);
        Coach.Result baseline = stable(coach, W, H, detail, 0);
        assertEquals("Distinct detail", baseline.scene);
        assertEquals("Editorial", baseline.look);
        Coach.Subject food = new Coach.Subject("Food", .12f, .36f, .30f, .65f);
        Coach.Result flash = coach.update(W, H, detail, 5 * INTERVAL, food);
        assertEquals(baseline.scene, flash.scene);
        assertEquals(baseline.look, flash.look);
        Coach.Result clear = coach.update(W, H, detail, 6 * INTERVAL);
        assertEquals(baseline.look, clear.look);

        Coach.Result persistent = null;
        for (int i = 7; i <= 11; i++) {
            persistent = coach.update(W, H, detail, i * INTERVAL, food);
            assertUsable(persistent);
        }
        assertEquals("Food", persistent.scene);
        assertEquals("Warm film", persistent.look);
    }

    @Test public void hardCutClearsPriorSubjectAndLookOnTheFirstNewFrame() {
        Coach coach = new Coach();
        int[] dark = solid(W, H, BACKGROUND);
        Coach.Subject person = new Coach.Subject("Portrait", .12f, .2f, .38f, .7f);
        Coach.Result before = null;
        for (int i = 0; i < 5; i++) before = coach.update(W, H, dark, i * INTERVAL, person);
        assertTrue(before.hasTarget);
        assertEquals("Portrait", before.scene);
        assertEquals("Soft portrait", before.look);
        Coach.Result after = coach.update(W, H, solid(W, H, 0xffffffff), 5 * INTERVAL);
        assertUsable(after);
        assertFalse(after.hasTarget);
        assertFalse(after.aligned);
        assertFalse(before.scene.equals(after.scene));
        assertEquals("Original", after.look);
    }

    private static Coach.Result stableWithSubject(int[] frame, Coach.Subject subject) {
        Coach coach = new Coach();
        Coach.Result last = null;
        for (int i = 0; i < 5; i++) {
            last = coach.update(W, H, frame, i * INTERVAL, subject);
            assertUsable(last);
        }
        return last;
    }

    private static String brightBorderCue(Coach.Result r) {
        for (String choice : r.choices) {
            String lower = choice.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("frame out")) return lower;
        }
        return null;
    }

    @Test public void brightBorderAlternativePreservesTheSubject() {
        int[] centerPatch = solid(W, H, BACKGROUND);
        // A clipped 24 × 24 block near frame center covers exactly as many pixels as six sky rows.
        for (int y = 24; y < 48; y++) Arrays.fill(centerPatch, y * W + 36, y * W + 60, 0xffffffff);
        Coach.Subject centered = new Coach.Subject("Cars", .3f, .26f, .7f, .73f);
        Coach.Result central = stableWithSubject(centerPatch, centered);
        assertEquals("subject", central.feature);
        assertTrue(central.clippedFraction > .08f);
        assertNull("The clipped patch is on the subject", brightBorderCue(central));

        int[] topStripe = solid(W, H, BACKGROUND);
        Arrays.fill(topStripe, 0, W * 6, 0xffffffff);
        Coach.Subject touching = new Coach.Subject("Cars", .25f, .02f, .71f, .38f);
        Coach.Result overlap = stableWithSubject(topStripe, touching);
        assertEquals("subject", overlap.feature);
        assertEquals(central.clippedFraction, overlap.clippedFraction, .001f);
        assertNull("Cropping this border would cut the visible subject", brightBorderCue(overlap));

        Coach.Result separate = stableWithSubject(topStripe, centered);
        assertEquals("subject", separate.feature);
        assertEquals(central.clippedFraction, separate.clippedFraction, .001f);
        String cue = brightBorderCue(separate);
        assertNotNull("The bright top border can be removed while the car remains in view", cue);
        assertTrue(cue.contains("top"));
    }

    private static Coach.Result boxed(Coach.Subject subject) {
        Coach coach = new Coach();
        int[] image = solid(W, H, BACKGROUND);
        Coach.Result r = null;
        for (int i = 0; i < 5; i++) {
            r = coach.update(W, H, image, i * INTERVAL, subject);
            assertUsable(r);
        }
        return r;
    }

    @Test public void portraitTargetMovesWholeBoxInBoundsWithHeadroom() {
        float left = .04f, top = .025f, right = .29f, bottom = .40f;
        Coach.Result r = boxed(new Coach.Subject("Portrait", left, top, right, bottom));
        assertTrue(r.hasTarget);
        assertEquals("subject", r.feature);
        assertEquals("Portrait", r.scene);
        assertTrue(r.anchorX >= left && r.anchorX <= right);
        assertTrue(r.anchorY >= top && r.anchorY <= bottom);
        float dx = r.targetX - r.anchorX;
        float dy = r.targetY - r.anchorY;
        assertTrue(left + dx >= .045f);
        assertTrue(top + dy >= .045f);
        assertTrue(right + dx <= .955f);
        assertTrue(bottom + dy <= .955f);
    }

    @Test public void nearlyFullFrameSubjectCannotBeMovedIntoACrop() {
        float left = .01f, top = .01f, right = .99f, bottom = .99f;
        Coach.Result r = boxed(new Coach.Subject("Portrait", left, top, right, bottom));
        if (r.hasTarget) {
            assertTrue(Math.abs(r.targetX - r.anchorX) <= .011f);
            assertTrue(Math.abs(r.targetY - r.anchorY) <= .011f);
        }
    }

    @Test public void invalidBoxesCannotCreateTargetsOnFlatBackground() {
        for (Coach.Subject bad : new Coach.Subject[]{
                new Coach.Subject("Portrait", .75f, .2f, .25f, .5f),
                new Coach.Subject("Portrait", -.3f, .2f, .25f, .5f),
                new Coach.Subject("Portrait", Float.NaN, .2f, .25f, .5f)}) {
            assertFalse(boxed(bad).hasTarget);
        }
    }
}
