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
 * Launcher da fase 2: um "menu" inócuo. O APK não contém o jogo —
 * nem no classes.dex, nem (na versão pura) em jniLibs. Ao tocar no botão,
 * o PayloadLoader decripta/extrai/carrega e o Doom aparece.
 */
public class MenuActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("PoC — carga dinâmica\n(APK não contém o jogo)");
        title.setGravity(Gravity.CENTER);
        title.setTextSize(18);

        Button btn = new Button(this);
        btn.setText("Carregar payload");
        btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchPayload(); }
        });

        root.addView(title);
        root.addView(btn);
        setContentView(root);
    }

    private void launchPayload() {
        try {
            GamePayload game = PayloadLoader.load(this);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setContentView(game.getView());
        } catch (Throwable t) {
            t.printStackTrace();
            Toast.makeText(this, "Falhou: " + t, Toast.LENGTH_LONG).show();
        }
    }
}
