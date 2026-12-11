package com.poc.dynload;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Glue do payload. Controles:
 *  - Joystick analógico redondo (esquerda): arraste o dedo dentro do círculo
 *    e a direção é ajustada como num controle de Xbox/PS (8 direções).
 *  - 4 botões em diamante (direita): FIRE / USE / OK(Enter) / ESC.
 *  - Gamepad (Xbox com fio/BT): botões via KeyEvent, analógicos/dpad/gatilhos
 *    via MotionEvent — tudo mapeado p/ as mesmas teclas do Doom.
 *
 * Nada disso toca na .so: só usamos DoomNative.nativeKey(down, doomKey).
 */
public class DoomView extends SurfaceView
        implements SurfaceHolder.Callback, Runnable, GamePayload {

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
        setFocusableInTouchMode(true);   // p/ receber eventos do gamepad
        paint.setFilterBitmap(false);
        cp.setAntiAlias(true);
        Arrays.fill(pointerFace, -1);
    }

    @Override public View getView() { return this; }

    @Override public void surfaceCreated(SurfaceHolder h) {
        running = true;
        requestFocus();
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
            DoomNative.nativeTick();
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

    private void computeDst(int w, int h) {
        float tgt = 4f / 3f;
        int dw = w, dh = (int) (w / tgt);
        if (dh > h) { dh = h; dw = (int) (h * tgt); }
        int x = (w - dw) / 2, y = (h - dh) / 2;
        dst.set(x, y, x + dw, y + dh);
    }

    // ===================== CONTROLES =====================
    private final Paint cp = new Paint();
    private final int[] pointerFace = new int[16];  // id -> índice do botão (ou -1)

    // --- joystick analógico (esquerda) ---
    private float jcx, jcy, jbr, jtr;   // centro, raio da base, raio do thumb
    private float jdx, jdy;             // deslocamento do thumb (desenho)
    private int joyId = -1;             // ponteiro que controla o joystick
    private RadialGradient jBaseShader;
    private static final float DEADZONE = 0.30f;

    // --- 4 botões em diamante (direita) ---
    private final float[] fbx = new float[4], fby = new float[4];
    private float fbr;
    private final int[] fbKey = { DoomNative.KEY_FIRE, DoomNative.KEY_USE,
                                  DoomNative.KEY_ENTER, DoomNative.KEY_ESC };
    private final String[] fbLabel = { "FIRE", "USE", "OK", "ESC" };
    private final int[] fbBase = { 0xFFE5392E, 0xFF2E9E4F, 0xFF2196F3, 0xFFF4B400 };
    private final RadialGradient[] fbShader = new RadialGradient[4];
    private final boolean[] fbPressed = new boolean[4];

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

    private void layoutControls(int w, int h) {
        float u = Math.min(w, h) / 8f;

        // Joystick: base no canto inferior esquerdo.
        jbr = u * 1.7f;
        jtr = u * 0.82f;
        jcx = jbr + u * 0.5f;
        jcy = h - jbr - u * 0.5f;
        jdx = jdy = 0;
        jBaseShader = new RadialGradient(jcx, jcy, jbr,
                new int[]{ 0x33000000, 0x18000000, 0x3C000000 },
                new float[]{ 0f, 0.72f, 1f }, Shader.TileMode.CLAMP);

        // Diamante de 4 botões no canto inferior direito.
        fbr = u * 0.82f;
        float cx = w - (fbr + u * 1.5f);
        float cy = h - (fbr + u * 1.5f);
        float d  = fbr * 1.78f;
        // 0=FIRE (baixo), 1=USE (direita), 2=OK (topo), 3=ESC (esquerda)
        fbx[0] = cx;      fby[0] = cy + d;
        fbx[1] = cx + d;  fby[1] = cy;
        fbx[2] = cx;      fby[2] = cy - d;
        fbx[3] = cx - d;  fby[3] = cy;
        for (int i = 0; i < 4; i++) {
            fbShader[i] = new RadialGradient(fbx[i], fby[i] - fbr * 0.35f, fbr,
                    new int[]{ lighten(fbBase[i], 0.38f), fbBase[i], darken(fbBase[i], 0.30f) },
                    new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
        }
        cp.setTextSize(u * 0.3f);
    }

    private void drawControls(Canvas cv) {
        // ---- joystick ----
        cp.setStyle(Paint.Style.FILL);
        cp.setShader(jBaseShader);
        cv.drawCircle(jcx, jcy, jbr, cp);
        cp.setShader(null);
        cp.setStyle(Paint.Style.STROKE);
        cp.setStrokeWidth(Math.max(3f, jbr * 0.05f));
        cp.setColor(joyId >= 0 ? 0x99FFFFFF : 0x44FFFFFF);
        cv.drawCircle(jcx, jcy, jbr, cp);
        // thumb (sombra + corpo claro + brilho)
        float tx = jcx + jdx, ty = jcy + jdy;
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(0x44000000);
        cv.drawCircle(tx, ty + jtr * 0.12f, jtr, cp);
        cp.setColor(joyId >= 0 ? 0xFFF2F2F6 : 0xFFDDDDE4);
        cv.drawCircle(tx, ty, jtr, cp);
        cp.setColor(0x55FFFFFF);
        cv.drawCircle(tx, ty - jtr * 0.33f, jtr * 0.44f, cp);
        cp.setStyle(Paint.Style.STROKE);
        cp.setStrokeWidth(Math.max(2f, jtr * 0.05f));
        cp.setColor(0x33000000);
        cv.drawCircle(tx, ty, jtr, cp);

        // ---- 4 botões ----
        for (int i = 0; i < 4; i++) {
            float r = fbPressed[i] ? fbr * 0.93f : fbr;
            // sombra projetada
            cp.setStyle(Paint.Style.FILL);
            cp.setColor(0x55000000);
            cv.drawCircle(fbx[i], fby[i] + fbr * 0.11f, r, cp);
            // corpo com gradiente radial
            cp.setShader(fbShader[i]);
            cv.drawCircle(fbx[i], fby[i], r, cp);
            cp.setShader(null);
            if (fbPressed[i]) {
                cp.setColor(0x33FFFFFF);
                cv.drawCircle(fbx[i], fby[i], r, cp);
            }
            // aro
            cp.setStyle(Paint.Style.STROKE);
            cp.setStrokeWidth(Math.max(2f, fbr * 0.045f));
            cp.setColor(0x66000000);
            cv.drawCircle(fbx[i], fby[i], r, cp);
            // brilho no topo
            cp.setStyle(Paint.Style.FILL);
            cp.setColor(0x3CFFFFFF);
            cv.drawCircle(fbx[i], fby[i] - r * 0.32f, r * 0.44f, cp);
            // rótulo
            cp.setColor(0xFFFFFFFF);
            float tw = cp.measureText(fbLabel[i]);
            cv.drawText(fbLabel[i], fbx[i] - tw / 2, fby[i] + cp.getTextSize() / 3, cp);
        }
    }

    private boolean inJoystick(float x, float y) {
        float dx = x - jcx, dy = y - jcy;
        return dx * dx + dy * dy <= (jbr * 1.35f) * (jbr * 1.35f);
    }

    private int faceIndexAt(float x, float y) {
        for (int i = 0; i < 4; i++) {
            float dx = x - fbx[i], dy = y - fby[i];
            if (dx * dx + dy * dy <= fbr * fbr) return i;
        }
        return -1;
    }

    // Atualiza o thumb e traduz o vetor em direções (8-way) -> teclas do Doom.
    private void updateJoystick(float x, float y) {
        float dx = x - jcx, dy = y - jcy;
        float len = (float) Math.hypot(dx, dy);
        if (len > jbr) { dx = dx / len * jbr; dy = dy / len * jbr; }
        jdx = dx; jdy = dy;
        float nx = dx / jbr, ny = dy / jbr;   // -1..1
        boolean up    = ny < -DEADZONE;
        boolean down  = ny >  DEADZONE;
        boolean left  = nx < -DEADZONE;
        boolean right = nx >  DEADZONE;
        setTouchDir(up, down, left, right);
    }

    // ---- direção combinada (touch + gamepad) -> arrows ----
    private boolean tUp, tDown, tLeft, tRight;   // touch
    private boolean gUp, gDown, gLeft, gRight;   // gamepad
    private boolean curUp, curDown, curLeft, curRight;

    private void setTouchDir(boolean u, boolean d, boolean l, boolean r) {
        tUp = u; tDown = d; tLeft = l; tRight = r; applyDir();
    }
    private void setPadDir(boolean u, boolean d, boolean l, boolean r) {
        gUp = u; gDown = d; gLeft = l; gRight = r; applyDir();
    }
    private void applyDir() {
        boolean u = tUp || gUp, d = tDown || gDown, l = tLeft || gLeft, r = tRight || gRight;
        if (u != curUp)    { DoomNative.nativeKey(u, DoomNative.KEY_UP);    curUp = u; }
        if (d != curDown)  { DoomNative.nativeKey(d, DoomNative.KEY_DOWN);  curDown = d; }
        if (l != curLeft)  { DoomNative.nativeKey(l, DoomNative.KEY_LEFT);  curLeft = l; }
        if (r != curRight) { DoomNative.nativeKey(r, DoomNative.KEY_RIGHT); curRight = r; }
    }

    // ===================== TOQUE =====================
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                int id = e.getPointerId(i);
                float x = e.getX(i), y = e.getY(i);
                if (joyId == -1 && inJoystick(x, y)) {
                    joyId = id;
                    updateJoystick(x, y);
                } else {
                    int fi = faceIndexAt(x, y);
                    if (id < pointerFace.length) {
                        pointerFace[id] = fi;
                        if (fi >= 0) { fbPressed[fi] = true; DoomNative.nativeKey(true, fbKey[fi]); }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (e.getPointerId(i) == joyId) {
                        updateJoystick(e.getX(i), e.getY(i));
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                int id = e.getPointerId(i);
                if (id == joyId) {
                    joyId = -1;
                    jdx = jdy = 0;
                    setTouchDir(false, false, false, false);
                } else if (id < pointerFace.length) {
                    int fi = pointerFace[id];
                    if (fi >= 0) { fbPressed[fi] = false; DoomNative.nativeKey(false, fbKey[fi]); }
                    pointerFace[id] = -1;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                joyId = -1; jdx = jdy = 0;
                setTouchDir(false, false, false, false);
                for (int id = 0; id < pointerFace.length; id++) {
                    int fi = pointerFace[id];
                    if (fi >= 0) { fbPressed[fi] = false; DoomNative.nativeKey(false, fbKey[fi]); }
                    pointerFace[id] = -1;
                }
                break;
            }
        }
        return true;
    }

    // ===================== GAMEPAD (Xbox) =====================
    private static boolean isGamepad(int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    // Botão do gamepad -> doomKey (-1 = não tratado).
    private static int mapPadButton(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_R2: return DoomNative.KEY_FIRE;
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_L2: return DoomNative.KEY_USE;
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_START: return DoomNative.KEY_ENTER;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BACK: return DoomNative.KEY_ESC;
            case KeyEvent.KEYCODE_DPAD_UP: return DoomNative.KEY_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DoomNative.KEY_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return DoomNative.KEY_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return DoomNative.KEY_RIGHT;
            default: return -1;
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (isGamepad(e.getSource()) && e.getRepeatCount() == 0) {
            int k = mapPadButton(keyCode);
            if (k >= 0) { DoomNative.nativeKey(true, k); return true; }
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (isGamepad(e.getSource())) {
            int k = mapPadButton(keyCode);
            if (k >= 0) { DoomNative.nativeKey(false, k); return true; }
        }
        return super.onKeyUp(keyCode, e);
    }

    private float axis(MotionEvent e, int a) {
        float v = e.getAxisValue(a);
        return Math.abs(v) < 0.25f ? 0f : v;   // deadzone do gamepad
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE && isGamepad(e.getSource())) {
            // analógico esquerdo + hat (dpad analógico)
            float x = axis(e, MotionEvent.AXIS_X);
            float y = axis(e, MotionEvent.AXIS_Y);
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            if (x == 0) x = hx;
            if (y == 0) y = hy;
            // analógico direito -> virar também
            float rz = axis(e, MotionEvent.AXIS_Z);
            if (rz != 0) x = rz;
            boolean up    = y < -DEADZONE;
            boolean down  = y >  DEADZONE;
            boolean left  = x < -DEADZONE;
            boolean right = x >  DEADZONE;
            setPadDir(up, down, left, right);
            // gatilho direito -> FIRE
            float rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                                e.getAxisValue(MotionEvent.AXIS_GAS));
            boolean fire = rt > 0.5f;
            if (fire != padFire) { DoomNative.nativeKey(fire, DoomNative.KEY_FIRE); padFire = fire; }
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    private boolean padFire;
}
