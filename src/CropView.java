package com.example.einktap;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Picks the part of an image that goes to the panel: the image pans and zooms under a
 * fixed viewport shaped like the panel; everything outside the viewport is dimmed.
 */
public final class CropView extends View {
    private final Matrix matrix = new Matrix();
    private final Paint sourcePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint resultPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint dim = new Paint();
    private final RectF viewport = new RectF();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector panDetector;

    private Bitmap bitmap;
    private Bitmap result; // the dithered viewport, shown until the next touch
    private int turn;      // temporary display rotation while the slider is dragged
    private int aspectWidth;
    private int aspectHeight;
    private boolean initialized; // the matrix holds a valid fit for the current bitmap
    private Runnable onUpdate;   // the viewport changed (size, aspect or image)

    public CropView(Context context) {
        super(context);
        dim.setColor(0xAA000000);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        matrix.postScale(detector.getScaleFactor(), detector.getScaleFactor(),
                                detector.getFocusX(), detector.getFocusY());
                        clamp();
                        invalidate();
                        return true;
                    }
                });
        panDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                matrix.postTranslate(-dx, -dy);
                clamp();
                invalidate();
                return true;
            }
        });
    }

    /** Shows the bitmap; zoom/pan is kept while the bitmap and panel aspect stay the same. */
    public void setBitmap(Bitmap bitmap, int aspectWidth, int aspectHeight) {
        if (bitmap != this.bitmap || aspectWidth != this.aspectWidth
                || aspectHeight != this.aspectHeight) {
            this.bitmap = bitmap;
            this.aspectWidth = aspectWidth;
            this.aspectHeight = aspectHeight;
            initialized = false;
        }
        layoutViewport();
        update();
    }

    /** Shows the dithered viewport instead of the source image (null: source again). */
    public void setResult(Bitmap result) {
        this.result = result;
        invalidate();
    }

    /** Color adjustment for the source; {@link #crop()} returns the adjusted pixels too. */
    public void setColorFilter(ColorFilter filter) {
        sourcePaint.setColorFilter(filter);
        invalidate();
    }

    /** Turns the drawing by degrees without touching the bitmap, for live slider feedback. */
    public void setTurn(int degrees) {
        turn = degrees;
        invalidate();
    }

    /** Runs after the viewport was re-laid out or the image changed. */
    public void setOnUpdate(Runnable onUpdate) {
        this.onUpdate = onUpdate;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        RectF old = new RectF(viewport);
        layoutViewport();
        if (initialized && !old.isEmpty()) {
            // keep the visible centre when the view just resizes (keyboard, tabs)
            matrix.postTranslate(viewport.centerX() - old.centerX(),
                    viewport.centerY() - old.centerY());
        }
        update();
    }

    /** Re-clamps after a viewport change, or fits the image the first time. */
    private void update() {
        if (initialized) {
            clamp(); // keep the current crop when the viewport just resizes
            invalidate();
        } else {
            reset();
        }
        if (onUpdate != null) {
            onUpdate.run();
        }
    }

    /** Centers the largest panel-shaped viewport that fits in the view. */
    private void layoutViewport() {
        int w = getWidth();
        int h = getHeight();
        if (bitmap == null || w == 0 || h == 0) {
            return;
        }
        float scale = Math.min((float) w / aspectWidth, (float) h / aspectHeight);
        float vw = aspectWidth * scale;
        float vh = aspectHeight * scale;
        viewport.set((w - vw) / 2, (h - vh) / 2, (w + vw) / 2, (h + vh) / 2);
    }

    /** Fits the image to cover the viewport, centered. */
    private void reset() {
        if (bitmap == null || viewport.isEmpty()) {
            return;
        }
        float scale = coverScale();
        matrix.setScale(scale, scale);
        matrix.postTranslate(viewport.centerX() - bitmap.getWidth() * scale / 2,
                viewport.centerY() - bitmap.getHeight() * scale / 2);
        initialized = true;
        clamp();
        invalidate();
    }

    /** The smallest scale that still covers the viewport. */
    private float coverScale() {
        return Math.max(viewport.width() / bitmap.getWidth(),
                viewport.height() / bitmap.getHeight());
    }

    /** The largest scale that still fits the whole image in the viewport. */
    private float containScale() {
        return Math.min(viewport.width() / bitmap.getWidth(),
                viewport.height() / bitmap.getHeight());
    }

    /** Keeps the image within the viewport: edges never show past it, and it can't shrink below fit. */
    private void clamp() {
        if (bitmap == null || viewport.isEmpty()) {
            return;
        }
        float minScale = containScale();
        float[] values = new float[9];
        matrix.getValues(values);
        float scale = values[Matrix.MSCALE_X];
        if (scale < minScale) {
            matrix.postScale(minScale / scale, minScale / scale,
                    viewport.centerX(), viewport.centerY());
            matrix.getValues(values);
        }
        float left = values[Matrix.MTRANS_X];
        float top = values[Matrix.MTRANS_Y];
        float width = bitmap.getWidth() * values[Matrix.MSCALE_X];
        float height = bitmap.getHeight() * values[Matrix.MSCALE_Y];
        matrix.postTranslate(
                offset(left, width, viewport.left, viewport.width()),
                offset(top, height, viewport.top, viewport.height()));
    }

    /** Pins an axis to the viewport when the image covers it, centers it otherwise. */
    private static float offset(float start, float size, float viewStart, float viewSize) {
        if (size >= viewSize) {
            if (start > viewStart) {
                return viewStart - start;
            }
            if (start + size < viewStart + viewSize) {
                return viewStart + viewSize - (start + size);
            }
            return 0;
        }
        return viewStart + (viewSize - size) / 2 - start;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bitmap == null) {
            return;
        }
        canvas.save();
        canvas.clipRect(viewport);
        canvas.drawColor(0xFFFFFFFF); // letterbox matches what gets sent
        if (turn != 0) {
            canvas.rotate(turn, viewport.centerX(), viewport.centerY());
        }
        if (result != null) {
            canvas.drawBitmap(result, null, viewport, resultPaint);
        } else {
            canvas.drawBitmap(bitmap, matrix, sourcePaint);
        }
        canvas.restore();
        canvas.drawRect(0, 0, getWidth(), viewport.top, dim);
        canvas.drawRect(0, viewport.bottom, getWidth(), getHeight(), dim);
        canvas.drawRect(0, viewport.top, viewport.left, viewport.bottom, dim);
        canvas.drawRect(viewport.right, viewport.top, getWidth(), viewport.bottom, dim);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        panDetector.onTouchEvent(event);
        return true;
    }

    /** Renders the viewport at panel resolution; letterboxed areas become white. */
    public Bitmap crop() {
        if (bitmap == null || viewport.isEmpty()) {
            return null;
        }
        Bitmap out = Bitmap.createBitmap(aspectWidth, aspectHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(0xFFFFFFFF);
        float scale = aspectWidth / viewport.width();
        canvas.scale(scale, scale);
        canvas.translate(-viewport.left, -viewport.top);
        canvas.drawBitmap(bitmap, matrix, sourcePaint);
        return out;
    }
}
