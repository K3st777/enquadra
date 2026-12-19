package com.luiz.framed;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.TextureView;
import android.view.View;

import java.util.function.Supplier;

/**
 * Rastreamento da moldura projetado pelo Gemini (dev do projeto):
 * template matching piramidal ZNCC em Java puro, sem dependências.
 * Referência 120x160 retrato; coarse 30x40 com patch central de 40%,
 * busca ±30%; refinamento fino ±4px stride 2 + sub-pixel parabólico.
 * Confiança mínima 0.55; 3 misses seguidos perde o rastreamento.
 * Deadzone 0.0035; lerp exponencial via postOnAnimation; tick 150ms
 * em worker thread; getBitmap reutilizando buffer.
 */
public class SceneFrameTracker {

    public interface Callback {
        void onUpdate(RectF rectNormalizado);
        void onTrackingLost(String motivo);
    }

    private static final int REF_W = 120, REF_H = 160;
    private static final int COARSE_W = 30, COARSE_H = 40;
    private static final float MIN_CONFIDENCE = 0.55f;
    private static final int MAX_MISSES = 3;
    private static final float DEADZONE = 0.0035f;
    private static final long TICK_MS = 150;

    private final TextureView preview;
    private final View animView;
    private final Supplier<RectF> displayRectSupplier;
    private final Callback callback;

    private volatile boolean running;
    private volatile int generation;
    private Thread worker;

    private float[] refGray;          // 120x160
    private RectF initialRect;        // retângulo do Gemini (normalizado)
    private final RectF targetRect = new RectF();
    private final RectF displayedRect = new RectF();
    private volatile boolean animating;

    // Buffers reutilizados
    private Bitmap reuseFull;
    private final Bitmap scaled = Bitmap.createBitmap(REF_W, REF_H, Bitmap.Config.ARGB_8888);
    private final Canvas scaledCanvas = new Canvas(scaled);
    private final int[] pixels = new int[REF_W * REF_H];

    public SceneFrameTracker(TextureView preview, View animView,
                             Supplier<RectF> displayRectSupplier, Callback callback) {
        this.preview = preview;
        this.animView = animView;
        this.displayRectSupplier = displayRectSupplier;
        this.callback = callback;
    }

    /** snapshot: frame capturado no clique do Scan (antes da rede). rect: moldura do Gemini. */
    public synchronized void start(Bitmap snapshot, RectF rect) {
        stopInternal();
        if (snapshot == null || rect == null) return;
        refGray = toGray(snapshot);
        initialRect = new RectF(rect);
        targetRect.set(rect);
        displayedRect.set(rect);
        running = true;
        final int gen = ++generation;
        worker = new Thread(() -> loop(gen), "frame-tracker");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        stopInternal();
    }

