/* Lean build: no AAC decoder. spa103_codec_for_index() treats a NULL codec as "cannot play that index". */
#include "apac_codec_loader.h"
const spa_apac_codec_api_t *spa_aac_codec_api(void) { return 0; }
