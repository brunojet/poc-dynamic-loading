# Regras de ofuscacao do GLUE (codigo baixado da CDN), aplicadas pelo R8.
#
# O glue e carregado por reflexao e fala com o mundo por 3 superficies que NAO
# podem ser renomeadas; todo o resto (logica do joystick, draw dos controles,
# troca de arma, layout, helpers e campos privados) o R8 renomeia, inlina e
# encolhe -> ofuscacao maxima.

# 1) DoomView: achada por nome ("com.poc.dynload.DoomView") e instanciada via
#    getConstructor(Context) pelo PayloadLoader. getView() (contrato GamePayload)
#    e os callbacks do framework (onTouchEvent, onKeyDown/Up, onGenericMotionEvent,
#    surfaceCreated/Changed/Destroyed, run) sao chamados por nome pelo Android ->
#    mantem nome. Privados ficam ofuscados.
-keep class com.poc.dynload.DoomView {
    public <init>(android.content.Context);
    public *;
    protected *;
}

# 2) DoomNative: os nomes JNI (Java_com_poc_dynload_DoomNative_*) tem que casar
#    com os simbolos da .so, entao a classe e seus metodos nativos ficam intactos.
-keep class com.poc.dynload.DoomNative { *; }

-dontwarn **
