package com.local.bydprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * 24 根频谱柱。数据来源二选一：
 *  - Visualizer 的 FFT 字节（本 App 音频会话）
 *  - 麦克风兜底的电平（0..1）
 */
public class VisualizerView extends View {
    private static final int BARS = 24;
    private byte[] fft;
    private float level = 0f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] smooth = new float[BARS];

    public VisualizerView(Context c) {
        super(c);
        setBackgroundColor(0xFF101418);
    }

    public void setFft(byte[] data) {
        this.fft = data;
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
        float maxH = h * 0.82f;

        for (int i = 0; i < BARS; i++) {
            float target;
            if (fft != null && fft.length > 2) {
                // 跳过 DC(0) 与 Nyquist，取对数感的前半段
                int idx = 1 + (int) Math.pow(i / (double) BARS, 1.6) * (fft.length / 2 - 2);
                if (idx >= fft.length) idx = fft.length - 1;
                int v = fft[idx] & 0xFF;
                target = v / 128f;
            } else {
                // 麦克风电平：用衰减的随机/平滑包络，仅作有无声音的指示
                target = level * (0.35f + 0.65f * (float) Math.abs(Math.sin(i * 0.7 + System.currentTimeMillis() / 120.0)));
            }
            smooth[i] = smooth[i] * 0.55f + target * 0.45f;
            float bh = Math.max(2f, smooth[i] * maxH);
            float x = gap + i * (bw + gap);
            float y = h - bh;
            paint.setShader(new LinearGradient(0, y, 0, h, 0xFF4FC3F7, 0xFF7E57C2, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(x, y, x + bw, h, bw * 0.35f, bw * 0.35f, paint);
        }
        paint.setShader(null);
    }
}
