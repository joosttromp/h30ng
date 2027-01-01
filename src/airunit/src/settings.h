// Settings in flash that survive a power cut at any moment. The flash itself comes in as functions, so a cut can be tried at every single step.
#ifndef SETTINGS_H
#define SETTINGS_H
#include <stdint.h>
#include <stdbool.h>
#include "sticks.h"                                         // OUT_...
enum { SPEEDS = 10 };                                         // number of speeds of the serial ports, see output.c
typedef struct {
    uint8_t output, speed[2], spare0;     // OUT_...; speed index of serial 0 and 1, Skydroid's numbering
    uint8_t spare1[8];                    // (own address: in the page shared with the bootloader, flash.c)
    char spare2[16];
    char goal[16];                        // pairing key the radio must get, while a pairing is busy (radio.c); empty = none
    uint8_t spare[4];
} settings_t;                             // 48 bytes; new fields only out of the spare bytes, 0 = not set
/** page 0: main (survives an update by the bootloader), page 1: spare, only used while the main one is erased. false = failed. */
typedef struct { bool (*erase)(int page); bool (*write)(int page, unsigned offset, const uint32_t *w, unsigned words); const uint8_t *(*at)(int page); } flash_if;
enum { PAGE_SIZE = 2048, RECORD = 64 };
/** The newest good settings. false = none: [s] untouched. */
bool settings_load(const flash_if *f, settings_t *s);
/** true = stored and read back (also when nothing had changed). On false the old settings are still there. */
bool settings_save(const flash_if *f, const settings_t *s);
#endif
