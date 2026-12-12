package com.poc.dynload;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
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
import java.util.Arrays;

/**
 * Glue do payload do Duke Nukem 3D.
 *
 * Dois direcionais tratados pela FUNÇÃO (não pela posição):
 *   MOVER   -> ↑/↓ = frente/ré, ←/→ = strafe
 *   OLHAR   -> ↑/↓ = mirar, ←/→ = virar
 * Qual stick (esquerdo/direito) é qual função é configurável (olhar na esquerda
 * por padrão). Trocar de lado não quebra a navegação de menu, porque as setas
 * ↑/↓ saem do vertical do stick de mover e ←/→ do horizontal do stick de olhar.
 *
 * 4 botões de ação em diamante (FIRE/USE/PULA/CORRE) acima de um dos sticks
 * (lado configurável). ✕ (ESC)/✓ (OK) no topo-direita, engrenagem no topo-esquerda. FIRE também
 * confirma nos menus (manda Enter quando nativeInMenu()). Engrenagem abre um
 * painel de ajustes (lado do olhar / lado do diamante / esconder), salvo em
 * SharedPreferences. Com gamepad externo conectado, os controles de toque somem.
 *
 * Nada toca na .so a não ser DukeNative.nativeKey/nativeInMenu. O frame vem de
 * nativeRenderInto(bitmap); o engine roda a própria thread de jogo (nativeStart).
 */