    private void stopInternal() {
        running = false;
        generation++;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    private void loop(int gen) {
        int misses = 0;
        while (running && gen == generation) {
            long t0 = System.currentTimeMillis();
            try {
                float[] cur = captureCurrentGray();
                if (cur != null && refGray != null) {
                    float[] result = match(refGray, cur); // dx, dy em px da referência, confiança
                    float conf = result[2];
                    if (conf >= MIN_CONFIDENCE) {
                        misses = 0;
                        float dxN = result[0] / REF_W;
                        float dyN = result[1] / REF_H;
                        // Cena deslocou (dx,dy) no frame => moldura acompanha a cena.
                        float nx = initialRect.left + dxN;
                        float ny = initialRect.top + dyN;
                        synchronized (targetRect) {
                            if (Math.abs(nx - targetRect.left) > DEADZONE
                                    || Math.abs(ny - targetRect.top) > DEADZONE) {
                                targetRect.offsetTo(nx, ny);
                                kickAnimation(gen);
                            }
                        }
                    } else if (++misses >= MAX_MISSES) {
                        running = false;
                        animView.post(() -> {
                            if (gen == generation)
                                callback.onTrackingLost("Perdi a cena de vista. Toque em Scan de novo.");
                        });
                        return;
                    }
                }
            } catch (Exception ignored) {
                // Frame indisponível neste tick; tenta no próximo.
            }
            long elapsed = System.currentTimeMillis() - t0;
            try {
                Thread.sleep(Math.max(10, TICK_MS - elapsed));
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    // Lerp exponencial na UI thread, sincronizado com o vsync via postOnAnimation.
    private void kickAnimation(int gen) {
        if (animating) return;
        animating = true;
        animView.postOnAnimation(new Runnable() {
            @Override public void run() {
                if (gen != generation) { animating = false; return; }
                float dx, dy;
                synchronized (targetRect) {
                    dx = targetRect.left - displayedRect.left;
                    dy = targetRect.top - displayedRect.top;
                }
                displayedRect.offset(dx * 0.22f, dy * 0.22f);
                callback.onUpdate(new RectF(displayedRect));
                if (Math.abs(dx) > 0.0005f || Math.abs(dy) > 0.0005f) {
                    animView.postOnAnimation(this);
                } else {
                    animating = false;
                }
            }
        });
    }

    private float[] captureCurrentGray() {
        int vw = preview.getWidth(), vh = preview.getHeight();
        if (vw == 0 || vh == 0 || !preview.isAvailable()) return null;
        if (reuseFull == null || reuseFull.getWidth() != vw || reuseFull.getHeight() != vh) {
            if (reuseFull != null) reuseFull.recycle();
            reuseFull = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        }
        Bitmap full = preview.getBitmap(reuseFull);
        if (full == null) return null;
        RectF r = displayRectSupplier.get();
        if (r == null || r.isEmpty()) r = new RectF(0, 0, vw, vh);
        Rect src = new Rect(
                Math.max(0, Math.round(r.left)), Math.max(0, Math.round(r.top)),
                Math.min(vw, Math.round(r.right)), Math.min(vh, Math.round(r.bottom)));
        if (src.width() <= 0 || src.height() <= 0) return null;
        scaledCanvas.drawBitmap(full, src, new Rect(0, 0, REF_W, REF_H), null);
        return bitmapToGray(scaled);
    }

    private float[] toGray(Bitmap bmp) {
        Bitmap s = Bitmap.createScaledBitmap(bmp, REF_W, REF_H, true);
        float[] g = bitmapToGray(s);
        if (s != bmp) s.recycle();
        return g;
    }

    private float[] bitmapToGray(Bitmap bmp) {
        bmp.getPixels(pixels, 0, REF_W, 0, 0, REF_W, REF_H);
        float[] g = new float[REF_W * REF_H];
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            g[i] = 0.299f * ((p >> 16) & 0xFF) + 0.587f * ((p >> 8) & 0xFF) + 0.114f * (p & 0xFF);
        }
        return g;
    }

    /**
     * Template matching piramidal ZNCC.
     * Retorna {dx, dy, confiança} com dx/dy em pixels da referência 120x160.
     */
    static float[] match(float[] ref, float[] cur) {
        // Patch central de 40% da referência.
        int patchX = (int) (REF_W * 0.30f), patchY = (int) (REF_H * 0.30f);
        int patchW = (int) (REF_W * 0.40f), patchH = (int) (REF_H * 0.40f);

        // Nível coarse 30x40 (fator 4), busca ±30%.
        float[] refC = downscale4(ref), curC = downscale4(cur);
        int cPatchX = patchX / 4, cPatchY = patchY / 4;
        int cPatchW = patchW / 4, cPatchH = patchH / 4;
        int searchX = Math.round(COARSE_W * 0.30f), searchY = Math.round(COARSE_H * 0.30f);
        float bestConf = -2f;
        int bestDx = 0, bestDy = 0;
        for (int dy = -searchY; dy <= searchY; dy++) {
            for (int dx = -searchX; dx <= searchX; dx++) {
                float c = zncc(refC, COARSE_W, cPatchX, cPatchY, cPatchW, cPatchH,
                        curC, cPatchX + dx, cPatchY + dy);
                if (c > bestConf) { bestConf = c; bestDx = dx; bestDy = dy; }
            }
        }

        // Refinamento fino ±4px, stride 2, em torno do coarse x4.
        int centerDx = bestDx * 4, centerDy = bestDy * 4;
        bestConf = -2f;
        int fineDx = centerDx, fineDy = centerDy;
        for (int dy = centerDy - 4; dy <= centerDy + 4; dy += 2) {
            for (int dx = centerDx - 4; dx <= centerDx + 4; dx += 2) {
                float c = zncc(ref, REF_W, patchX, patchY, patchW, patchH,
                        cur, patchX + dx, patchY + dy);
                if (c > bestConf) { bestConf = c; fineDx = dx; fineDy = dy; }
            }
        }

        // Sub-pixel parabólico usando vizinhos a ±2px (stride do refinamento).
        float subX = parabolic(
                zncc(ref, REF_W, patchX, patchY, patchW, patchH, cur, patchX + fineDx - 2, patchY + fineDy),
                bestConf,
                zncc(ref, REF_W, patchX, patchY, patchW, patchH, cur, patchX + fineDx + 2, patchY + fineDy));
        float subY = parabolic(
                zncc(ref, REF_W, patchX, patchY, patchW, patchH, cur, patchX + fineDx, patchY + fineDy - 2),
                bestConf,
                zncc(ref, REF_W, patchX, patchY, patchW, patchH, cur, patchX + fineDx, patchY + fineDy + 2));

        return new float[]{fineDx + subX * 2f, fineDy + subY * 2f, bestConf};
    }

    private static float parabolic(float left, float center, float right) {
        float denom = left - 2f * center + right;
        if (denom >= -1e-6f) return 0f;
        float offset = 0.5f * (left - right) / denom;
        return Math.max(-1f, Math.min(1f, offset));
    }

    private static float[] downscale4(float[] src) {
        float[] out = new float[COARSE_W * COARSE_H];
        for (int y = 0; y < COARSE_H; y++)
            for (int x = 0; x < COARSE_W; x++) {
                float sum = 0;
                for (int j = 0; j < 4; j++)
                    for (int i = 0; i < 4; i++)
                        sum += src[(y * 4 + j) * REF_W + (x * 4 + i)];
                out[y * COARSE_W + x] = sum / 16f;
            }
        return out;
    }

    /** ZNCC do patch de ref em (px,py) contra cur em (cx,cy). Fora dos limites => -2. */
    private static float zncc(float[] ref, int refW, int px, int py, int pw, int ph,
                              float[] cur, int cx, int cy) {
        int curH = cur.length / refW;
        if (cx < 0 || cy < 0 || cx + pw > refW || cy + ph > curH) return -2f;
        double sumR = 0, sumC = 0;
        int n = pw * ph;
        for (int y = 0; y < ph; y++)
            for (int x = 0; x < pw; x++) {
                sumR += ref[(py + y) * refW + (px + x)];
                sumC += cur[(cy + y) * refW + (cx + x)];
            }
        double meanR = sumR / n, meanC = sumC / n;
        double num = 0, denR = 0, denC = 0;
        for (int y = 0; y < ph; y++)
            for (int x = 0; x < pw; x++) {
                double dr = ref[(py + y) * refW + (px + x)] - meanR;
                double dc = cur[(cy + y) * refW + (cx + x)] - meanC;
                num += dr * dc;
                denR += dr * dr;
                denC += dc * dc;
            }
        double den = Math.sqrt(denR * denC);
        if (den < 1e-6) return -2f;
        return (float) (num / den);
    }
}
