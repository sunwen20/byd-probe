package com.local.bydprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * 24 根频柱，两条数据源：
 * 1) Visualizer FFT（系统效果器，部分 ROM 不回调）；
 * 2) 自算：直接对自己写入的 PCM 求分段 RMS（不依赖任何系统权限，必定有数据）。
 */
public class VisualizerView extends View {
    private static final int BARS = 24;
    private byte[] fft;
    private float level = 0f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] smooth = new float[BARS];
    private final float[] pcmBars = new float[BARS];
    private int frames = 0;
    private int waveFrames = 0;
    private int peak = 0;
    private int wavePeak = 0;
    private int pcmFrames = 0;
    private int pcmPeak = 0;

    public VisualizerView(Context c) {
        super(c);
        setBackgroundColor(0xFF101418);
        textPaint.setColor(0xFF90CAF9);
        textPaint.setTextSize(28f);
    }

    /** Visualizer FFT 回调。 */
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

    /** 自算频谱：输入自己刚写入 AudioTrack 的 PCM。 */
    public void setPcm(short[] d, int n) {
        pcmFrames++;
        if (d == null || n <= 0) return;
        int p = 0;
        for (int i = 0; i < n; i++) {
            int a = Math.abs(d[i]);
            if (a > p) p = a;
        }
        if (p > pcmPeak) pcmPeak = p;
        int seg = Math.max(1, n / BARS);
        for (int b = 0; b < BARS; b++) {
            int from = b * seg;
            int to = Math.min(n, from + seg);
            double sum = 0;
            int c = 0;
            for (int i = from; i < to; i++) {
                sum += d[i] * (double) d[i];
                c++;
            }
            float rms = c == 0 ? 0f : (float) (Math.sqrt(sum / c) / Short.MAX_VALUE);
            float v = Math.min(1f, rms * (6f + b * 1.6f));
            pcmBars[b] = pcmBars[b] * 0.5f + v * 0.5f;
        }
        postInvalidate();
    }

    public String diag() {
        return "FFT帧=" + frames + " FFT峰=" + peak
                + " | 波形帧=" + waveFrames + " 峰=" + wavePeak
                + " | 自算帧=" + pcmFrames + " 峰=" + pcmPeak;
    }

    public boolean hasFft() {
        return frames > 0 && peak > 0;
    }

    public void resetDiag() {
        frames = 0;
        waveFrames = 0;
        peak = 0;
        wavePeak = 0;
        pcmFrames = 0;
        pcmPeak = 0;
        fft = null;
        for (int i = 0; i < BARS; i++) {
            pcmBars[i] = 0f;
            smooth[i] = 0f;
        }
        postInvalidate();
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
        float maxH = h * 0.68f;

        for (int i = 0; i < BARS; i++) {
            float target;
            if (pcmFrames > 0) {
                target = pcmBars[i];
            } else if (fft != null && fft.length > 2) {
                int idx = 1 + (int) (Math.pow(i / (double) BARS, 1.6) * (fft.length / 2 - 2));
                if (idx >= fft.length) idx = fft.length - 1;
                target = Math.abs((fft[idx] & 0xFF) - 128) / 127f;
            } else {
                target = level * (0.35f + 0.65f * (float) Math.abs(Math.sin(i * 0.7 + System.currentTimeMillis() / 120.0)));
            }
            smooth[i] = smooth[i] * 0.55f + target * 0.45f;
            float bh = Math.max(2f, smooth[i] * maxH);
            float x = gap + i * (bw + gap);
            float y = h - bh - 42f;
            paint.setShader(new LinearGradient(0, y, 0, h - 42f, 0xFF4FC3F7, 0xFF7E57C2, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(x, y, x + bw, h - 42f, bw * 0.35f, bw * 0.35f, paint);
        }
        paint.setShader(null);
        canvas.drawText(diag(), 24f, h - 12f, textPaint);
    }
}
