package com.willpaulsmith.iso226player;

import com.willpaulsmith.hpvirt.Native;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** The tone controls' response, 20 Hz - 20 kHz: loudness + bass (red) and the Vinyl tone (blue, dashed). */
public class GraphView extends View {
    private static final int N = 160;
    private final double[] f = new double[N], tone = new double[N], vin = new double[N];
    private boolean haveVinyl = false, loudOn = false;
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG), zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint red = new Paint(Paint.ANTI_ALIAS_FLAG), blue = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    public GraphView(Context c, int textColor) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        grid.setColor(Color.argb(60, 128, 128, 128));
        grid.setStrokeWidth(1 * dp);
        zero.setColor(Color.argb(160, 128, 128, 128));
        zero.setStrokeWidth(1 * dp);
        red.setColor(Color.rgb(192, 57, 43));
        red.setStyle(Paint.Style.STROKE);
        red.setStrokeWidth(2.5f * dp);
        blue.set(red);
        blue.setColor(Color.rgb(52, 120, 200));
        blue.setStrokeWidth(2f * dp);
        blue.setPathEffect(new DashPathEffect(new float[] {6 * dp, 3 * dp}, 0));
        text.setColor(textColor);
        text.setTextSize(11 * dp);
    }

    /** Recompute from the settings (volume: the phone's volume in dB, for Follow the volume). */
    void update(int[] loud, int bassDb, float volumeDb) {
        loudOn = loud[0] != 0;
        double[] g = new double[N];
        int got = Native.loudnessCurve(loud, volumeDb, 0, f, g);
        for (int i = 0; i < N; ++i) {
            if (got != N) f[i] = 20.0 * Math.pow(1000.0, i / (N - 1.0));
            tone[i] = (loudOn && got == N ? g[i] : 0) + Native.bassDb(bassDb, f[i]);
        }
        haveVinyl = loud[9] != 0 && Native.loudnessCurve(loud, volumeDb, 1, new double[N], vin) == N;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, (int) (width * 0.5f));
    }

    @Override
    protected void onDraw(Canvas c) {
        double ymin = -5, ymax = 5;
        for (int i = 0; i < N; ++i) {
            ymin = Math.min(ymin, tone[i]); ymax = Math.max(ymax, tone[i]);
            if (haveVinyl && f[i] >= 25) { ymin = Math.min(ymin, vin[i]); ymax = Math.max(ymax, vin[i]); }
        }
        ymin -= 2; ymax += 2;
        final float L = 34 * dp, R = 8 * dp, T = 8 * dp, B = 20 * dp;
        final float W = getWidth(), H = getHeight();
        final double y0 = ymin, y1 = ymax;
        java.util.function.DoubleUnaryOperator X = fr -> L + (Math.log10(fr) - Math.log10(20)) / 3.0 * (W - L - R);
        java.util.function.DoubleUnaryOperator Y = d -> T + (y1 - d) / (y1 - y0) * (H - T - B);
        double[] ticks = {20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};
        text.setTextAlign(Paint.Align.CENTER);
        for (double fr : ticks) {
            float x = (float) X.applyAsDouble(fr);
            c.drawLine(x, T, x, H - B, grid);
            c.drawText(fr >= 1000 ? ((int) (fr / 1000)) + "k" : String.valueOf((int) fr), x, H - B + 14 * dp, text);
        }
        int step = (ymax - ymin) < 40 ? 5 : 10;
        text.setTextAlign(Paint.Align.RIGHT);
        for (int d = (int) Math.ceil(ymin / step) * step; d <= ymax; d += step) {
            float y = (float) Y.applyAsDouble(d);
            c.drawLine(L, y, W - R, y, d == 0 ? zero : grid);
            c.drawText(String.valueOf(d), L - 5 * dp, y + 4 * dp, text);
        }
        Path pt = new Path(), pv = new Path();
        for (int i = 0; i < N; ++i) {
            float x = (float) X.applyAsDouble(f[i]);
            float yt = (float) Y.applyAsDouble(tone[i]), yv = (float) Y.applyAsDouble(Math.max(vin[i], ymin));
            if (i == 0) { pt.moveTo(x, yt); pv.moveTo(x, yv); } else { pt.lineTo(x, yt); pv.lineTo(x, yv); }
        }
        if (haveVinyl) c.drawPath(pv, blue);
        c.drawPath(pt, red);
        text.setTextAlign(Paint.Align.LEFT);
        float lx = L + 8 * dp, ly = T + 12 * dp;
        c.drawLine(lx, ly - 4 * dp, lx + 16 * dp, ly - 4 * dp, red);
        c.drawText(loudOn ? "Loudness + bass (dB)" : "Bass (dB)", lx + 22 * dp, ly, text);
        if (haveVinyl) {
            ly += 15 * dp;
            c.drawLine(lx, ly - 4 * dp, lx + 16 * dp, ly - 4 * dp, blue);
            c.drawText("Vinyl tone", lx + 22 * dp, ly, text);
        }
    }
}
