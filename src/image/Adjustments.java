package com.example.einktap.image;

import android.graphics.ColorMatrix;

/**
 * Color adjustments applied to the image before dithering.
 *
 * <p>Each value is -100..100; 0 leaves the image unchanged.
 */
public final class Adjustments {
    private Adjustments() {
    }

    /** Saturation, then contrast, then brightness, as one Android color matrix. */
    public static ColorMatrix matrix(int brightness, int contrast, int saturation) {
        ColorMatrix matrix = new ColorMatrix();

        ColorMatrix saturate = new ColorMatrix();
        saturate.setSaturation(1 + saturation / 100f);
        matrix.postConcat(saturate);

        // Contrast scales around mid-gray.
        float scale = 1 + contrast / 100f;
        float offset = 128 * (1 - scale);
        matrix.postConcat(new ColorMatrix(new float[]{
                scale, 0, 0, 0, offset,
                0, scale, 0, 0, offset,
                0, 0, scale, 0, offset,
                0, 0, 0, 1, 0
        }));

        float add = brightness * 2.55f;
        matrix.postConcat(new ColorMatrix(new float[]{
                1, 0, 0, 0, add,
                0, 1, 0, 0, add,
                0, 0, 1, 0, add,
                0, 0, 0, 1, 0
        }));
        return matrix;
    }
}
