package dev.stillpoint.camera;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.util.Size;
import java.io.IOException;

/** Decode only the pixels needed for this surface. ImageDecoder applies encoded orientation. */
final class PhotoPixels {
    static final class Decoded {
        final Bitmap bitmap;
        final Size inputSize, exportSize;

        Decoded(Bitmap bitmap, Size inputSize, Size exportSize) {
            this.inputSize = inputSize;
            this.bitmap = bitmap;
            this.exportSize = exportSize;
        }
    }

    private PhotoPixels() {}

    static Decoded read(Context context, Uri uri, boolean preview) throws IOException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            throw new IOException("Open a photo from your device.");
        }
        // The export has two 4-byte sRGB bitmaps plus encoder overhead. Reserve most of the
        // heap for the decoder, camera activity and UI. Bound panoramas on their long edge.
        return read(ImageDecoder.createSource(context.getContentResolver(), uri), preview);
    }

    static Decoded read(ImageDecoder.Source src, boolean preview) throws IOException {
        long exportPixels = Math.min(16_000_000L, Runtime.getRuntime().maxMemory() / 24);
        Size[] inputSize = new Size[1], exportSize = new Size[1];
        Bitmap bitmap = ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
            Size sourceSize = info.getSize();
            inputSize[0] = sourceSize;
            exportSize[0] = fit(sourceSize, 6400, exportPixels);
            Size size = preview ? fit(sourceSize, 1600, 1_600_000) : exportSize[0];
            decoder.setTargetSize(size.getWidth(), size.getHeight());
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        });
        return new Decoded(bitmap, inputSize[0], exportSize[0]);
    }

    private static Size fit(Size src, int edge, long pixels) {
        int w = src.getWidth(), h = src.getHeight();
        double scale = Math.min(1d, Math.min(
                edge / (double) Math.max(w, h), Math.sqrt(pixels / ((double) w * h))));
        return new Size(Math.max(1, (int) Math.floor(w * scale)),
                        Math.max(1, (int) Math.floor(h * scale)));
    }
}
