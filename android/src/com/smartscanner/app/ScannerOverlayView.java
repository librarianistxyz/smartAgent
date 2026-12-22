package com.smartscanner.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

public class ScannerOverlayView extends View {
    private final Paint dimPaint = new Paint();
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();
    private float scanProgress = 0f;
    private float scanDir = 1f;
    private boolean flashOk = false;
    private long flashUntil = 0L;

    public ScannerOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dimPaint.setColor(Color.parseColor("#660B0F19"));
        cornerPaint.setColor(Color.parseColor("#22D3EE"));
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(7f);
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);

        linePaint.setColor(Color.parseColor("#AA22D3EE"));
        linePaint.setStrokeWidth(4f);
    }

    public void triggerSuccessFlash() {
        flashOk = true;
        flashUntil = System.currentTimeMillis() + 500;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float boxSize = Math.min(w, h) * 0.66f;
        float left = (w - boxSize) / 2f;
        float top = (h - boxSize) * 0.38f;
        float right = left + boxSize;
        float bottom = top + boxSize;
        frame.set(left, top, right, bottom);

        // Semi-transparent mask around viewfinder
        canvas.drawRect(0, 0, w, top, dimPaint);
        canvas.drawRect(0, bottom, w, h, dimPaint);
        canvas.drawRect(0, top, left, bottom, dimPaint);
        canvas.drawRect(right, top, w, bottom, dimPaint);

        if (flashOk && System.currentTimeMillis() < flashUntil) {
            cornerPaint.setColor(Color.parseColor("#10B981"));
        } else {
            flashOk = false;
            cornerPaint.setColor(Color.parseColor("#22D3EE"));
        }

        float c = boxSize * 0.14f;
        // Top-left
        canvas.drawLine(left, top + c, left, top, cornerPaint);
        canvas.drawLine(left, top, left + c, top, cornerPaint);
        // Top-right
        canvas.drawLine(right - c, top, right, top, cornerPaint);
        canvas.drawLine(right, top, right, top + c, cornerPaint);
        // Bottom-left
        canvas.drawLine(left, bottom - c, left, bottom, cornerPaint);
        canvas.drawLine(left, bottom, left + c, bottom, cornerPaint);
        // Bottom-right
        canvas.drawLine(right - c, bottom, right, bottom, cornerPaint);
        canvas.drawLine(right, bottom - c, right, bottom, cornerPaint);

        // Scanning laser line
        scanProgress += 0.014f * scanDir;
        if (scanProgress >= 1f) {
            scanProgress = 1f;
            scanDir = -1f;
        } else if (scanProgress <= 0f) {
            scanProgress = 0f;
            scanDir = 1f;
        }
        float lineY = top + 12f + (boxSize - 24f) * scanProgress;
        canvas.drawLine(left + 16f, lineY, right - 16f, lineY, linePaint);

        postInvalidateDelayed(24);
    }
}
