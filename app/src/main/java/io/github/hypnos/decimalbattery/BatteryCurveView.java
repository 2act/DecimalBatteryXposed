package io.github.hypnos.decimalbattery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Dependency-free recent decimal-battery curve used by the MIUIX-inspired dashboard. */
public final class BatteryCurveView extends View {
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private List<DiagnosticStore.Sample> samples = Collections.emptyList();
    private boolean dark;

    public BatteryCurveView(Context context) {
        this(context, null);
    }

    public BatteryCurveView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.6f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(density);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11,
                getResources().getDisplayMetrics()));
        setMinimumHeight((int) (190 * density));
        updateColors();
    }

    public void setSamples(List<DiagnosticStore.Sample> newSamples) {
        if (newSamples == null || newSamples.isEmpty()) {
            samples = Collections.emptyList();
        } else {
            long cutoff = System.currentTimeMillis() - 2L * 60L * 60L * 1000L;
            ArrayList<DiagnosticStore.Sample> filtered = new ArrayList<>();
            for (DiagnosticStore.Sample sample : newSamples) {
                if (sample.timestamp >= cutoff) filtered.add(sample);
            }
            samples = filtered;
        }
        invalidate();
    }

    public void setDark(boolean darkMode) {
        dark = darkMode;
        updateColors();
        invalidate();
    }

    private void updateColors() {
        int accent = Color.rgb(52, 130, 255);
        linePaint.setColor(accent);
        fillPaint.setColor(Color.argb(dark ? 45 : 32, 52, 130, 255));
        gridPaint.setColor(dark ? Color.argb(36, 255, 255, 255)
                : Color.argb(28, 0, 0, 0));
        textPaint.setColor(dark ? Color.rgb(160, 160, 168) : Color.rgb(125, 125, 132));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float density = getResources().getDisplayMetrics().density;
        RectF area = new RectF(42 * density, 14 * density,
                getWidth() - 12 * density, getHeight() - 30 * density);

        for (int i = 0; i <= 3; i++) {
            float y = area.top + area.height() * i / 3f;
            canvas.drawLine(area.left, y, area.right, y, gridPaint);
        }

        if (samples.size() < 2) {
            String text = "正在收集数据，约 20 秒后生成曲线";
            float x = (getWidth() - textPaint.measureText(text)) / 2f;
            canvas.drawText(text, Math.max(12 * density, x), area.centerY(), textPaint);
            return;
        }

        long minTime = samples.get(0).timestamp;
        long maxTime = samples.get(samples.size() - 1).timestamp;
        if (maxTime <= minTime) maxTime = minTime + 1;
        double minValue = Double.MAX_VALUE;
        double maxValue = -Double.MAX_VALUE;
        for (DiagnosticStore.Sample sample : samples) {
            minValue = Math.min(minValue, sample.estimated);
            maxValue = Math.max(maxValue, sample.estimated);
        }
        double padding = Math.max(0.15, (maxValue - minValue) * 0.25);
        minValue = Math.max(0.0, minValue - padding);
        maxValue = Math.min(100.0, maxValue + padding);
        if (maxValue - minValue < 0.2) maxValue = minValue + 0.2;

        linePath.reset();
        fillPath.reset();
        for (int i = 0; i < samples.size(); i++) {
            DiagnosticStore.Sample sample = samples.get(i);
            float x = area.left + area.width()
                    * (sample.timestamp - minTime) / (float) (maxTime - minTime);
            float y = area.bottom - area.height()
                    * (float) ((sample.estimated - minValue) / (maxValue - minValue));
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, area.bottom);
                fillPath.lineTo(x, y);
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
        }
        fillPath.lineTo(area.right, area.bottom);
        fillPath.close();
        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);

        canvas.drawText(String.format(Locale.getDefault(), "%.1f%%", maxValue),
                2 * density, area.top + 4 * density, textPaint);
        canvas.drawText(String.format(Locale.getDefault(), "%.1f%%", minValue),
                2 * density, area.bottom, textPaint);
        canvas.drawText("最近 2 小时", area.left, getHeight() - 8 * density, textPaint);
        String count = samples.size() + " 个采样点";
        canvas.drawText(count, area.right - textPaint.measureText(count),
                getHeight() - 8 * density, textPaint);
    }
}
