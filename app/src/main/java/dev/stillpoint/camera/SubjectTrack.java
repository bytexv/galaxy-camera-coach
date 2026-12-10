package dev.stillpoint.camera;

/** Brief, drift-limited template match between model calls. Compares against the original patch. */
final class SubjectTrack {
    private static final int GRID = 7;
    private final int[] template = new int[GRID * GRID];
    private Coach.Subject original;
    private float offsetX, offsetY;
    private long firstSeen;

    void clear() { original = null; }

    void start(Coach.Subject box, int w, int h, int[] pixels, long now) {
        original = box;
        offsetX = offsetY = 0;
        firstSeen = now;
        if (box == null) return;
        int min = 255, max = 0;
        for (int i = 0; i < template.length; i++) {
            template[i] = sample(w, h, pixels, i, 0, 0);
            int c = template[i];
            int y = (((c >> 16) & 255) + 2 * ((c >> 8) & 255) + (c & 255)) / 4;
            min = Math.min(min, y);
            max = Math.max(max, y);
        }
        if (max - min < 28) clear();
    }

    Coach.Subject follow(int w, int h, int[] pixels, long now) {
        if (original == null || now - firstSeen > 2100 || now < firstSeen) {
            clear();
            return null;
        }
        float bestX = offsetX, bestY = offsetY;
        float bestCost = Float.POSITIVE_INFINITY;
        for (int jy = -3; jy <= 3; jy++) {
            for (int ix = -3; ix <= 3; ix++) {
                float x = offsetX + ix * .018f, y = offsetY + jy * .018f;
                if (Math.abs(x) > .12f || Math.abs(y) > .12f || original.left + x < 0
                        || original.top + y < 0 || original.right + x > 1 || original.bottom + y > 1) continue;
                int diff = 0;
                for (int i = 0; i < template.length; i++) {
                    int a = template[i], b = sample(w, h, pixels, i, x, y);
                    diff += Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                            + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
                            + Math.abs((a & 255) - (b & 255));
                }
                float cost = diff / (3f * template.length) + .9f * (Math.abs(jy) + Math.abs(ix));
                if (cost < bestCost) {
                    bestCost = cost;
                    bestX = x;
                    bestY = y;
                }
            }
        }
        if (bestCost > 23f) {
            clear();
            return null;
        }
        offsetX = bestX;
        offsetY = bestY;
        return new Coach.Subject(original.scene, original.left + bestX, original.top + bestY,
                original.right + bestX, original.bottom + bestY);
    }

    private int sample(int w, int h, int[] pixels, int i, float dx, float dy) {
        float x = original.left + dx + ((i % GRID) + .5f) / GRID * (original.right - original.left);
        float y = original.top + dy + ((i / GRID) + .5f) / GRID * (original.bottom - original.top);
        int px = Math.max(0, Math.min(w - 1, (int) (x * w)));
        int py = Math.max(0, Math.min(h - 1, (int) (y * h)));
        return pixels[py * w + px];
    }
}
