package dev.stillpoint.camera;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Composition suggestions from a small, upright frame in display coordinates. A positive
 * x goes right and a positive y goes down, including on a mirrored front preview.
 * Instances are confined to the analyzer thread. No sensor pose or distance is inferred.
 */
public final class Coach {
    public static final class Subject {
        public final String scene;
        public final float left, top, right, bottom;

        public Subject(String scene, float left, float top, float right, float bottom) {
            this.scene = scene;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        private boolean usable() {
            boolean recognized = "Portrait".equals(scene) || "Cars".equals(scene)
                    || "Food".equals(scene) || "Animals".equals(scene);
            return recognized && left >= 0 && top >= 0 && right <= 1 && bottom <= 1
                    && right - left > .035f && bottom - top > .035f
                    && (right - left) * (bottom - top) >= .005f;
        }
    }

    public static final class Result {
        public final boolean hasTarget, aligned;
        public final float anchorX, anchorY, targetX, targetY;
        /** Clockwise screen angle of a long edge relative to its nearest axis. */
        public final float rollDegrees, clippedFraction;
        public final String scene, look, feature, cue, reason;
        public final String[] choices, reasons;

        private Result(Track t, boolean aligned, float roll, float clipped, String scene,
                       String look, List<String> cues, List<String> details) {
            hasTarget = t != null;
            this.aligned = aligned;
            anchorX = hasTarget ? t.x : .5f;
            anchorY = hasTarget ? t.y : .5f;
            targetX = hasTarget ? t.goalX : .5f;
            targetY = hasTarget ? t.goalY : .5f;
            feature = hasTarget ? t.kind : "none";
            rollDegrees = roll;
            clippedFraction = clipped;
            this.scene = scene;
            this.look = look;
            choices = cues.toArray(new String[0]);
            cue = choices[0];
            reasons = details.toArray(new String[0]);
            reason = reasons[0];
        }
    }

    private static final int MAX_SIDE = 96;
    private static final float THIRD = 1f / 3f;
    private int w, h, lastWidth, lastHeight;
    private int[] rgb = new int[0], luma = new int[0], queue = new int[0], distance = new int[0];
    private byte[] mask = new byte[0];
    private final int[][] histogram = new int[3][256];
    private final int[] distanceBins = new int[256];
    private final int[] signature = new int[36];
    private long lastMs = Long.MIN_VALUE;
    private float mean, clipped, lowerGreen, upperBlue;
    private Track track;
    private int sightings;
    private boolean held;
    private long steadySince = Long.MIN_VALUE;
    private boolean mirrored;
    private float sensitivity = .5f;

    private float symmetry, sideContrast, verticalContrast;
    private final int[] borderHighlights = new int[4];
    private String displayedScene = "Open frame", pendingScene;
    private long pendingSince, lastSceneEvidence;
    private int sceneReadings;
    private Patch patch;
    // UI tap requests are consumed once on the analyzer thread; a camera switch clears them.
    private float[] requestedPin;

    /** Higher values admit smaller corrections while retaining minimum evidence thresholds. */
    public void setSensitivity(float value) {
        if (!Float.isNaN(value)) sensitivity = Math.max(0, Math.min(1, value));
    }

    public synchronized void pin(float x, float y) {
        if (x >= 0 && x <= 1 && y >= 0 && y <= 1) requestedPin = new float[]{x, y};
    }

    public synchronized void clearPin() {
        requestedPin = new float[0];
    }

    public void setMirrored(boolean mirrored) {
        this.mirrored = mirrored;
    }

    private synchronized float[] consumePin() {
        float[] request = requestedPin;
        requestedPin = null;
        return request;
    }

    private static final class Track {
        String kind, subjectScene, alternate, alternateWhy;
        float x, y, goalX, goalY, left, right, top, bottom, angle, strength, alternateRank;
    }

    /**
     * A tap names a local patch rather than an object identity. Matching starts at the
     * previous location, tests only small displacements and abandons the pin on ambiguity.
     */
    private final class Patch {
        static final int RADIUS = 3;
        static final int COUNT = 49;
        final int[] samples = new int[COUNT];
        final int stride = Math.max(1, Math.min(w, h) / 32);
        int cx, cy;
        float offsetX, offsetY;

        float focusX() { return clamp01((cx + .5f) / w + offsetX); }
        float focusY() { return clamp01((cy + .5f) / h + offsetY); }
    }

