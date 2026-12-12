// Acessor próprio (NÃO patcha o engine): expõe se o jogo está num menu.
// Compilado junto da lib, com -I$JFD/src, então enxerga o player_struct.
// Usado pelo glue pra fazer o botão FIRE confirmar (Enter) quando em menu.
#include "duke3d.h"

int android_in_menu(void)
{
    return (ps[myconnectindex].gm & MODE_MENU) ? 1 : 0;
}
