package com.willpaulsmith.iso226loudness;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** The loudness curve (red), the vinyl tone (blue) and the vocal presence (green), 20 Hz - 20 kHz, as the Windows program draws them. */
public class GraphView extends View {
    private Dsp.Params params = new Dsp.Params();
    private boolean active = true;
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG), zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint red = new Paint(Paint.ANTI_ALIAS_FLAG), blue = new Paint(Paint.ANTI_ALIAS_FLAG), green = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        green.setStyle(Paint.Style.STROKE);
        green.setStrokeWidth(blue.getStrokeWidth());
        green.setAntiAlias(true);
        green.setColor(Color.rgb(46, 160, 90));
        text.setColor(textColor);
        text.setTextSize(11 * dp);
    }

    void set(Dsp.Params p, boolean on) {
        params = p;
        active = on;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, (int) (width * 0.55f));
    }

    @Override
    protected void onDraw(Canvas c) {
        final int N = 160;
        double[] t = Dsp.targetGains(params);
        double[] f = new double[N], lo = new double[N], vi = new double[N], vo = new double[N];
        double ymin = -5, ymax = 5;
        for (int i = 0; i < N; ++i) {
            f[i] = 20.0 * Math.pow(1000.0, i / (N - 1.0));
            lo[i] = active ? Dsp.loudnessDb(t, params.trebleMode, params.limit, f[i]) : 0;
            vi[i] = params.vinyl ? Dsp.vinylDb(params.vinylAmount, f[i]) : 0;
            vo[i] = params.vocal ? Dsp.vocalDb(params.vocalAmount, f[i]) : 0;
            if (params.vocal) { ymin = Math.min(ymin, vo[i]); ymax = Math.max(ymax, vo[i]); }
            ymin = Math.min(ymin, lo[i]);
            ymax = Math.max(ymax, lo[i]);
            if (params.vinyl && f[i] >= 25) { ymin = Math.min(ymin, vi[i]); ymax = Math.max(ymax, vi[i]); }
        }
        ymin -= 2;
        ymax += 2;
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
            String s = fr >= 1000 ? ((int) (fr / 1000)) + "k" : String.valueOf((int) fr);
            c.drawText(s, x, H - B + 14 * dp, text);
        }
        int step = (ymax - ymin) < 40 ? 5 : 10;
        text.setTextAlign(Paint.Align.RIGHT);
        for (int d = (int) Math.ceil(ymin / step) * step; d <= ymax; d += step) {
            float y = (float) Y.applyAsDouble(d);
            c.drawLine(L, y, W - R, y, d == 0 ? zero : grid);
            c.drawText(String.valueOf(d), L - 5 * dp, y + 4 * dp, text);
        }
        Path pl = new Path(), pv = new Path(), po = new Path();
        for (int i = 0; i < N; ++i) {
            float x = (float) X.applyAsDouble(f[i]);
            float yl = (float) Y.applyAsDouble(lo[i]), yv = (float) Y.applyAsDouble(Math.max(vi[i], ymin));
            float yo = (float) Y.applyAsDouble(vo[i]);
            if (i == 0) { pl.moveTo(x, yl); pv.moveTo(x, yv); po.moveTo(x, yo); } else { pl.lineTo(x, yl); pv.lineTo(x, yv); po.lineTo(x, yo); }
        }
        if (params.vinyl) c.drawPath(pv, blue);
        if (params.vocal) c.drawPath(po, green);
        c.drawPath(pl, red);

        text.setTextAlign(Paint.Align.LEFT);
        float lx = L + 8 * dp, ly = T + 12 * dp;
        c.drawLine(lx, ly - 4 * dp, lx + 16 * dp, ly - 4 * dp, red);
        c.drawText("Loudness", lx + 22 * dp, ly, text);
        if (params.vinyl) {
            ly += 15 * dp;
            c.drawLine(lx, ly - 4 * dp, lx + 16 * dp, ly - 4 * dp, blue);
            c.drawText("Vinyl tone", lx + 22 * dp, ly, text);
        }
        if (params.vocal) {
            ly += 15 * dp;
            c.drawLine(lx, ly - 4 * dp, lx + 16 * dp, ly - 4 * dp, green);
            c.drawText("Vocals", lx + 22 * dp, ly, text);
        }
    }
}