    private static float clamp01(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private Patch capturePatch(float nx, float ny) {
        if (w < 12 || h < 12) return null;
        Patch result = new Patch();
        int radius = result.stride * Patch.RADIUS;
        int x = Math.min(w - 1, (int) (nx * w)), y = Math.min(h - 1, (int) (ny * h));
        // An even-colored tap can be tracked if distinctive detail lies nearby.
        float best = 6;
        for (int v = Math.max(radius, y - radius); v <= Math.min(h - 1 - radius, y + radius); v += 2) {
            for (int u = Math.max(radius, x - radius); u <= Math.min(w - 1 - radius, x + radius); u += 2) {
                float detail = patchContrast(u, v, result.stride);
                float utility = detail - .65f * (Math.abs(u - x) + Math.abs(v - y));
                if (utility > best) {
                    best = utility;
                    result.cx = u;
                    result.cy = v;
                }
            }
        }
        if (best <= 6) return null;
        int index = 0;
        for (int j = -radius; j <= radius; j += result.stride) {
            for (int i = -radius; i <= radius; i += result.stride) {
                result.samples[index++] = rgb[(result.cy + j) * w + result.cx + i];
            }
        }
        result.offsetX = nx - (result.cx + .5f) / w;
        result.offsetY = ny - (result.cy + .5f) / h;
        return result;
    }

    private float patchContrast(int x, int y, int stride) {
        int sum = 0, sumSquares = 0;
        int r = Patch.RADIUS * stride;
        for (int j = -r; j <= r; j += stride) {
            for (int i = -r; i <= r; i += stride) {
                int v = luma[(y + j) * w + x + i];
                sum += v;
                sumSquares += v * v;
            }
        }
        float avg = sum / (float) Patch.COUNT;
        return (float) Math.sqrt(Math.max(0, sumSquares / (float) Patch.COUNT - avg * avg));
    }

    private boolean trackPatch() {
        int radius = Patch.RADIUS * patch.stride;
        int reach = Math.max(4, Math.min(w, h) / 8);
        float best = Float.MAX_VALUE, second = Float.MAX_VALUE;
        int x0 = Math.max(radius, patch.cx - reach), x1 = Math.min(w - radius - 1, patch.cx + reach);
        int y0 = Math.max(radius, patch.cy - reach), y1 = Math.min(h - radius - 1, patch.cy + reach);
        int bestX = patch.cx, bestY = patch.cy, ti = 0;
        // Cache the small search tile in the existing scratch queue before component labeling.
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int sum = 0, k = 0;
                for (int j = -radius; j <= radius; j += patch.stride) {
                    for (int i = -radius; i <= radius; i += patch.stride) {
                        int a = patch.samples[k++], b = rgb[(y + j) * w + x + i];
                        sum += Math.abs((a >> 16 & 255) - (b >> 16 & 255))
                                + Math.abs((a >> 8 & 255) - (b >> 8 & 255))
                                + Math.abs((a & 255) - (b & 255));
                    }
                }
                queue[ti++] = sum;
                float error = sum / (3f * Patch.COUNT)
                        + .15f * (Math.abs(x - patch.cx) + Math.abs(y - patch.cy));
                if (error < best) {
                    best = error;
                    bestX = x;
                    bestY = y;
                }
            }
        }
        ti = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int error = queue[ti++];
                if (Math.abs(x - bestX) + Math.abs(y - bestY) >= radius) {
                    second = Math.min(second, error / (3f * Patch.COUNT)
                            + .15f * (Math.abs(x - patch.cx) + Math.abs(y - patch.cy)));
                }
            }
        }
        if (best >= 25 || second < best + .65f || patchContrast(bestX, bestY, patch.stride) < 5) return false;
        patch.cx = bestX;
        patch.cy = bestY;
        return true;
    }

    private static final class Line {
        final boolean horizontal;
        float position, angle, score;

        Line(boolean horizontal) {
            this.horizontal = horizontal;
        }
    }

    public synchronized void reset() {
        clearScene();
        patch = null;
        requestedPin = null;
        steadySince = Long.MIN_VALUE;
        track = null;
        sightings = 0;
        held = false;
        lastMs = Long.MIN_VALUE;
    }

    public Result update(int width, int height, int[] argb, long timestampMs) {
        return update(width, height, argb, timestampMs, null);
    }

    public Result update(int width, int height, int[] argb, long timestampMs, Subject subject) {
        if (width < 8 || height < 8 || argb == null || (long) width * height > argb.length) {
            reset();
            clipped = 0;
            return fallback("Finding a frame", "Original", "Hold the camera on your subject.");
        }

        boolean interrupted = lastMs == Long.MIN_VALUE || timestampMs <= lastMs
                || timestampMs - lastMs > 2400 || width != lastWidth || height != lastHeight;
        float dt = interrupted ? 0 : timestampMs - lastMs;
        lastWidth = width;
        lastHeight = height;
        lastMs = timestampMs;
        sample(width, height, argb);
        boolean cut = changedView();
        if (interrupted || cut) {
            clearScene();
            patch = null;
            steadySince = Long.MIN_VALUE;
            track = null;
            held = false;
        }

        float[] pin = consumePin();
        if (pin != null) {
            patch = pin.length == 0 ? null : capturePatch(pin[0], pin[1]);
            track = null;
            steadySince = Long.MIN_VALUE;
            held = false;
        } else if (patch != null && !trackPatch()) {
            patch = null;
            track = null;
            steadySince = Long.MIN_VALUE;
            held = false;
        }
        boolean known = subject != null && subject.usable();
        if (known && patch != null) {
            float px = patch.focusX(), py = patch.focusY();
            known = px >= subject.left && px <= subject.right && py >= subject.top && py <= subject.bottom;
        }
        Line horizontal = findLine(true);
        Line vertical = findLine(false);
        // Near-vertical edges often reveal architecture, but an equally strong broad
        // horizontal boundary is a clearer visual reference than a single vertical.
        Line line = horizontal.score >= vertical.score * .90f ? horizontal : vertical;
        Track feature = known ? fromBox(subject) : findRegion();
        if (patch != null) {
            if (feature == null) {
                feature = new Track();
                feature.x = patch.focusX();
                feature.y = patch.focusY();
                feature.left = Math.max(0, feature.x - .04f);
                feature.right = Math.min(1, feature.x + .04f);
                feature.top = Math.max(0, feature.y - .04f);
                feature.bottom = Math.min(1, feature.y + .04f);
            }
            feature.kind = "pinned";
        }
        if (feature == null && line.score > 0) feature = fromLine(line);

        String scene = settleScene(inferScene(known ? subject : null, line, feature), timestampMs);
        String look = inferLook(scene);
        if (feature == null) {
            steadySince = Long.MIN_VALUE;
            track = null;
            held = false;
            String cue = "Aim at one distinct subject or a long edge.";
            if (mean < 28) cue = "Aim toward a lit subject to find its outline.";
            if (clipped > .22f) cue = "Aim toward an area with visible detail.";
            return fallback(scene, look, cue);
        }

        boolean same = track != null && track.kind.equals(feature.kind)
                && equal(track.subjectScene, feature.subjectScene)
                && Math.abs(feature.x - track.x) < .30f && Math.abs(feature.y - track.y) < .30f;
        chooseGoal(feature, same ? track : null);
        if (same) {
            float a = (float) (1 - Math.exp(-dt / 170));
            // A tracking lag equivalent to a large fraction of the frame is distracting.
            if (Math.max(Math.abs(feature.x - track.x), Math.abs(feature.y - track.y)) > .11f) {
                a = Math.max(a, .76f);
            }
            // Restart the dwell if composition changes substantially between sampled views.
            if (Math.abs(feature.x - track.x) > .055f || Math.abs(feature.y - track.y) > .055f
                    || Math.abs(feature.angle - track.angle) > 4) {
                steadySince = Long.MIN_VALUE;
                held = false;
            }
            feature.x = mix(track.x, feature.x, a);
            feature.y = mix(track.y, feature.y, a);
            feature.angle = mix(track.angle, feature.angle, a);
            sightings = Math.min(3, sightings + 1);
        } else {
            sightings = 1;
            steadySince = Long.MIN_VALUE;
            held = false;
        }
        track = feature;

        boolean lineTarget = isLine(track);
        float roll = lineTarget ? track.angle : line.angle;
        float dx = track.goalX - track.x;
        float dy = track.goalY - track.y;
        float band = (held ? .050f : .030f) * (1.25f - .5f * sensitivity);
        boolean within = Math.abs(dx) <= band && Math.abs(dy) <= band
                && (!lineTarget || Math.abs(roll) <= (held ? 4f : 3f));
        if (!within) {
            held = false;
            steadySince = Long.MIN_VALUE;
        } else {
            if (steadySince == Long.MIN_VALUE) steadySince = timestampMs;
            held = timestampMs - steadySince >= 420;
        }
        if (sightings < 2) return fallback(scene, look, "Hold the frame for a moment.");

        List<String> choices = new ArrayList<>(3);
        List<String> reasons = new ArrayList<>(3);
        if (held || within) {
            choices.add(held ? "Frame aligned. Hold here." : "Hold steady for a moment.");
        } else if (lineTarget && Math.abs(roll) > 3f) {
            choices.add(rotationCue(roll));
        } else {
            choices.add(moveCue(dx, dy));
        }
        reasons.add(rationale(track, lineTarget, within));
        // Rank the qualifying alternatives from this view, independently of the primary
        // target. An overexposed border is only a framing choice when the subject can stay.
        List<Suggestion> extras = new ArrayList<>(3);
        Suggestion border = brightBorderSuggestion(track);
        if (border != null) extras.add(border);
        if (!lineTarget && line.score > 0 && Math.abs(roll) > 4) {
            extras.add(new Suggestion(.33f + Math.min(.38f, Math.abs(roll) * .025f) + line.score / 550,
                    rotationCue(roll), "A long, high-contrast edge runs at an angle across the view."));
        }
        if (!lineTarget && track.alternate != null) {
            extras.add(new Suggestion(track.alternateRank, track.alternate, track.alternateWhy));
        }
        extras.sort((a, b) -> Float.compare(b.rank, a.rank));
        for (Suggestion option : extras) {
            if (choices.size() == 3) break;
            choices.add(option.cue);
            reasons.add(option.reason);
        }
        return new Result(track, held, roll, clipped, scene, look, choices, reasons);
    }

    private static final class Suggestion {
        final float rank;
        final String cue, reason;
        Suggestion(float rank, String cue, String reason) {
            this.rank = rank;
            this.cue = cue;
            this.reason = reason;
        }
    }

    private Suggestion brightBorderSuggestion(Track t) {
        if (clipped < .04f || clipped > .42f) return null;
        int best = 0;
        for (int i = 1; i < 4; i++) if (borderHighlights[i] > borderHighlights[best]) best = i;
        float portion = borderHighlights[best] / (float) (w * h);
        if (portion < .035f || portion < .68f * clipped) return null;
        if (!isLine(t) && (best == 0 && t.left < .20f || best == 1 && t.right > .80f
                || best == 2 && t.top < .20f || best == 3 && t.bottom > .80f)) return null;
        String edge = new String[]{"left", "right", "top", "bottom"}[best];
        return new Suggestion(.38f + Math.min(.38f, portion * 1.7f),
                "Frame out the bright " + edge + " edge.",
                "Most of the nearly clipped highlights are along that border.");
    }

    private String moveCue(float dx, float dy) {
        float meaningful = Math.max(.035f, Math.max(Math.abs(dx), Math.abs(dy)) * .45f);
        String side = Math.abs(dx) >= meaningful
                ? ((dx > 0) == mirrored ? "right" : "left") : "";
        String vertical = Math.abs(dy) >= meaningful
                ? ((dy > 0) == mirrored ? "down" : "up") : "";
        if (side.isEmpty() && vertical.isEmpty()) {
            if (Math.abs(dx) >= Math.abs(dy)) side = (dx > 0) == mirrored ? "right" : "left";
            else vertical = (dy > 0) == mirrored ? "down" : "up";
        }
        String join = !side.isEmpty() && !vertical.isEmpty() ? " & " : "";
        return (mirrored ? "Guide the subject " : "Aim ") + side + join + vertical + ".";
    }

    private String rationale(Track t, boolean lineTarget, boolean within) {
        if (lineTarget && Math.abs(t.angle) > 3) return "A long edge tilts across the frame.";
        if (within && symmetry > .84f && Math.abs(t.x - .5f) < .08f)
            return "The left and right sides balance around the center.";
        if (within) return "The current placement already fits the frame.";
        if (lineTarget) return "The strongest continuous edge can anchor the composition.";
        if (touchesEdge(t)) return "The visible subject reaches the edge. Give its outline room.";
        if ("Portrait".equals(t.subjectScene)) return "Leave headroom above the person’s upper body.";
        if ("pinned".equals(t.kind)) return "Keep the detail you selected inside a balanced frame.";
        if (Math.abs(sideContrast) > .45f && sideContrast * (t.goalX - t.x) > .025f
                && (sideContrast > 0 ? t.right < .80f : t.left > .20f))
            return (sideContrast > 0 ? "The right border" : "The left border")
                    + " contains more detail. This shift can simplify that edge.";
        return "Give the distinct subject breathing room along its nearer edge.";
    }

    private Result fallback(String scene, String look, String cue) {
        String detail = "The view needs one distinct subject or a continuous edge.";
        if (track != null) detail = "Checking that the measured anchor holds across frames.";
        else if (clipped > .22f) detail = "A large part of this view is close to white.";
        else if ("Low light".equals(scene)) detail = "There is little visible contrast in this light.";
        return new Result(null, false, 0, clipped, scene, look, Arrays.asList(cue),
                Arrays.asList(detail));
    }

    private void sample(int width, int height, int[] input) {
        float scale = Math.min(1, MAX_SIDE / (float) Math.max(width, height));
        w = Math.max(1, Math.round(width * scale));
        h = Math.max(1, Math.round(height * scale));
        int size = w * h;
        if (rgb.length < size) {
            rgb = new int[size];
            luma = new int[size];
            queue = new int[size];
            distance = new int[size];
            mask = new byte[size];
        }
        for (int[] channel : histogram) Arrays.fill(channel, 0);
        int sum = 0, white = 0, sky = 0, greens = 0;
        Arrays.fill(borderHighlights, 0);
        for (int y = 0; y < h; y++) {
            int row = Math.min(height - 1, (int) ((y + .5f) * height / h)) * width;
            for (int x = 0; x < w; x++) {
                int p = y * w + x;
                int c = input[row + Math.min(width - 1, (int) ((x + .5f) * width / w))];
                rgb[p] = c;
                int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                luma[p] = (54 * r + 183 * g + 19 * b) >> 8;
                histogram[0][r]++;
                histogram[1][g]++;
                histogram[2][b]++;
                sum += luma[p];
                // Broad blown patches, excluding saturated single-channel colors.
                if ((r >= 250 && g >= 250) || (g >= 250 && b >= 250) || (r >= 250 && b >= 250)) {
                    white++;
                    if (x < w * .20f) borderHighlights[0]++;
                    if (x >= w * .80f) borderHighlights[1]++;
                    if (y < h * .20f) borderHighlights[2]++;
                    if (y >= h * .80f) borderHighlights[3]++;
                }
                if (y < h / 2 && b > r + 12 && b >= g) sky++;
                if (y >= h / 2 && g > b + 6 && g > r + 3) greens++;
            }
        }
        mean = sum / (float) size;
        clipped = white / (float) size;
        upperBlue = 2f * sky / size;
        lowerGreen = 2f * greens / size;
        int deviation = 0, mirrorDifference = 0;
        int leftEdges = 0, rightEdges = 0, topEdges = 0, bottomEdges = 0;
        for (int y = 1; y < h - 1; y += 2) {
            for (int x = 1; x < w - 1; x += 2) {
                int i = y * w + x;
                int other = y * w + w - x - 1;
                mirrorDifference += Math.abs(luma[i] - luma[other]);
                deviation += (int) (Math.abs(luma[i] - mean) + Math.abs(luma[other] - mean));
                int local = Math.abs(luma[i - 1] - luma[i + 1])
                        + Math.abs(luma[i - w] - luma[i + w]);
                if (x < w * .18f) leftEdges += local;
                if (x > w * .82f) rightEdges += local;
                if (y < h * .18f) topEdges += local;
                if (y > h * .82f) bottomEdges += local;
            }
        }
        symmetry = deviation < size ? 0 : 1 - mirrorDifference / (float) deviation;
        sideContrast = (rightEdges - leftEdges) / (float) (rightEdges + leftEdges + size);
        verticalContrast = (bottomEdges - topEdges) / (float) (bottomEdges + topEdges + size);
    }

    private boolean changedView() {
        int delta = 0;
        for (int j = 0; j < 6; j++) {
            for (int i = 0; i < 6; i++) {
                int index = j * 6 + i;
                int current = rgb[((2 * j + 1) * h / 12) * w + (2 * i + 1) * w / 12];
                int previous = signature[index];
                delta += Math.abs((current >> 16 & 255) - (previous >> 16 & 255))
                        + Math.abs((current >> 8 & 255) - (previous >> 8 & 255))
                        + Math.abs((current & 255) - (previous & 255));
                signature[index] = current;
            }
        }
        return delta > 3 * signature.length * 54;
    }

    private static int quantile(int[] bins, int count) {
        int sum = 0;
        for (int i = 0; i < bins.length; i++) {
            sum += bins[i];
            if (sum >= count) return i;
        }
        return bins.length - 1;
    }

    /** Finds a single compact color/luminance outlier against a sufficiently coherent background. */
    private Track findRegion() {
        int count = w * h;
        int r = quantile(histogram[0], (count + 1) / 2);
        int g = quantile(histogram[1], (count + 1) / 2);
        int b = quantile(histogram[2], (count + 1) / 2);
        Arrays.fill(distanceBins, 0);
        for (int i = 0; i < count; i++) {
            int c = rgb[i];
            int dr = Math.abs((c >> 16 & 255) - r);
            int dg = Math.abs((c >> 8 & 255) - g);
            int db = Math.abs((c & 255) - b);
            int d = (dr + 2 * dg + db + 2 * Math.max(dr, Math.max(dg, db))) / 6;
            distanceBins[d]++;
            distance[i] = d;
        }
        int ambient = quantile(distanceBins, (count * 6 + 9) / 10);
        if (ambient > 69) return null;
        int threshold = Math.max(28, 18 + ambient * 2);
        for (int i = 0; i < count; i++) mask[i] = (byte) (distance[i] > threshold ? 1 : 0);

        Track best = null;
        float runnerUp = 0;
        for (int i = 0; i < count; i++) {
            if (mask[i] == 0) continue;
            mask[i] = 0;
            int cursor = 0, end = 1;
            queue[0] = i;
            int x0 = w, x1 = 0, y0 = h, y1 = 0, sumX = 0, sumY = 0, salience = 0;
            while (cursor < end) {
                int index = queue[cursor++], x = index % w, y = index / w;
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                y0 = Math.min(y0, y);
                y1 = Math.max(y1, y);
                sumX += x;
                sumY += y;
                salience += distance[index];
                if (x > 0) end = enqueue(index - 1, end);
                if (x + 1 < w) end = enqueue(index + 1, end);
                if (y > 0) end = enqueue(index - w, end);
                if (y + 1 < h) end = enqueue(index + w, end);
            }
            int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
            float area = end / (float) count;
            float fill = end / (float) (bw * bh);
            if (area < .012f || area > .39f || fill < .39f || bw > w * .72f
                    || bh > h * .82f || bw < w * .045f || bh < h * .045f) continue;
            float score = (float) Math.sqrt(area) * fill * (salience / (float) end - ambient);
            if (score < 6f) continue;
            if (patch != null) {
                float px = patch.focusX() * w, py = patch.focusY() * h;
                if (px < x0 - 2 || px > x1 + 2 || py < y0 - 2 || py > y1 + 2) continue;
            }
            if (best == null || score > best.strength) {
                if (best != null) runnerUp = Math.max(runnerUp, best.strength);
                best = new Track();
                best.kind = "region";
                best.strength = score;
                best.x = (sumX / (float) end + .5f) / w;
                best.y = (sumY / (float) end + .5f) / h;
                best.left = x0 / (float) w;
                best.top = y0 / (float) h;
                best.right = (x1 + 1f) / w;
                best.bottom = (y1 + 1f) / h;
            } else {
                runnerUp = Math.max(runnerUp, score);
            }
        }
        return best != null && best.strength > runnerUp * (1.75f - .4f * sensitivity) ? best : null;
    }

    private int enqueue(int index, int end) {
        if (mask[index] != 0) {
            mask[index] = 0;
            queue[end++] = index;
        }
        return end;
    }

    /**
     * Compares opposite sides of candidate long edges. A line must have consistent
     * contrast polarity over most of its span. Short textured edges do not qualify.
     */
    private Line findLine(boolean horizontal) {
        Line best = new Line(horizontal);
        int span = horizontal ? w : h, cross = horizontal ? h : w;
        if (span < 12 || cross < 12) return best;
        int stride = Math.max(1, span / 28);
        int offset = cross > 46 ? 2 : 1;
        int from = span / 14, to = span - from;
        int minimumSamples = (int) Math.ceil(.74 * (to - from) / stride);
        for (int degrees = -14; degrees <= 14; degrees += 2) {
            float slope = (float) Math.tan(Math.toRadians(degrees));
            for (int q = Math.max(offset, cross / 9); q < Math.min(cross - offset, cross * 8 / 9); q++) {
                int positive = 0, negative = 0, weight = 0, samples = 0;
                for (int p = from; p < to; p += stride) {
                    int at = Math.round(q + slope * (p - (span - 1) * .5f));
                    if (at < offset || at >= cross - offset) continue;
                    int base = horizontal ? at * w + p : p * w + at;
                    int step = horizontal ? offset * w : offset;
                    int contrast = luma[base + step] - luma[base - step];
                    if (contrast >= 12) positive++;
                    if (contrast <= -12) negative++;
                    weight += Math.min(110, Math.abs(contrast));
                    samples++;
                }
                if (samples < minimumSamples || Math.max(positive, negative) < .73f * samples) continue;
                float score = weight / (float) samples;
                // At small resolutions several neighboring angles can be indistinguishable.
                // Favor the level estimate, especially in a thick, nearly horizontal band.
                score -= Math.abs(degrees) * .22f;
                if (score > 18 && score > best.score) {
                    best.score = score;
                    best.position = (q + .5f) / cross;
                    best.angle = horizontal ? degrees : -degrees;
                }
            }
        }
        return best;
    }

    private static Track fromLine(Line line) {
        Track t = new Track();
        t.kind = line.horizontal ? "horizontal" : "vertical";
        t.x = line.horizontal ? .5f : line.position;
        t.y = line.horizontal ? line.position : .5f;
        t.angle = line.angle;
        return t;
    }

    private static Track fromBox(Subject s) {
        Track t = new Track();
        t.kind = "subject";
        t.subjectScene = s.scene;
        t.left = s.left;
        t.right = s.right;
        t.top = s.top;
        t.bottom = s.bottom;
        t.x = (s.left + s.right) * .5f;
        // Upper body anchor gives portraits some headroom without inferring eye locations.
        t.y = mix(s.top, s.bottom, "Portrait".equals(s.scene) ? .38f : .5f);
        return t;
    }

    private void chooseGoal(Track t, Track previous) {
        float naturalX = thirdOrCenter(t.x, previous == null ? 0 : previous.goalX);
        float naturalY = thirdOrCenter(t.y, previous == null ? 0 : previous.goalY);
        if (isLine(t)) {
            t.goalX = Math.abs(naturalX - t.x) < .06f ? t.x : naturalX;
            t.goalY = Math.abs(naturalY - t.y) < .06f ? t.y : naturalY;
            return;
        }
        if ("Portrait".equals(t.subjectScene)) naturalY = THIRD;
        naturalX = withRoom(naturalX, t.x - t.left, t.right - t.x);
        naturalY = withRoom(naturalY, t.y - t.top, t.bottom - t.y);
        // Estimate only changes observable in the current crop: border clearance, horizontal
        // balance and which of the visible busy borders would move out of the frame. The
        // fixed movement cost lets a good current frame beat a cue for a negligible nudge.
        float centerX = withRoom(.5f, t.x - t.left, t.right - t.x);
        float current = compositionCost(t, t.x, t.y, naturalX, naturalY);
        float balanced = compositionCost(t, naturalX, naturalY, naturalX, naturalY);
        float centered = compositionCost(t, centerX, naturalY, naturalX, naturalY);
        t.goalX = t.x;
        t.goalY = t.y;
        if (balanced < current || centered < current) {
            t.goalX = centered < balanced ? centerX : naturalX;
            t.goalY = naturalY;
        } else if (previous != null && Math.abs(t.x - previous.goalX) < .028f
                && Math.abs(t.y - previous.goalY) < .028f) {
            t.goalX = withRoom(previous.goalX, t.x - t.left, t.right - t.x);
            t.goalY = withRoom(previous.goalY, t.y - t.top, t.bottom - t.y);
        }
        if (Math.abs(centerX - t.goalX) > .09f && Math.abs(centerX - t.x) <= .29f
                && centered - Math.min(current, balanced) < .19f) {
            t.alternateRank = .66f - Math.max(0, centered - Math.min(current, balanced));
            t.alternate = "Try a centered composition.";
            t.alternateWhy = "The subject also fits near the center with room on both sides.";
        }
    }

    private float compositionCost(Track t, float x, float y, float naturalX, float naturalY) {
        float dx = x - t.x, dy = y - t.y;
        float roomX = Math.min(t.left + dx, 1 - t.right - dx);
        float roomY = Math.min(t.top + dy, 1 - t.bottom - dy);
        float movement = Math.abs(dx) + Math.abs(dy);
        float clearance = Math.max(0, .10f - roomX) + Math.max(0, .09f - roomY);
        float balance = Math.abs(x - naturalX) + Math.abs(y - naturalY);
        float symmetryBias = symmetry > .83f && Math.abs(t.x - .5f) < .17f
                ? .50f * Math.abs(x - .5f) : 0;
        return 1.35f * clearance + .72f * balance + symmetryBias
                + .21f * movement + (movement > .0001f ? .04f - .03f * sensitivity : 0)
                - .12f * (sideContrast * dx + verticalContrast * dy);
    }

    /** Do not place the visible portion of the subject closer to a border than it must be. */
    private static float withRoom(float target, float leading, float trailing) {
        float margin = Math.min(.065f, .5f * Math.max(0, 1 - leading - trailing));
        return Math.max(leading + margin, Math.min(1 - trailing - margin, target));
    }

    private static float thirdOrCenter(float v, float previous) {
        if (previous > 0 && previous < .43f && v < .47f) return THIRD;
        if (previous > .57f && v > .53f) return 1 - THIRD;
        if (previous >= .43f && previous <= .57f && v > .38f && v < .62f) return .5f;
        if (v < .415f) return THIRD;
        if (v > .585f) return 1 - THIRD;
        return .5f;
    }

    private void clearScene() {
        displayedScene = "Open frame";
        pendingScene = null;
        sceneReadings = 0;
        lastSceneEvidence = Long.MIN_VALUE;
    }

    /** A one-frame detection cannot change the visible look. Retire a stale label even if
     * successive ambiguous readings suggest different replacements. Geometry is evaluated
     * independently and still drops an unsupported target on the very first missing frame. */
    private String settleScene(String observed, long now) {
        if (observed.equals(displayedScene)) {
            pendingScene = null;
            sceneReadings = 0;
            lastSceneEvidence = now;
            return displayedScene;
        }
        if (!observed.equals(pendingScene)) {
            pendingScene = observed;
            pendingSince = now;
            sceneReadings = 0;
        }
        sceneReadings++;
        long required = "Open frame".equals(displayedScene) ? 180 : 500;
        if (sceneReadings >= 2 && now - pendingSince >= required) {
            displayedScene = observed;
            pendingScene = null;
            sceneReadings = 0;
            lastSceneEvidence = now;
        } else if (lastSceneEvidence != Long.MIN_VALUE && now - lastSceneEvidence > 1000) {
            displayedScene = "Open frame";
            lastSceneEvidence = Long.MIN_VALUE;
        }
        return displayedScene;
    }

    private String inferScene(Subject subject, Line line, Track t) {
        if (subject != null) return subject.scene;
        if (mean < 60 && clipped > .002f) return "Night lights";
        if (mean < 42) return "Low light";
        if (line.score > 0 && line.horizontal && upperBlue > .52f && lowerGreen > .30f)
            return "Open landscape";
        if (line.score > 0) return line.horizontal ? "Long horizontal" : "Architectural lines";
        if (clipped > .28f) return "Bright scene";
        if (t != null) return "Distinct detail";
        return "Open frame";
    }

    private static String inferLook(String scene) {
        switch (scene) {
            case "Portrait": return "Soft portrait";
            case "Food": return "Warm film";
            case "Night lights": return "Night color";
            case "Low light": return "Moody";
            case "Cars":
            case "Architectural lines":
            case "Open landscape":
            case "Animals":
            case "Distinct detail": return "Editorial";
            default: return "Original";
        }
    }

    private static boolean isLine(Track t) {
        return "horizontal".equals(t.kind) || "vertical".equals(t.kind);
    }

    private static boolean touchesEdge(Track t) {
        return t.left < .035f || t.right > .965f || t.top < .035f || t.bottom > .965f;
    }

    private String rotationCue(float angle) {
        if (mirrored) return "Rotate gently until the edge meets the guide.";
        return angle > 0 ? "Try a slight clockwise rotation." : "Try a slight counterclockwise rotation.";
    }

    private static boolean equal(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
