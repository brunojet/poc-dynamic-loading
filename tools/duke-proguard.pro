# Regras de ofuscacao do GLUE do Duke (codigo baixado da CDN), aplicadas pelo R8.
# Mesma logica do glue-proguard.pro do Doom: so 3 superficies nao podem ser
# renomeadas; o resto o R8 ofusca/encolhe.

# DukeView: instanciada via getConstructor(Context) pelo PayloadLoader e seus
# callbacks do framework sao chamados por nome -> mantem nome. Privados ofuscados.
-keep class com.poc.dynload.DukeView {
    public <init>(android.content.Context);
    public *;
    protected *;
}

# DukeNative: nomes JNI (Java_com_poc_dynload_DukeNative_*) tem que casar com os
# simbolos da .so -> classe e metodos nativos intactos.
-keep class com.poc.dynload.DukeNative { *; }

-dontwarn **