public class DukeView extends SurfaceView
        implements SurfaceHolder.Callback, Runnable, GamePayload {

    private Thread thread;
    private volatile boolean running;

    private Bitmap frame;
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private final Paint paint = new Paint();

    // --- layout persistido (volatile: lidos pela thread de render) ---
    private volatile boolean lookOnLeft;      // stick de OLHAR na esquerda (default true)
    private volatile boolean diamondRight;    // diamante dos 4 botões à direita (default true)
    private volatile boolean hideTouch;       // esconder controles de toque
    private volatile boolean settingsOpen;    // painel de ajustes aberto
    private volatile boolean gamepadPresent;
    private SharedPreferences prefs;

    public DukeView(Context c) {
        super(c);
        getHolder().addCallback(this);
        setFocusable(true);
        setFocusableInTouchMode(true);
        paint.setFilterBitmap(true);
        cp.setAntiAlias(true);
        prefs = c.getSharedPreferences("duke_ctrl", Context.MODE_PRIVATE);
        lookOnLeft   = prefs.getBoolean("lookLeft", true);
        diamondRight = prefs.getBoolean("diamondRight", true);
        hideTouch    = prefs.getBoolean("hide", false);
        Arrays.fill(pointerFace, -1);
        Arrays.fill(pointerFaceSc, -1);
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
        refreshGamepad();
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

            int rw = getWidth(), rh = getHeight();
            if (rw <= 0 || rh <= 0) { rw = 854; rh = 480; }
            DukeNative.nativeSetRenderSize(rw, rh);
            DukeNative.nativeStart(grp, work);

            int w = 0, h = 0, tries = 0;
            while (running && (w = DukeNative.nativeGetWidth()) <= 0 && tries++ < 2000) {
                try { Thread.sleep(10); } catch (InterruptedException ignored) {}
            }
            h = DukeNative.nativeGetHeight();
            if (w <= 0 || h <= 0) return;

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
    private final Paint cp = new Paint();
    private final int[] pointerFace   = new int[16];
    private final int[] pointerFaceSc = new int[16];
    private final int[] pointerMenu   = new int[16];

    private static final float DEADZONE = 0.30f;

    // Dois slots de stick (posição na tela): ESQUERDO e DIREITO.
    private float stickBr, thumbTr;
    private float leftCx, leftCy, leftDx, leftDy;   int leftPtr  = -1;
    private float rightCx, rightCy, rightDx, rightDy; int rightPtr = -1;
    private RadialGradient leftShader, rightShader;

    // Diamante: 0=FIRE(baixo) 1=USE(dir) 2=PULA(cima) 3=CORRE(esq)
    private final float[] fbx = new float[4], fby = new float[4];
    private float faceRad;
    private final int[] fbKey = { DukeNative.SC_CTRL, DukeNative.SC_SPACE,
                                  DukeNative.SC_A,    DukeNative.SC_SHIFT };
    private final String[] fbLabel = { "FIRE", "USE", "PULA", "CORRE" };
    private final int[] fbBase = { 0xFFE5392E, 0xFF2E9E4F, 0xFFFB8C00, 0xFF5C6BC0 };
    private final RadialGradient[] fbShader = new RadialGradient[4];
    private final boolean[] fbPressed = new boolean[4];

    // ✕ (ESC) / ✓ (OK), no centro entre os sticks.
    private final float[] mbx = new float[2], mby = new float[2];
    private float mbr;
    private final int[] mbKey = { DukeNative.SC_ESC, DukeNative.SC_ENTER };
    private final boolean[] mbPressed = new boolean[2];

    // Engrenagem de ajustes.
    private float gx, gy, gr; private boolean gearPressed;

    // Painel de ajustes (3 linhas).
    private final RectF panel = new RectF();
    private final RectF[] rowRect = { new RectF(), new RectF(), new RectF() };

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
        float margin = u * 0.45f;
        stickBr = u * 1.15f; thumbTr = u * 0.56f;

        leftCx  = margin + stickBr;       leftCy  = h - margin - stickBr;
        rightCx = w - margin - stickBr;   rightCy = h - margin - stickBr;
        leftDx = leftDy = rightDx = rightDy = 0;
        leftShader  = stickShader(leftCx, leftCy, stickBr);
        rightShader = stickShader(rightCx, rightCy, stickBr);

        // Diamante acima do stick do lado escolhido.
        float s = u * 0.95f; faceRad = u * 0.56f;
        float dcx = diamondRight ? rightCx : leftCx;
        float dcy = (diamondRight ? rightCy : leftCy) - stickBr - u * 0.3f - s - faceRad;
        fbx[0] = dcx;     fby[0] = dcy + s; // FIRE baixo
        fbx[1] = dcx + s; fby[1] = dcy;     // USE direita
        fbx[2] = dcx;     fby[2] = dcy - s; // PULA cima
        fbx[3] = dcx - s; fby[3] = dcy;     // CORRE esquerda
        for (int i = 0; i < 4; i++) {
            fbShader[i] = new RadialGradient(fbx[i], fby[i] - faceRad * 0.35f, faceRad,
                    new int[]{ lighten(fbBase[i], 0.38f), fbBase[i], darken(fbBase[i], 0.30f) },
                    new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
        }

        // ✕/✓ no topo-direita (acima do diamante); engrenagem sozinha no topo-esquerda.
        mbr = u * 0.5f;
        gr = u * 0.42f;
        mby[0] = mby[1] = margin + mbr;
        mbx[1] = w - margin - mbr;        // ✓ no canto direito
        mbx[0] = mbx[1] - mbr * 2.3f;     // ✕ à esquerda do ✓
        gx = margin + gr; gy = margin + gr; // engrenagem no canto esquerdo

        // Painel de ajustes.
        float pw = Math.min(w * 0.62f, u * 7.4f), ph = u * 4.9f;
        panel.set((w - pw) / 2f, (h - ph) / 2f, (w + pw) / 2f, (h + ph) / 2f);
        float rh = ph * 0.16f, gap = ph * 0.04f;
        float ry = panel.top + ph * 0.26f;
        for (int i = 0; i < 3; i++) {
            rowRect[i].set(panel.left + pw * 0.07f, ry, panel.right - pw * 0.07f, ry + rh);
            ry += rh + gap;
        }
        cp.setTextSize(u * 0.3f);
    }

    private boolean controlsShown() { return !hideTouch && !gamepadPresent; }

    // ---------- desenho ----------
    private void drawStick(Canvas cv, float cx, float cy, float dx, float dy,
                           boolean active, RadialGradient base) {
        cp.setStyle(Paint.Style.FILL); cp.setShader(base);
        cv.drawCircle(cx, cy, stickBr, cp); cp.setShader(null);
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(3f, stickBr * 0.05f));
        cp.setColor(active ? 0x99FFFFFF : 0x44FFFFFF);
        cv.drawCircle(cx, cy, stickBr, cp);
        float tx = cx + dx, ty = cy + dy;
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(0x44000000); cv.drawCircle(tx, ty + thumbTr * 0.12f, thumbTr, cp);
        cp.setColor(active ? 0xFFF2F2F6 : 0xFFDDDDE4); cv.drawCircle(tx, ty, thumbTr, cp);
        cp.setColor(0x55FFFFFF); cv.drawCircle(tx, ty - thumbTr * 0.33f, thumbTr * 0.44f, cp);
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, thumbTr * 0.05f));
        cp.setColor(0x33000000); cv.drawCircle(tx, ty, thumbTr, cp);
    }

    private void drawFace(Canvas cv, int i) {
        float br = faceRad, r = fbPressed[i] ? br * 0.93f : br;
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(0x55000000); cv.drawCircle(fbx[i], fby[i] + br * 0.11f, r, cp);
        cp.setShader(fbShader[i]); cv.drawCircle(fbx[i], fby[i], r, cp); cp.setShader(null);
        if (fbPressed[i]) { cp.setColor(0x33FFFFFF); cv.drawCircle(fbx[i], fby[i], r, cp); }
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, br * 0.045f));
        cp.setColor(0x66000000); cv.drawCircle(fbx[i], fby[i], r, cp);
        cp.setStyle(Paint.Style.FILL); cp.setColor(0x3CFFFFFF);
        cv.drawCircle(fbx[i], fby[i] - r * 0.32f, r * 0.44f, cp);
        cp.setColor(0xFFFFFFFF);
        float ts = faceRad * 0.52f; cp.setTextSize(ts);
        float tw = cp.measureText(fbLabel[i]);
        cv.drawText(fbLabel[i], fbx[i] - tw / 2, fby[i] + ts / 3, cp);
    }

    private void drawIconButton(Canvas cv, int i) {
        float r = mbPressed[i] ? mbr * 0.92f : mbr;
        float cx = mbx[i], cy = mby[i];
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(mbPressed[i] ? 0xCC3A3A48 : 0x99222230);
        cv.drawCircle(cx, cy, r, cp);
        cp.setStyle(Paint.Style.STROKE); cp.setStrokeWidth(Math.max(2f, mbr * 0.07f));
        cp.setColor(0x66FFFFFF); cv.drawCircle(cx, cy, r, cp);
        float g = r * 0.42f;
        cp.setStrokeWidth(Math.max(3f, r * 0.14f)); cp.setStrokeCap(Paint.Cap.ROUND);
        if (i == 0) { // ✕ (ESC)
            cp.setColor(0xFFF26D6D);
            cv.drawLine(cx - g, cy - g, cx + g, cy + g, cp);
            cv.drawLine(cx - g, cy + g, cx + g, cy - g, cp);
        } else {      // ✓ (OK)
            cp.setColor(0xFF66D08A);
            Path p = new Path();
            p.moveTo(cx - g, cy + g * 0.1f);
            p.lineTo(cx - g * 0.25f, cy + g * 0.8f);
            p.lineTo(cx + g, cy - g * 0.7f);
            cp.setStyle(Paint.Style.STROKE); cv.drawPath(p, cp);
        }
        cp.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawGear(Canvas cv) {
        float r = gearPressed ? gr * 0.92f : gr;
        cp.setStyle(Paint.Style.FILL);
        cp.setColor(settingsOpen ? 0xCC3A3A48 : 0x99222230);
        cv.drawCircle(gx, gy, r, cp);
        cp.setStyle(Paint.Style.STROKE); cp.setColor(0x66FFFFFF);
        cp.setStrokeWidth(Math.max(2f, gr * 0.06f)); cv.drawCircle(gx, gy, r, cp);
        // engrenagem: dentes grossos + disco + furo central
        cp.setColor(0xFFE8E8EE);
        cp.setStrokeCap(Paint.Cap.BUTT);
        cp.setStrokeWidth(Math.max(4f, r * 0.26f));
        for (int k = 0; k < 8; k++) {
            double a = Math.PI * k / 4.0;
            float x0 = gx + (float) Math.cos(a) * r * 0.58f, y0 = gy + (float) Math.sin(a) * r * 0.58f;
            float x1 = gx + (float) Math.cos(a) * r * 0.92f, y1 = gy + (float) Math.sin(a) * r * 0.92f;
            cv.drawLine(x0, y0, x1, y1, cp);
        }
        cp.setStyle(Paint.Style.FILL);
        cv.drawCircle(gx, gy, r * 0.6f, cp);        // disco
        cp.setColor(settingsOpen ? 0xFF3A3A48 : 0xFF222230);
        cv.drawCircle(gx, gy, r * 0.26f, cp);       // furo
    }

    private void drawSettings(Canvas cv) {
        cp.setStyle(Paint.Style.FILL); cp.setColor(0xB0000000);
        cv.drawRect(0, 0, getWidth(), getHeight(), cp);
        cp.setColor(0xF01A1A22);
        cv.drawRoundRect(panel, mbr * 0.6f, mbr * 0.6f, cp);
        cp.setStyle(Paint.Style.STROKE); cp.setColor(0x66FFFFFF);
        cp.setStrokeWidth(3f); cv.drawRoundRect(panel, mbr * 0.6f, mbr * 0.6f, cp);

        float ts = (panel.bottom - panel.top) * 0.085f;
        cp.setStyle(Paint.Style.FILL); cp.setColor(0xFFFFFFFF); cp.setTextSize(ts * 1.15f);
        String title = "AJUSTES";
        cv.drawText(title, (panel.left + panel.right) / 2 - cp.measureText(title) / 2,
                panel.top + (panel.bottom - panel.top) * 0.18f, cp);

        String[] rows = {
            "Olhar:  " + (lookOnLeft ? "ESQUERDA" : "DIREITA"),
            "Diamante:  " + (diamondRight ? "DIREITA" : "ESQUERDA"),
            "Controles:  " + (hideTouch ? "ESCONDIDOS" : "VISÍVEIS"),
        };
        cp.setTextSize(ts);
        for (int i = 0; i < 3; i++) {
            cp.setStyle(Paint.Style.FILL); cp.setColor(0xFF2A2A36);
            cv.drawRoundRect(rowRect[i], ts * 0.4f, ts * 0.4f, cp);
            cp.setStyle(Paint.Style.STROKE); cp.setColor(0x55FFFFFF); cp.setStrokeWidth(2f);
            cv.drawRoundRect(rowRect[i], ts * 0.4f, ts * 0.4f, cp);
            cp.setStyle(Paint.Style.FILL); cp.setColor(0xFFE8E8EE);
            cv.drawText(rows[i], rowRect[i].left + ts * 0.6f,
                    rowRect[i].centerY() + ts / 3, cp);
        }
        // dica
        cp.setColor(0x99FFFFFF); cp.setTextSize(ts * 0.8f);
        String hint = "toque fora pra fechar";
        cv.drawText(hint, (panel.left + panel.right) / 2 - cp.measureText(hint) / 2,
                panel.bottom - (panel.bottom - panel.top) * 0.06f, cp);
    }

    private void drawControls(Canvas cv) {
        if (leftShader == null) return; // layout ainda não rodou
        if (controlsShown()) {
            drawStick(cv, leftCx, leftCy, leftDx, leftDy, leftPtr >= 0, leftShader);
            drawStick(cv, rightCx, rightCy, rightDx, rightDy, rightPtr >= 0, rightShader);
            for (int i = 0; i < 4; i++) drawFace(cv, i);
            drawIconButton(cv, 0);
            drawIconButton(cv, 1);
        }
        drawGear(cv);
        if (settingsOpen) drawSettings(cv);
    }

    // ---------- hit-testing ----------
    private boolean inCircle(float x, float y, float cx, float cy, float r) {
        float dx = x - cx, dy = y - cy; return dx * dx + dy * dy <= r * r;
    }
    private static boolean inStick(float x, float y, float cx, float cy, float br) {
        float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= (br * 1.35f) * (br * 1.35f);
    }
    private int menuIndexAt(float x, float y) {
        for (int i = 0; i < 2; i++) if (inCircle(x, y, mbx[i], mby[i], mbr)) return i;
        return -1;
    }
    private int faceIndexAt(float x, float y) {
        for (int i = 0; i < 4; i++) if (inCircle(x, y, fbx[i], fby[i], faceRad)) return i;
        return -1;
    }
    private int settingsRowAt(float x, float y) {
        for (int i = 0; i < 3; i++) if (rowRect[i].contains(x, y)) return i;
        return -1;
    }

    // ---------- atualização dos sticks (por FUNÇÃO) ----------
    private boolean slotIsLook(boolean leftSlot) { return leftSlot ? lookOnLeft : !lookOnLeft; }

    private void updateSlot(boolean leftSlot, float x, float y) {
        float cx = leftSlot ? leftCx : rightCx, cy = leftSlot ? leftCy : rightCy;
        float dx = x - cx, dy = y - cy;
        float len = (float) Math.hypot(dx, dy);
        if (len > stickBr) { dx = dx / len * stickBr; dy = dy / len * stickBr; }
        if (leftSlot) { leftDx = dx; leftDy = dy; } else { rightDx = dx; rightDy = dy; }
        float nx = dx / stickBr, ny = dy / stickBr;
        boolean up = ny < -DEADZONE, dn = ny > DEADZONE, l = nx < -DEADZONE, r = nx > DEADZONE;
        if (slotIsLook(leftSlot)) setTouchLook(up, dn, l, r);
        else                      setTouchMove(up, dn, l, r);
    }
    private void releaseSlot(boolean leftSlot) {
        if (leftSlot) { leftDx = leftDy = 0; } else { rightDx = rightDy = 0; }
        if (slotIsLook(leftSlot)) setTouchLook(false, false, false, false);
        else                      setTouchMove(false, false, false, false);
    }

    // --- mover/strafe ---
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

    // --- olhar/virar+mirar ---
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

    // ---------- ajustes ----------
    private void toggleRow(int i) {
        if (i == 0) lookOnLeft = !lookOnLeft;
        else if (i == 1) diamondRight = !diamondRight;
        else hideTouch = !hideTouch;
        prefs.edit().putBoolean("lookLeft", lookOnLeft)
                    .putBoolean("diamondRight", diamondRight)
                    .putBoolean("hide", hideTouch).apply();
        layoutControls(getWidth(), getHeight());
    }

    private void refreshGamepad() {
        boolean found = false;
        try {
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice d = InputDevice.getDevice(id);
                if (d != null && !d.isVirtual() && isGamepad(d.getSources())) { found = true; break; }
            }
        } catch (Throwable ignored) {}
        gamepadPresent = found;
    }

    // ===================== TOQUE =====================
    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();

        if (settingsOpen) {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int i = e.getActionIndex();
                float x = e.getX(i), y = e.getY(i);
                int row = settingsRowAt(x, y);
                if (row >= 0) toggleRow(row);
                else if (!panel.contains(x, y) && !inCircle(x, y, gx, gy, gr)) settingsOpen = false;
            }
            return true;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                float x = e.getX(i), y = e.getY(i);
                if (inCircle(x, y, gx, gy, gr)) { gearPressed = true; settingsOpen = true; refreshGamepad(); break; }
                if (!controlsShown()) break;
                if (leftPtr == -1 && inStick(x, y, leftCx, leftCy, stickBr)) { leftPtr = id; updateSlot(true, x, y); }
                else if (rightPtr == -1 && inStick(x, y, rightCx, rightCy, stickBr)) { rightPtr = id; updateSlot(false, x, y); }
                else if (id < pointerFace.length) {
                    int mi = menuIndexAt(x, y);
                    if (mi >= 0) { pointerMenu[id] = mi; mbPressed[mi] = true; key(true, mbKey[mi]); }
                    else {
                        int fi = faceIndexAt(x, y);
                        if (fi >= 0) {
                            // FIRE confirma (Enter) quando em menu.
                            int sc = (fi == 0 && DukeNative.nativeInMenu()) ? DukeNative.SC_ENTER : fbKey[fi];
                            pointerFace[id] = fi; pointerFaceSc[id] = sc;
                            fbPressed[fi] = true; key(true, sc);
                        }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id == leftPtr)  updateSlot(true,  e.getX(i), e.getY(i));
                    if (id == rightPtr) updateSlot(false, e.getX(i), e.getY(i));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                gearPressed = false;
                if (id == leftPtr) { leftPtr = -1; releaseSlot(true); }
                else if (id == rightPtr) { rightPtr = -1; releaseSlot(false); }
                else if (id < pointerFace.length) {
                    int mi = pointerMenu[id];
                    if (mi >= 0) { mbPressed[mi] = false; key(false, mbKey[mi]); pointerMenu[id] = -1; }
                    int fi = pointerFace[id];
                    if (fi >= 0) { fbPressed[fi] = false; key(false, pointerFaceSc[id]); pointerFace[id] = -1; pointerFaceSc[id] = -1; }
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                leftPtr = -1; releaseSlot(true);
                rightPtr = -1; releaseSlot(false);
                gearPressed = false;
                for (int id = 0; id < pointerFace.length; id++) {
                    int fi = pointerFace[id];
                    if (fi >= 0) key(false, pointerFaceSc[id]);
                    pointerFace[id] = -1; pointerFaceSc[id] = -1;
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
            case KeyEvent.KEYCODE_BUTTON_B: return DukeNative.SC_SPACE;  // usar / confirmar menu
            case KeyEvent.KEYCODE_BUTTON_START: return DukeNative.SC_ESC;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BACK: return DukeNative.SC_ENTER;
            case KeyEvent.KEYCODE_DPAD_UP: return DukeNative.SC_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DukeNative.SC_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return DukeNative.SC_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return DukeNative.SC_RIGHT;
            default: return -1;
        }
    }
    @Override public boolean onKeyDown(int kc, KeyEvent e) {
        if (isGamepad(e.getSource()) && e.getRepeatCount() == 0) {
            if (!gamepadPresent) gamepadPresent = true;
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
            if (!gamepadPresent) gamepadPresent = true;
            // analógico esquerdo físico -> mover/strafe (não troca com o toque)
            float lx = axis(e, MotionEvent.AXIS_X), ly = axis(e, MotionEvent.AXIS_Y);
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            if (lx == 0) lx = hx; if (ly == 0) ly = hy;
            setPadMove(ly < -DEADZONE, ly > DEADZONE, lx < -DEADZONE, lx > DEADZONE);
            // analógico direito físico -> olhar (Z=horizontal, RZ=vertical)
            float rx = axis(e, MotionEvent.AXIS_Z), ry = axis(e, MotionEvent.AXIS_RZ);
            setPadLook(ry < -DEADZONE, ry > DEADZONE, rx < -DEADZONE, rx > DEADZONE);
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
