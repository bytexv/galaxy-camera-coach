package dev.stillpoint.camera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** ImageView fits this drawable to the viewport; the recipe fits the photo into its frame. */
final class StudioPicture extends Drawable {
    private final Bitmap photo;
    private final RectF imageArea = new RectF();
    private EditRecipe recipe = EditRecipe.ORIGINAL;

    StudioPicture(Bitmap photo) { this.photo = photo; }

    void show(EditRecipe recipe) {
        if (this.recipe == recipe) return;
        this.recipe = recipe;
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) { recipe.draw(canvas, photo, getBounds(), imageArea); }
    @Override public int getIntrinsicWidth() { return photo.getWidth(); }
    @Override public int getIntrinsicHeight() { return photo.getHeight(); }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter colorFilter) {}
}
