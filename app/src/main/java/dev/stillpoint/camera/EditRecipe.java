package dev.stillpoint.camera;

import android.graphics.*;

/** An immutable rendering recipe shared by the preview, JPEG writer and edit receipt. */
final class EditRecipe {
    static final String[] FRAMES = {"None", "Paper", "Ink"};
    static final EditRecipe ORIGINAL = new EditRecipe("Original", 0, 0, 0, 100, 0, 0, 0);
    final String look;
    final int strength, exposure, contrast, saturation, fade, splitTone, frame;
    private final Paint matte = new Paint();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

    EditRecipe(String look, int strength, int exposure, int contrast, int saturation,
               int fade, int splitTone, int frame) {
        this.look = look;
        this.strength = strength;
        this.exposure = exposure;
        this.contrast = contrast;
        this.saturation = saturation;
        this.fade = fade;
        this.splitTone = splitTone;
        this.frame = frame;
        matte.setColor(frame == 1 ? 0xffeeeae0 : frame == 2 ? 0xff1c1c1b : Color.BLACK);
        if (!changed()) return;
        ColorMatrix grade = new ColorMatrix(Looks.matrix(look, strength));
        ColorMatrix sat = new ColorMatrix();
        sat.setSaturation(saturation / 100f);
        grade.postConcat(sat);
        float gain = (float) Math.pow(2, exposure / 100.0);
        float k = 1 + contrast / 160f;
        float shadowLift = fade * .38f;
        float compress = 1 - fade * .0026f;
        float slope = k * gain * compress;
        float offset = (128 * (1 - k)) * compress + shadowLift;
        // Warm highlights and cool shadows through opposing channel gains/offsets.
        float split = splitTone / 100f;
        grade.postConcat(new ColorMatrix(new float[]{
                slope * (1 + .12f * split),0,0,0,offset - 12 * split,
                0,slope,0,0,offset,
                0,0,slope * (1 - .13f * split),0,offset + 16 * split,
                0,0,0,1,0
        }));
        paint.setColorFilter(new ColorMatrixColorFilter(grade));
    }

    boolean changed() {
        return (Looks.indexOf(look) != 0 && strength > 0) || exposure != 0 || contrast != 0
                || saturation != 100 || fade != 0 || splitTone != 0 || frame != 0;
    }

    void draw(Canvas canvas, Bitmap bitmap, Rect bounds, RectF imageArea) {
        canvas.drawRect(bounds, matte);
        imageArea.set(bounds);
        if (frame != 0) {
            // Scale the entire photo into the matte; leave all four image edges visible.
            imageArea.inset(imageArea.width() * .035f, imageArea.height() * .035f);
        }
        canvas.drawBitmap(bitmap, null, imageArea, paint);
    }

    String describe() {
        return look + " " + strength + "%; exposure " + exposure / 100f + " EV; contrast " + contrast
                + "; saturation " + saturation + "%; fade " + fade + "%; split tone " + splitTone
                + "%; frame " + FRAMES[frame];
    }
}
