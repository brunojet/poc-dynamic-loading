package com.poc.dynload;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.List;

/**
 * Casca/launcher (portrait) da PoC. O APK NÃO contém jogo nenhum — nem código
 * (.so/classes), nem dados (WAD/PAK/GRP). Ao abrir, baixa o catálogo da CDN e
 * monta o MENU. Ao tocar num jogo, o PayloadLoader baixa o manifesto daquele
 * jogo + só os artefatos que mudaram (cache por hash), carrega via
 * DexClassLoader e só então a tela gira para landscape e o jogo aparece.
 *
 * O ponto da PoC: adicionar uma linha no catalog.json faz um jogo novo
 * aparecer no menu — sem reinstalar, sem reassinar. O app aprovado é só um
 * catálogo reconfigurável remotamente.
 */
public class MenuActivity extends Activity {

    // paleta (dark + acento vermelho->laranja)
    private static final int BG_TOP   = 0xFF1A1725;
    private static final int BG_BOT   = 0xFF08080C;
    private static final int ACCENT_A = 0xFFE53935;
    private static final int ACCENT_B = 0xFFFF7043;
    private static final int TXT      = 0xFFF5F5F7;
    private static final int TXT_DIM  = 0xFF9A9AA6;

    private LinearLayout list;      // onde entram os botões de jogo
    private TextView status;
    private ProgressBar bar;
    private boolean loading;        // trava cliques durante uma carga

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Edge-to-edge: o gradiente preenche atrás das barras; o conteúdo é
        // recuado pelos insets (ver buildUi) p/ os botões não ficarem sob a barra.
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        setContentView(buildUi());
        loadCatalog();
    }

    private View buildUi() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG_TOP, BG_BOT}));

        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(28), dp(24), dp(28), dp(20));
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Recua o conteúdo pela área das barras (status em cima, navegação
        // embaixo) — assim os botões nunca ficam tapados pela barra inferior.
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int l, t, r, b;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets s = in.getInsets(WindowInsets.Type.systemBars());
                    l = s.left; t = s.top; r = s.right; b = s.bottom;
                } else {
                    l = in.getSystemWindowInsetLeft();  t = in.getSystemWindowInsetTop();
                    r = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom();
                }
                col.setPadding(dp(28) + l, dp(24) + t, dp(28) + r, dp(20) + b);
                return in;
            }
        });

        // emblema
        TextView badge = new TextView(this);
        badge.setText("🕹️");
        badge.setTextSize(46);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{ACCENT_A, ACCENT_B});
        badgeBg.setShape(GradientDrawable.OVAL);
        badge.setBackground(badgeBg);
        col.addView(badge, lp(dp(108), dp(108), dp(28)));

        // título
        TextView title = new TextView(this);
        title.setText("DynLoad Arcade");
        title.setTextColor(TXT);
        title.setTextSize(31);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.02f);
        title.setGravity(Gravity.CENTER);
        col.addView(title, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(22)));

        // subtítulo
        TextView sub = new TextView(this);
        sub.setText("Nenhum jogo está dentro do APK.\nO menu e cada jogo são baixados da CDN.");
        sub.setTextColor(TXT_DIM);
        sub.setTextSize(15);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(dp(4), 1f);
        col.addView(sub, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));

        // chip com o host da CDN
        TextView chip = new TextView(this);
        chip.setText("cdn.brunojet.com.br");
        chip.setTextColor(TXT);
        chip.setTextSize(12);
        chip.setPadding(dp(14), dp(7), dp(14), dp(7));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(0x1AFFFFFF);
        chipBg.setCornerRadius(dp(999));
        chipBg.setStroke(dp(1), 0x33FFFFFF);
        chip.setBackground(chipBg);
        col.addView(chip, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(18)));

        // espaçador flexível
        View spacer = new View(this);
        col.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // lista de jogos (preenchida quando o catálogo chega)
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(0)));

        // status (reaproveitado p/ catálogo e p/ carga do jogo)
        status = new TextView(this);
        status.setTextColor(TXT_DIM);
        status.setTextSize(14);
        status.setGravity(Gravity.CENTER);
        status.setVisibility(View.GONE);
        col.addView(status, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // barra de progresso
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.GONE);
        bar.setProgressTintList(ColorStateList.valueOf(ACCENT_B));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x22FFFFFF));
        col.addView(bar, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(6), dp(12)));

        return root;
    }

    // -------- catálogo --------

    private void loadCatalog() {
        status.setVisibility(View.VISIBLE);
        status.setText("Carregando catálogo…");
        bar.setVisibility(View.VISIBLE);
        bar.setIndeterminate(true);

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<PayloadLoader.GameEntry> games = PayloadLoader.fetchCatalog();
                    runOnUiThread(new Runnable() {
                        @Override public void run() { showCatalog(games); }
                    });
                } catch (final Throwable t) {
                    t.printStackTrace();
                    runOnUiThread(new Runnable() {
                        @Override public void run() { catalogFailed(t); }
                    });
                }
            }
        }, "catalog").start();
    }

    private void showCatalog(List<PayloadLoader.GameEntry> games) {
        status.setVisibility(View.GONE);
        bar.setVisibility(View.GONE);
        list.removeAllViews();
        for (final PayloadLoader.GameEntry g : games) {
            list.addView(gameButton(g));
        }
    }

    private void catalogFailed(Throwable t) {
        bar.setVisibility(View.GONE);
        status.setText("Catálogo falhou: " + t);
        // botão de retry
        list.removeAllViews();
        Button retry = styledButton("TENTAR DE NOVO", true);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadCatalog(); }
        });
        list.addView(retry);
    }

    // -------- um botão de jogo --------

    private Button gameButton(final PayloadLoader.GameEntry g) {
        if (!g.available) {
            Button b = styledButton(g.name + "  ·  em breve", false);
            b.setEnabled(false);
            return b;
        }
        Button b = styledButton(g.name, true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launch(g); }
        });
        return b;
    }

    // Botão no estilo da PoC: gradiente (ativo) ou cinza achatado (indisponível).
    private Button styledButton(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(true);
        b.setTextColor(active ? Color.WHITE : TXT_DIM);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setLetterSpacing(0.08f);
        b.setStateListAnimator(null);
        GradientDrawable bg;
        if (active) {
            bg = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT, new int[]{ACCENT_A, ACCENT_B});
        } else {
            bg = new GradientDrawable();
            bg.setColor(0x14FFFFFF);
            bg.setStroke(dp(1), 0x22FFFFFF);
        }
        bg.setCornerRadius(dp(16));
        b.setBackground(bg);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        p.topMargin = dp(12);
        b.setLayoutParams(p);
        return b;
    }

    // -------- carga de um jogo --------

    private void launch(final PayloadLoader.GameEntry game) {
        if (loading) return;
        loading = true;
        setButtonsEnabled(false);
        status.setVisibility(View.VISIBLE);
        status.setText("Conectando…");
        bar.setVisibility(View.VISIBLE);
        bar.setIndeterminate(true);

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final GamePayload payload = PayloadLoader.load(MenuActivity.this, game, progress);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { showGame(payload); }
                    });
                } catch (final Throwable t) {
                    t.printStackTrace();
                    runOnUiThread(new Runnable() {
                        @Override public void run() { fail(t); }
                    });
                }
            }
        }, "payload-load").start();
    }

    private void setButtonsEnabled(boolean en) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View c = list.getChildAt(i);
            c.setEnabled(en);
            c.setAlpha(en ? 1f : 0.5f);
        }
    }

    private final PayloadLoader.Progress progress = new PayloadLoader.Progress() {
        @Override public void onPhase(final String msg) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    status.setText(msg);
                    if (msg.startsWith("Baixando")) bar.setIndeterminate(true);
                }
            });
        }
        @Override public void onBytes(final long read, final long total) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (total > 0) {
                        int pct = (int) (read * 100 / total);
                        bar.setIndeterminate(false);
                        bar.setProgress(pct);
                        status.setText(status.getText().toString().replaceAll(" \\d+%$", "")
                                + " " + pct + "%");
                    }
                }
            });
        }
    };

    private boolean immersive;

    // Só AGORA gira para landscape — o menu era portrait; o jogo roda deitado.
    private void showGame(GamePayload game) {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(game.getView());
        immersive = true;
        hideSystemBars();  // senão a barra de navegação come FIRE/USE/OK/ESC
    }

    // Fullscreen imersivo: esconde status + navigation bars. Reaparecem só com
    // swipe (transient) e somem de novo -> os controles do jogo ficam livres.
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Ao voltar o foco (ex.: depois de um swipe), re-esconde as barras.
        if (hasFocus && immersive) hideSystemBars();
    }

    private void fail(Throwable t) {
        loading = false;
        bar.setVisibility(View.GONE);
        status.setText("Falhou: " + t);
        setButtonsEnabled(true);
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // LinearLayout.LayoutParams com margem superior.
    private LinearLayout.LayoutParams lp(int w, int h, int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = topMargin;
        return p;
    }
}
