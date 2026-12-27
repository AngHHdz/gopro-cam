package mx.angel.gopro;

import android.graphics.Bitmap;

/**
 * Conservative output guard for faithful photo restoration.
 * It limits extreme per-channel deviations and caps the average luma shift
 * relative to the untouched source. It does not perform sharpening or invent detail.
 */
final class ImageQualityGuard {
    private ImageQualityGuard() {}

    static void apply(Bitmap originalBitmap, Bitmap enhancedBitmap, int strengthPercent,
                      int[] originalPixels, int[] enhancedPixels) {
        if (originalBitmap == null || enhancedBitmap == null ||
                originalBitmap.getWidth() != enhancedBitmap.getWidth() ||
                originalBitmap.getHeight() != enhancedBitmap.getHeight()) return;

        final int width = originalBitmap.getWidth();
        final int height = originalBitmap.getHeight();
        final int count = width * height;
        if (originalPixels.length < count || enhancedPixels.length < count) return;

        originalBitmap.getPixels(originalPixels, 0, width, 0, 0, width, height);
        enhancedBitmap.getPixels(enhancedPixels, 0, width, 0, 0, width, height);

        // First pass: estimate mean absolute luma change using a deterministic sample.
        long deltaSum = 0L;
        long samples = 0L;
        final int stride = Math.max(1, Math.min(width, height) / 900);
        for (int y = 0; y < height; y += stride) {
            int row = y * width;
            for (int x = 0; x < width; x += stride) {
                int i = row + x;
                int a = originalPixels[i], b = enhancedPixels[i];
                int ya = luma(a), yb = luma(b);
                deltaSum += Math.abs(ya - yb);
                samples++;
            }
        }
        if (samples == 0) return;

        // A stronger slider permits a little more change, but remains conservative.
        final float measuredMean = deltaSum / (float)samples;
        final float allowedMean = 7.5f + Math.max(0, Math.min(100, strengthPercent)) * 0.12f;
        final float blend = measuredMean > allowedMean
                ? Math.max(0.35f, Math.min(1f, allowedMean / measuredMean))
                : 1f;

        // Second pass: blend toward source only when the global change is excessive;
        // independently cap extreme channel excursions that are likely artifacts.
        final int maxChannelDelta = 72;
        for (int i = 0; i < count; i++) {
            int a = originalPixels[i], b = enhancedPixels[i];
            int aa = (a >>> 24) & 255;
            int r = boundedBlend((a >>> 16) & 255, (b >>> 16) & 255, blend, maxChannelDelta);
            int g = boundedBlend((a >>> 8) & 255, (b >>> 8) & 255, blend, maxChannelDelta);
            int bl = boundedBlend(a & 255, b & 255, blend, maxChannelDelta);
            enhancedPixels[i] = (aa << 24) | (r << 16) | (g << 8) | bl;
        }
        enhancedBitmap.setPixels(enhancedPixels, 0, width, 0, 0, width, height);
    }

    private static int boundedBlend(int source, int output, float blend, int limit) {
        int delta = output - source;
        delta = Math.max(-limit, Math.min(limit, delta));
        return Math.max(0, Math.min(255, Math.round(source + delta * blend)));
    }

    private static int luma(int color) {
        return Math.round(0.2126f * ((color >>> 16) & 255)
                + 0.7152f * ((color >>> 8) & 255)
                + 0.0722f * (color & 255));
    }
}
