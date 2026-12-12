package com.poc.dynload;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import java.io.File;
import java.util.Arrays;

/**
 * Glue do payload do Duke Nukem 3D. Igual ao DoomView em espírito:
 *  - joystick analógico redondo (esquerda) -> setas (mover/virar)
 *  - 4 botões em diamante (direita): FIRE / USE / PULA / CORRE
 *  - 2 botõezinhos no topo direito: ESC / OK (menus)
 *  - gamepad (Xbox) via KeyEvent/MotionEvent
 *
 * Nada toca na .so a não ser DukeNative.nativeKey(down, scancode, ascii).
 * O frame vem de DukeNative.nativeRenderInto(bitmap) — o engine roda a própria
 * thread de jogo, aberta por nativeStart().
 */
public class DukeView extends SurfaceView
        implements SurfaceHolder.Callback, Runnable, GamePayload {

    private Thread thread;
    private volatile boolean running;

    private Bitmap frame;
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private final Paint paint = new Paint();

    public DukeView(Context c) {
        super(c);
        getHolder().addCallback(this);
        setFocusable(true);
        setFocusableInTouchMode(true);
        paint.setFilterBitmap(true);
        cp.setAntiAlias(true);
        Arrays.fill(pointerFace, -1);
        Arrays.fill(pointerMenu, -1);
    }

    @Override public View getView() { return this; }

    @Override public void surfaceCreated(SurfaceHolder h) {
        running = true;
        requestFocus();
        thread = new Thread(this, "duke-loop");
        thread.start();
    }

    @Override public void surfaceChanged(SurfaceHolder h, int fmt, int w, int ht) {
        if (frame != null) computeDst(w, ht);
        layoutControls(w, ht);
    }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        running = false;
        if (thread != null) {
            try { thread.join(); } catch (InterruptedException ignored) {}
            thread = null;
        }
    }

    @Override public void run() {
        try {
            String work = getContext().getFilesDir().getAbsolutePath();
            String grp  = new File(work, "DUKE3D.GRP").getAbsolutePath();

            // Resolução interna: pede a do surface (paisagem); o engine ajusta
            // pro modo padrão mais próximo e informa o real em nativeGetWidth/Height.
            int rw = getWidth(), rh = getHeight();
            if (rw <= 0 || rh <= 0) { rw = 854; rh = 480; }
            DukeNative.nativeSetRenderSize(rw, rh);
            DukeNative.nativeStart(grp, work);

            // Espera o vídeo subir.
            int w = 0, h = 0, tries = 0;
            while (running && (w = DukeNative.nativeGetWidth()) <= 0 && tries++ < 2000) {
                try { Thread.sleep(10); } catch (InterruptedException ignored) {}
            }
            h = DukeNative.nativeGetHeight();
            if (w <= 0 || h <= 0) return;   // engine não subiu (ex.: sem GRP)

            frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            src.set(0, 0, w, h);
            computeDst(getWidth(), getHeight());
        } catch (Throwable t) {
            t.printStackTrace();
            return;
        }

        while (running) {
            DukeNative.nativeRenderInto(frame);
            Canvas cv = getHolder().lockCanvas();
            if (cv != null) {
                cv.drawColor(Color.BLACK);
                cv.drawBitmap(frame, src, dst, paint);
                drawControls(cv);
                getHolder().unlockCanvasAndPost(cv);
            }
        }
    }

    private void computeDst(int w, int h) {
        if (frame == null) { dst.set(0, 0, w, h); return; }
        float tgt = (float) frame.getWidth() / frame.getHeight();
        int dw = w, dh = (int) (w / tgt);
        if (dh > h) { dh = h; dw = (int) (h * tgt); }
        int x = (w - dw) / 2, y = (h - dh) / 2;
        dst.set(x, y, x + dw, y + dh);
    }

    // ===================== CONTROLES =====================
    // Esquema clássico de dois direcionais (como no joystick/mouse do Duke):
    //   DIRECIONAL ESQUERDO -> mover/deslizar: cima/baixo = frente/ré,
    //                          esquerda/direita = strafe (deslizar p/ os lados)
    //   DIRECIONAL DIREITO  -> olhar/virar: esquerda/direita = virar,
    //                          cima/baixo = mirar p/ cima/baixo
    // Nos menus: o vertical do esquerdo (↑/↓) e o horizontal do direito (←/→)
    // já são as setas de navegação; OK/ESC confirmam/voltam.
    private final Paint cp = new Paint();
    private final int[] pointerFace = new int[16];
    private final int[] pointerMenu = new int[16];

    private static final float DEADZONE = 0.30f;

    // direcional esquerdo (mover/strafe)
    private float jcx, jcy, jbr, jtr, jdx, jdy;
    private int joyId = -1;
    private RadialGradient jBaseShader;
    // direcional direito (olhar/virar+mirar)
    private float rcx, rcy, rbr, rdx, rdy;
    private int rjoyId = -1;
    private RadialGradient rBaseShader;

    // botões: FIRE / USE / PULA / CORRE
    private final float[] fbx = new float[4], fby = new float[4], fbrad = new float[4];
    private final int[] fbKey = { DukeNative.SC_CTRL, DukeNative.SC_SPACE,
                                  DukeNative.SC_A,    DukeNative.SC_SHIFT };
    private final String[] fbLabel = { "FIRE", "USE", "PULA", "CORRE" };
    private final int[] fbBase = { 0xFFE5392E, 0xFF2E9E4F, 0xFFFB8C00, 0xFF5C6BC0 };
    private final RadialGradient[] fbShader = new RadialGradient[4];
    private final boolean[] fbPressed = new boolean[4];

    // ESC / OK
    private final float[] mbx = new float[2], mby = new float[2];
    private float mbr;
    private final int[] mbKey = { DukeNative.SC_ESC, DukeNative.SC_ENTER };
    private final String[] mbLabel = { "ESC", "OK" };
    private final boolean[] mbPressed = new boolean[2];

    private static int asciiFor(int sc) {
        if (sc == DukeNative.SC_ENTER) return 13;
        if (sc == DukeNative.SC_ESC)   return 27;
        if (sc == DukeNative.SC_SPACE) return 32;
        return 0;
    }
    private static void key(boolean down, int sc) {
        DukeNative.nativeKey(down ? 1 : 0, sc, down ? asciiFor(sc) : 0);
    }

    private static int lighten(int c, float f) {
        int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
        r = (int) (r + (255 - r) * f); g = (int) (g + (255 - g) * f); b = (int) (b + (255 - b) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
    private static int darken(int c, float f) {
        int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
        r = (int) (r * (1 - f)); g = (int) (g * (1 - f)); b = (int) (b * (1 - f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
    private static RadialGradient stickShader(float cx, float cy, float br) {
        return new RadialGradient(cx, cy, br,
                new int[]{ 0x33000000, 0x18000000, 0x3C000000 },
                new float[]{ 0f, 0.72f, 1f }, Shader.TileMode.CLAMP);
    }

    private void layoutControls(int w, int h) {
        float u = Math.min(w, h) / 8f;

        // dois direcionais simétricos, nos cantos de baixo
        jbr = u * 1.45f; jtr = u * 0.72f;
        jcx = jbr + u * 0.5f;      jcy = h - jbr - u * 0.5f; jdx = jdy = 0;
        rbr = jbr;
        rcx = w - jbr - u * 0.5f;  rcy = h - jbr - u * 0.5f; rdx = rdy = 0;
        jBaseShader = stickShader(jcx, jcy, jbr);
        rBaseShader = stickShader(rcx, rcy, rbr);

        // botões no centro: FIRE/USE embaixo, PULA/CORRE em cima (longe dos sticks)
        float big = u * 0.80f, sm = u * 0.64f, cxm = w * 0.5f;
        fbx[0] = cxm - u * 1.05f; fby[0] = h - big - u * 0.35f; fbrad[0] = big; // FIRE
        fbx[1] = cxm + u * 1.05f; fby[1] = h - big - u * 0.35f; fbrad[1] = big; // USE
        fbx[2] = cxm - u * 1.05f; fby[2] = sm + u * 0.35f;      fbrad[2] = sm;  // PULA
        fbx[3] = cxm + u * 1.05f; fby[3] = sm + u * 0.35f;      fbrad[3] = sm;  // CORRE
        for (int i = 0; i < 4; i++) {
            fbShader[i] = new RadialGradient(fbx[i], fby[i] - fbrad[i] * 0.35f, fbrad[i],
                    new int[]{ lighten(fbBase[i], 0.38f), fbBase[i], darken(fbBase[i], 0.30f) },
                    new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
        }

        mbr = u * 0.60f;
        mby[0] = mby[1] = mbr + u * 0.35f;
        mbx[1] = w - mbr - u * 0.4f;
        mbx[0] = mbx[1] - mbr * 2.4f;
        cp.setTextSize(u * 0.3f);
    }

    private void drawStick(Canvas cv, float cx, float cy, float br, float tr,
                           float dx, float dy, boolean active, RadialGradient base) {
        cp.setStyle(Paint.Style.FILL); cp.setShader(base);
        cv.drawCircle(cx, cy, br, cp); cp.setShader(null);
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(3f, br * 0.05f));
        cp.setColor(active ? 0x99FFFFFF : 0x44FFFFFF);
        cv.drawCircle(cx, cy, br, cp);
        float tx = cx + dx, ty = cy + dy;
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(0x44000000); cv.drawCircle(tx, ty + tr * 0.12f, tr, cp);
        cp.setColor(active ? 0xFFF2F2F6 : 0xFFDDDDE4); cv.drawCircle(tx, ty, tr, cp);
        cp.setColor(0x55FFFFFF); cv.drawCircle(tx, ty - tr * 0.33f, tr * 0.44f, cp);
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, tr * 0.05f));
        cp.setColor(0x33000000); cv.drawCircle(tx, ty, tr, cp);
    }

    private void drawControls(Canvas cv) {
        drawStick(cv, jcx, jcy, jbr, jtr, jdx, jdy, joyId  >= 0, jBaseShader);
        drawStick(cv, rcx, rcy, rbr, jtr, rdx, rdy, rjoyId >= 0, rBaseShader);

        // 4 botões
        for (int i = 0; i < 4; i++) {
            float br = fbrad[i];
            float r = fbPressed[i] ? br * 0.93f : br;
            cp.setStyle(Paint.Style.FILL);
            cp.setColor(0x55000000); cv.drawCircle(fbx[i], fby[i] + br * 0.11f, r, cp);
            cp.setShader(fbShader[i]); cv.drawCircle(fbx[i], fby[i], r, cp); cp.setShader(null);
            if (fbPressed[i]) { cp.setColor(0x33FFFFFF); cv.drawCircle(fbx[i], fby[i], r, cp); }
            cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, br * 0.045f));
            cp.setColor(0x66000000); cv.drawCircle(fbx[i], fby[i], r, cp);
            cp.setStyle(Paint.Style.FILL); cp.setColor(0x3CFFFFFF);
            cv.drawCircle(fbx[i], fby[i] - r * 0.32f, r * 0.44f, cp);
            cp.setColor(0xFFFFFFFF);
            float tw = cp.measureText(fbLabel[i]);
            cv.drawText(fbLabel[i], fbx[i] - tw / 2, fby[i] + cp.getTextSize() / 3, cp);
        }

        // ESC / OK
        float ns = cp.getTextSize();
        for (int i = 0; i < 2; i++) {
            float r = mbPressed[i] ? mbr * 0.92f : mbr;
            cp.setStyle(Paint.Style.FILL);
            cp.setColor(mbPressed[i] ? 0xCC3A3A48 : 0x99222230);
            cv.drawCircle(mbx[i], mby[i], r, cp);
            cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, mbr * 0.06f));
            cp.setColor(0x66FFFFFF); cv.drawCircle(mbx[i], mby[i], r, cp);
            cp.setStyle(Paint.Style.FILL); cp.setColor(0xFFE8E8EE);
            cp.setTextSize(ns * 0.82f);
            float lw = cp.measureText(mbLabel[i]);
            cv.drawText(mbLabel[i], mbx[i] - lw / 2, mby[i] + cp.getTextSize() / 3, cp);
            cp.setTextSize(ns);
        }
    }

    private int menuIndexAt(float x, float y) {
        for (int i = 0; i < 2; i++) {
            float dx = x - mbx[i], dy = y - mby[i];
            if (dx * dx + dy * dy <= mbr * mbr) return i;
        }
        return -1;
    }
    private static boolean inStick(float x, float y, float cx, float cy, float br) {
        float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= (br * 1.35f) * (br * 1.35f);
    }
    private int faceIndexAt(float x, float y) {
        for (int i = 0; i < 4; i++) {
            float dx = x - fbx[i], dy = y - fby[i];
            if (dx * dx + dy * dy <= fbrad[i] * fbrad[i]) return i;
        }
        return -1;
    }

    private void updateLeft(float x, float y) {
        float dx = x - jcx, dy = y - jcy;
        float len = (float) Math.hypot(dx, dy);
        if (len > jbr) { dx = dx / len * jbr; dy = dy / len * jbr; }
        jdx = dx; jdy = dy;
        float nx = dx / jbr, ny = dy / jbr;
        setTouchMove(ny < -DEADZONE, ny > DEADZONE, nx < -DEADZONE, nx > DEADZONE);
    }
    private void updateRight(float x, float y) {
        float dx = x - rcx, dy = y - rcy;
        float len = (float) Math.hypot(dx, dy);
        if (len > rbr) { dx = dx / len * rbr; dy = dy / len * rbr; }
        rdx = dx; rdy = dy;
        float nx = dx / rbr, ny = dy / rbr;
        setTouchLook(ny < -DEADZONE, ny > DEADZONE, nx < -DEADZONE, nx > DEADZONE);
    }

    // --- mover/strafe (esquerdo) ---
    private boolean tFwd, tBack, tStrL, tStrR, gFwd, gBack, gStrL, gStrR;
    private boolean curFwd, curBack, curStrL, curStrR;
    private void setTouchMove(boolean u, boolean d, boolean l, boolean r) { tFwd=u;tBack=d;tStrL=l;tStrR=r; applyMove(); }
    private void setPadMove(boolean u, boolean d, boolean l, boolean r)   { gFwd=u;gBack=d;gStrL=l;gStrR=r; applyMove(); }
    private void applyMove() {
        boolean u = tFwd||gFwd, d = tBack||gBack, l = tStrL||gStrL, r = tStrR||gStrR;
        if (u != curFwd)  { key(u, DukeNative.SC_UP);       curFwd  = u; }
        if (d != curBack) { key(d, DukeNative.SC_DOWN);     curBack = d; }
        if (l != curStrL) { key(l, DukeNative.SC_STRAFE_L); curStrL = l; }
        if (r != curStrR) { key(r, DukeNative.SC_STRAFE_R); curStrR = r; }
    }

    // --- olhar/virar+mirar (direito) ---
    private boolean tAimU, tAimD, tTurnL, tTurnR, gAimU, gAimD, gTurnL, gTurnR;
    private boolean curAimU, curAimD, curTurnL, curTurnR;
    private void setTouchLook(boolean u, boolean d, boolean l, boolean r) { tAimU=u;tAimD=d;tTurnL=l;tTurnR=r; applyLook(); }
    private void setPadLook(boolean u, boolean d, boolean l, boolean r)   { gAimU=u;gAimD=d;gTurnL=l;gTurnR=r; applyLook(); }
    private void applyLook() {
        boolean u = tAimU||gAimU, d = tAimD||gAimD, l = tTurnL||gTurnL, r = tTurnR||gTurnR;
        if (u != curAimU)  { key(u, DukeNative.SC_AIM_UP); curAimU  = u; }
        if (d != curAimD)  { key(d, DukeNative.SC_AIM_DN); curAimD  = d; }
        if (l != curTurnL) { key(l, DukeNative.SC_LEFT);   curTurnL = l; }
        if (r != curTurnR) { key(r, DukeNative.SC_RIGHT);  curTurnR = r; }
    }

    // ===================== TOQUE =====================
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                float x = e.getX(i), y = e.getY(i);
                if (joyId == -1 && inStick(x, y, jcx, jcy, jbr)) { joyId = id; updateLeft(x, y); }
                else if (rjoyId == -1 && inStick(x, y, rcx, rcy, rbr)) { rjoyId = id; updateRight(x, y); }
                else if (id < pointerFace.length) {
                    int mi = menuIndexAt(x, y);
                    if (mi >= 0) { pointerMenu[id] = mi; mbPressed[mi] = true; key(true, mbKey[mi]); }
                    else {
                        int fi = faceIndexAt(x, y);
                        pointerFace[id] = fi;
                        if (fi >= 0) { fbPressed[fi] = true; key(true, fbKey[fi]); }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id == joyId)  updateLeft(e.getX(i), e.getY(i));
                    if (id == rjoyId) updateRight(e.getX(i), e.getY(i));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                if (id == joyId) { joyId = -1; jdx = jdy = 0; setTouchMove(false,false,false,false); }
                else if (id == rjoyId) { rjoyId = -1; rdx = rdy = 0; setTouchLook(false,false,false,false); }
                else if (id < pointerFace.length) {
                    int mi = pointerMenu[id];
                    if (mi >= 0) { mbPressed[mi] = false; key(false, mbKey[mi]); pointerMenu[id] = -1; }
                    int fi = pointerFace[id];
                    if (fi >= 0) { fbPressed[fi] = false; key(false, fbKey[fi]); pointerFace[id] = -1; }
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                joyId = -1; jdx = jdy = 0; setTouchMove(false,false,false,false);
                rjoyId = -1; rdx = rdy = 0; setTouchLook(false,false,false,false);
                for (int id = 0; id < pointerFace.length; id++) {
                    int fi = pointerFace[id];
                    if (fi >= 0) key(false, fbKey[fi]);
                    pointerFace[id] = -1;
                    int mi = pointerMenu[id];
                    if (mi >= 0) key(false, mbKey[mi]);
                    pointerMenu[id] = -1;
                }
                for (int i = 0; i < 4; i++) fbPressed[i] = false;
                mbPressed[0] = mbPressed[1] = false;
                break;
            }
        }
        return true;
    }

    // ===================== GAMEPAD =====================
    private static boolean isGamepad(int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }
    private static int mapPadButton(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_BUTTON_A: return DukeNative.SC_A;      // pular
            case KeyEvent.KEYCODE_BUTTON_B: return DukeNative.SC_SPACE;  // usar
            case KeyEvent.KEYCODE_BUTTON_START: return DukeNative.SC_ESC;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BACK: return DukeNative.SC_ENTER;
            // D-pad = navegação de menu / virar + andar
            case KeyEvent.KEYCODE_DPAD_UP: return DukeNative.SC_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DukeNative.SC_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return DukeNative.SC_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return DukeNative.SC_RIGHT;
            default: return -1;
        }
    }
    @Override public boolean onKeyDown(int kc, KeyEvent e) {
        if (isGamepad(e.getSource()) && e.getRepeatCount() == 0) {
            int k = mapPadButton(kc);
            if (k >= 0) { key(true, k); return true; }
        }
        return super.onKeyDown(kc, e);
    }
    @Override public boolean onKeyUp(int kc, KeyEvent e) {
        if (isGamepad(e.getSource())) {
            int k = mapPadButton(kc);
            if (k >= 0) { key(false, k); return true; }
        }
        return super.onKeyUp(kc, e);
    }
    private float axis(MotionEvent e, int a) { float v = e.getAxisValue(a); return Math.abs(v) < 0.25f ? 0f : v; }
    private boolean padFire, padUse;
    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE && isGamepad(e.getSource())) {
            // analógico esquerdo -> mover/strafe
            float lx = axis(e, MotionEvent.AXIS_X), ly = axis(e, MotionEvent.AXIS_Y);
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            if (lx == 0) lx = hx; if (ly == 0) ly = hy;
            setPadMove(ly < -DEADZONE, ly > DEADZONE, lx < -DEADZONE, lx > DEADZONE);
            // analógico direito -> olhar/virar+mirar (Z=horizontal, RZ=vertical)
            float rx = axis(e, MotionEvent.AXIS_Z), ry = axis(e, MotionEvent.AXIS_RZ);
            setPadLook(ry < -DEADZONE, ry > DEADZONE, rx < -DEADZONE, rx > DEADZONE);
            // gatilhos: direito = atirar, esquerdo = usar
            float rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
            boolean fire = rt > 0.5f;
            if (fire != padFire) { key(fire, DukeNative.SC_CTRL); padFire = fire; }
            float lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
            boolean use = lt > 0.5f;
            if (use != padUse) { key(use, DukeNative.SC_SPACE); padUse = use; }
            return true;
        }
        return super.onGenericMotionEvent(e);
    }
}
