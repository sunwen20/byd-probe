package com.local.bydprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * 24 根频谱柱 + 自诊断：帧数与峰值。
 * 峰值=0 且帧数>0 说明“有回调但数据是静音”；帧数=0 说明回调根本没触发。
 */
public class VisualizerView extends View {
    private static final int BARS = 24;
    private byte[] fft;
    private float level = 0f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] smooth = new float[BARS];
    private int frames = 0;
    private int waveFrames = 0;
    private int peak = 0;
    private int wavePeak = 0;

    public VisualizerView(Context c) {
        super(c);
        setBackgroundColor(0xFF101418);
        textPaint.setColor(0xFF90CAF9);
        textPaint.setTextSize(28f);
    }

    public void setFft(byte[] data) {
        this.fft = data;
        frames++;
        int p = 0;
        if (data != null) {
            for (byte b : data) {
                int d = Math.abs((b & 0xFF) - 128);
                if (d > p) p = d;
            }
        }
        if (p > peak) peak = p;
        postInvalidate();
    }

    public void setWave(byte[] data) {
        waveFrames++;
        if (data != null) {
            for (byte b : data) {
                int d = Math.abs((b & 0xFF) - 128);
                if (d > wavePeak) wavePeak = d;
            }
        }
    }

    public String diag() {
        return "FFT帧=" + frames + " FFT峰值=" + peak + " | 波形帧=" + waveFrames + " 波形峰值=" + wavePeak;
    }

    public void resetDiag() {
        frames = 0;
        waveFrames = 0;
        peak = 0;
        wavePeak = 0;
    }

    public void setLevel(float v) {
        this.level = Math.max(0f, Math.min(1f, v));
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float gap = w * 0.008f;
        float bw = (w - gap * (BARS + 1)) / BARS;
        float maxH = h * 0.72f;

        for (int i = 0; i < BARS; i++) {
            float target;
            if (fft != null && fft.length > 2) {
                int idx = 1 + (int) Math.pow(i / (double) BARS, 1.6) * (fft.length / 2 - 2);
                if (idx >= fft.length) idx = fft.length - 1;
                int v = fft[idx] & 0xFF;
                target = Math.abs(v - 128) / 127f;
            } else {
                target = level * (0.35f + 0.65f * (float) Math.abs(Math.sin(i * 0.7 + System.currentTimeMillis() / 120.0)));
            }
            smooth[i] = smooth[i] * 0.55f + target * 0.45f;
            float bh = Math.max(2f, smooth[i] * maxH);
            float x = gap + i * (bw + gap);
            float y = h - bh - 40f;
            paint.setShader(new LinearGradient(0, y, 0, h - 40f, 0xFF4FC3F7, 0xFF7E57C2, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(x, y, x + bw, h - 40f, bw * 0.35f, bw * 0.35f, paint);
        }
        paint.setShader(null);
        canvas.drawText(diag(), 24f, h - 12f, textPaint);
    }
}
