package com.poc.dynload;

import android.view.View;

/**
 * Contrato mínimo entre o app (loader) e o payload carregado dinamicamente.
 *
 * Fica NO APP (classloader pai). O payload — carregado via DexClassLoader —
 * implementa esta interface, então o loader fala com ele sem nenhuma
 * dependência de compilação com as classes do jogo.
 */
public interface GamePayload {
    /** A View do jogo, pronta pra setContentView. */
    View getView();
}
