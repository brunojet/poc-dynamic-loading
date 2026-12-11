# Ofuscacao maxima do APK (PoC dynamic loading).
#
# O APK so precisa preservar o CONTRATO com o payload baixado da CDN: o glue
# (dex separado) implementa com.poc.dynload.GamePayload e o PayloadLoader faz
# cast p/ essa interface e chama getView(). Se o R8 renomear a interface ou o
# metodo, o cast/chamada em runtime quebram. Entao so isto fica intacto:
-keep interface com.poc.dynload.GamePayload { *; }

# MenuActivity (entrada no manifest) ja e preservada pelas regras que o AGP
# gera do AndroidManifest; o resto (PayloadLoader: AES, download, DexClassLoader)
# o R8 pode renomear/inlinar a vontade -> e justamente o que queremos ofuscar.

# O glue referencia a classe por nome via string literal ("com.poc.dynload.DoomView"),
# que o R8 nao toca; a classe nem existe no APK, entao nada a manter aqui.

-dontwarn **
