package dev.stillpoint.camera;

/** Scene features for an already-observed rectangle. Expects unsigned luma on a 48 by 36 grid. */
public final class ObservedFeatures {
    public static final int W = 48, H = 36;
    public static final String[] NAMES = {
        "mean", "contrast", "dark", "bright", "detail", "horizontal_share",
        "edge_activity", "center_activity", "upper_activity", "lower_activity",
        "spread_x", "spread_y", "offset_x", "offset_y", "thirds_x", "thirds_y",
        "luma_symmetry", "detail_imbalance", "highlights_on_border", "darks_on_border"
    };

    private ObservedFeatures() {}

    public static double[] extract(int[] luma) {
        if (luma.length != W * H) throw new IllegalArgumentException("Wrong luma grid");
        double sum = 0, sum2 = 0, dark = 0, light = 0, borderLight = 0, borderDark = 0;
        double edge = 0, horizontal = 0, rim = 0, center = 0, top = 0, bottom = 0;
        double weight = 0, wx = 0, wy = 0, wx2 = 0, wy2 = 0, left = 0, symmetry = 0;
        for (int y=0; y<H; y++) {
            for (int x=0; x<W; x++) {
                int index = y*W+x;
                int pixel = luma[index];
                if (pixel<0 || pixel>255) throw new IllegalArgumentException("Luma outside 0..255");
                double level = pixel / 255.0;
                double nx = (x+.5)/W, ny = (y+.5)/H;
                boolean nearRim = nx<.12 || nx>.88 || ny<.12 || ny>.88;
                sum += level;
                sum2 += level*level;
                if (pixel<=12) { dark++; if (nearRim) borderDark++; }
                if (pixel>=243) { light++; if (nearRim) borderLight++; }
                symmetry += Math.abs(pixel-luma[y*W+W-1-x])/255.0;
                int leftX = Math.max(0,x-1), rightX = Math.min(W-1,x+1);
                int topY = Math.max(0,y-1), bottomY = Math.min(H-1,y+1);
                double gx = Math.abs(luma[y*W+rightX]-luma[y*W+leftX])/255.0;
                double gy = Math.abs(luma[bottomY*W+x]-luma[topY*W+x])/255.0;
                double contrast = gx+gy;
                horizontal += gx;
                edge += contrast;
                if (nearRim) rim += contrast;
                if (Math.abs(nx-.5)<.25 && Math.abs(ny-.5)<.25) center += contrast;
                if (ny<1.0/3) top += contrast;
                if (ny>2.0/3) bottom += contrast;
                if (nx<.5) left += contrast;
                weight += contrast;
                wx += nx*contrast; wy += ny*contrast;
                wx2 += nx*nx*contrast; wy2 += ny*ny*contrast;
            }
        }
        double total = W*H;
        double mean = sum/total;
        double divisor = Math.max(edge,1e-9);
        double mx = weight>0 ? wx/weight : .5, my = weight>0 ? wy/weight : .5;
        return new double[]{
            mean,Math.sqrt(Math.max(0,sum2/total-mean*mean)),dark/total,light/total,
            edge/total,horizontal/divisor,rim/divisor,center/divisor,top/divisor,bottom/divisor,
            Math.sqrt(Math.max(0,wx2/divisor-mx*mx)),Math.sqrt(Math.max(0,wy2/divisor-my*my)),
            Math.abs(mx-.5),my-.5,distanceToThird(mx),distanceToThird(my),
            symmetry/total,Math.abs(2*left-edge)/divisor,borderLight/total,borderDark/total
        };
    }

    private static double distanceToThird(double coordinate) {
        return Math.min(Math.abs(coordinate-1.0/3),Math.abs(coordinate-2.0/3));
    }

    public static double score(double[] weights,double[] features) {
        if (weights.length!=NAMES.length || features.length!=weights.length)
            throw new IllegalArgumentException("Wrong weight or feature count");
        double score=0;
        for (int i=0;i<weights.length;i++) score+=weights[i]*features[i];
        return score;
    }
}
