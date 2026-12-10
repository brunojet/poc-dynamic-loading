package com.poc.dynload;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Superfície que roda o loop do Doom e desenha o framebuffer.
 * Controles de toque mínimos (demo) desenhados por cima.
 *
 * Nada aqui depende de "de onde veio a .so" nem "de onde veio o WAD" —
 * por isso ele é reaproveitado tal e qual nas fases 2 e 3.
 */
public class DoomView extends SurfaceView implements SurfaceHolder.Callback, Runnable {

    private Thread thread;
    private volatile boolean running;
    private boolean inited;

    private Bitmap frame;
    private ByteBuffer fb;
    private final Rect src = new Rect(0, 0, DoomNative.RESX, DoomNative.RESY);
    private final Rect dst = new Rect();
    private final Paint paint = new Paint();

    public DoomView(Context c) {
        super(c);
        getHolder().addCallback(this);
        setFocusable(true);
        paint.setFilterBitmap(false); // pixelzão fiel ao original
        Arrays.fill(pointerKey, -1);
    }

    // ---------------- ciclo de vida da surface ----------------

    @Override public void surfaceCreated(SurfaceHolder h) {
        running = true;
        thread = new Thread(this, "doom-loop");
        thread.start();
    }

    @Override public void surfaceChanged(SurfaceHolder h, int fmt, int w, int ht) {
        computeDst(w, ht);
        layoutControls(w, ht);
    }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        running = false;
        if (thread != null) {
            try { thread.join(); } catch (InterruptedException ignored) {}
            thread = null;
        }
    }

    // ---------------- WAD ----------------

    private String prepareWad() throws Exception {
        File out = new File(getContext().getFilesDir(), "doom1.wad");
        if (!out.exists()) {
            try (InputStream in = getContext().getAssets().open("doom1.wad");
                 OutputStream os = new FileOutputStream(out)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) os.write(b, 0, n);
            }
        }
        return out.getAbsolutePath();
    }

    // ---------------- loop ----------------

    @Override public void run() {
        try {
            if (!inited) {
                String wad = prepareWad();
                String work = getContext().getFilesDir().getAbsolutePath();
                DoomNative.nativeInit(wad, work);
                frame = Bitmap.createBitmap(DoomNative.RESX, DoomNative.RESY, Bitmap.Config.ARGB_8888);
                fb = DoomNative.nativeGetFrameBuffer();
                inited = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            return;
        }

        while (running) {
            DoomNative.nativeTick(); // o doomgeneric faz o pacing (35 fps) via DG_SleepMs
            if (fb != null) {
                fb.rewind();
                frame.copyPixelsFromBuffer(fb);
            }
            Canvas cv = getHolder().lockCanvas();
            if (cv != null) {
                cv.drawColor(Color.BLACK);
                cv.drawBitmap(frame, src, dst, paint);
                drawControls(cv);
                getHolder().unlockCanvasAndPost(cv);
            }
        }
    }

    /** destino 4:3 centralizado (letterbox). */
    private void computeDst(int w, int h) {
        float tgt = 4f / 3f;
        int dw = w, dh = (int) (w / tgt);
        if (dh > h) { dh = h; dw = (int) (h * tgt); }
        int x = (w - dw) / 2, y = (h - dh) / 2;
        dst.set(x, y, x + dw, y + dh);
    }

    // ---------------- controles de toque (demo) ----------------

    private final RectF rUp = new RectF(), rDown = new RectF(), rLeft = new RectF(), rRight = new RectF(),
            rFire = new RectF(), rUse = new RectF(), rEnter = new RectF(), rEsc = new RectF();
    private final Paint cp = new Paint();
    private final int[] pointerKey = new int[16];

    private void layoutControls(int w, int h) {
        float u = Math.min(w, h) / 8f;
        // d-pad (esquerda)
        float bx = u * 0.6f, by = h - u * 3.4f;
        rUp.set(bx + u, by, bx + 2 * u, by + u);
        rDown.set(bx + u, by + 2 * u, bx + 2 * u, by + 3 * u);
        rLeft.set(bx, by + u, bx + u, by + 2 * u);
        rRight.set(bx + 2 * u, by + u, bx + 3 * u, by + 2 * u);
        // fire / use (direita)
        float fx = w - u * 3.4f, fy = h - u * 2.8f;
        rFire.set(fx, fy, fx + 1.6f * u, fy + 1.6f * u);
        rUse.set(fx + 1.8f * u, fy + 0.3f * u, fx + 3.0f * u, fy + 1.5f * u);
        // menu (topo direito) — pra passar da tela inicial / sair de menus
        rEnter.set(w - 2.2f * u, 0.3f * u, w - 1.2f * u, 1.1f * u);
        rEsc.set(w - 1.1f * u, 0.3f * u, w - 0.3f * u, 1.1f * u);
        cp.setTextSize(u * 0.32f);
        cp.setAntiAlias(true);
    }

    private void drawControls(Canvas cv) {
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(0x40FFFFFF);
        for (RectF r : new RectF[]{rUp, rDown, rLeft, rRight, rFire, rUse, rEnter, rEsc})
            cv.drawRoundRect(r, 8, 8, cp);
        cp.setColor(0xFFFFFFFF);
        label(cv, rUp, "▲"); label(cv, rDown, "▼");
        label(cv, rLeft, "◄"); label(cv, rRight, "►");
        label(cv, rFire, "FIRE"); label(cv, rUse, "USE");
        label(cv, rEnter, "OK"); label(cv, rEsc, "ESC");
    }

    private void label(Canvas cv, RectF r, String s) {
        float tw = cp.measureText(s);
        cv.drawText(s, r.centerX() - tw / 2, r.centerY() + cp.getTextSize() / 3, cp);
    }

    private int keyAt(float x, float y) {
        if (rUp.contains(x, y))    return DoomNative.KEY_UP;
        if (rDown.contains(x, y))  return DoomNative.KEY_DOWN;
        if (rLeft.contains(x, y))  return DoomNative.KEY_LEFT;
        if (rRight.contains(x, y)) return DoomNative.KEY_RIGHT;
        if (rFire.contains(x, y))  return DoomNative.KEY_FIRE;
        if (rUse.contains(x, y))   return DoomNative.KEY_USE;
        if (rEnter.contains(x, y)) return DoomNative.KEY_ENTER;
        if (rEsc.contains(x, y))   return DoomNative.KEY_ESC;
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                int id = e.getPointerId(i);
                int k = keyAt(e.getX(i), e.getY(i));
                if (id < pointerKey.length) {
                    pointerKey[id] = k;
                    if (k >= 0) DoomNative.nativeKey(true, k);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                int id = e.getPointerId(i);
                if (id < pointerKey.length) {
                    int k = pointerKey[id];
                    if (k >= 0) DoomNative.nativeKey(false, k);
                    pointerKey[id] = -1;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                for (int id = 0; id < pointerKey.length; id++) {
                    int k = pointerKey[id];
                    if (k >= 0) { DoomNative.nativeKey(false, k); pointerKey[id] = -1; }
                }
                break;
            }
        }
        return true;
    }
}
