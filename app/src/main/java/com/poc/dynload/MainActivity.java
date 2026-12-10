package com.poc.dynload;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

/**
 * FASE 1: sobe o jogo "normal" (lib em jniLibs, WAD em assets).
 * Nas fases 2/3 esta Activity vira um menu que baixa/extrai o payload
 * e carrega o DoomView via DexClassLoader — o DoomView em si NÃO muda.
 */
public class MainActivity extends Activity {

    private DoomView view;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // tela cheia / imersivo
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
              | View.SYSTEM_UI_FLAG_FULLSCREEN
              | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
              | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
              | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
              | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        view = new DoomView(this);
        setContentView(view);
    }
}
