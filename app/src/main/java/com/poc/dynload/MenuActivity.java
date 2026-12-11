package com.poc.dynload;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Launcher da fase 3: um "menu" inócuo. O APK não contém o jogo — nem o
 * classes.dex do jogo, nem a .so. Ao tocar no botão, o PayloadLoader BAIXA
 * o payload.enc da CDN, decripta/extrai/carrega e o Doom aparece.
 */
public class MenuActivity extends Activity {

    private Button btn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("PoC — carga dinâmica (fase 3)\njogo baixado da CDN, não está no APK");
        title.setGravity(Gravity.CENTER);
        title.setTextSize(18);

        btn = new Button(this);
        btn.setText("Baixar da CDN e carregar");
        btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchPayload(); }
        });

        root.addView(title);
        root.addView(btn);
        setContentView(root);
    }

    private void launchPayload() {
        // Download HTTP NÃO pode rodar na UI thread (NetworkOnMainThreadException).
        // Baixa/decripta/extrai/carrega num worker; só o setContentView volta à UI.
        btn.setEnabled(false);
        btn.setText("Baixando da CDN…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final GamePayload game = PayloadLoader.load(MenuActivity.this);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                            setContentView(game.getView());
                        }
                    });
                } catch (final Throwable t) {
                    t.printStackTrace();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            btn.setEnabled(true);
                            btn.setText("Baixar da CDN e carregar");
                            Toast.makeText(MenuActivity.this, "Falhou: " + t, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "payload-load").start();
    }
}
