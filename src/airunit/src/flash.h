// The chip's flash as settings.c wants it, and the one page shared with Skydroid's bootloader
#ifndef FLASH_H
#define FLASH_H
#include "settings.h"
extern const flash_if FLASH;
/** Settings at the start: ours, or else taken over from Skydroid's firmware or the test firmware, or else the defaults. */
void settings_start(settings_t *s);
/** Words in Skydroid's page: own address, update flag. The bootloader reads them too. */
enum { SKY_IP = 8, SKY_UPDATE = 11, SKY_WORDS = 12 };
uint32_t sky_get(int i);
bool sky_set(int i, uint32_t v);
/** Own address, first byte first in memory. */
uint32_t own_ip(void);
#endif
