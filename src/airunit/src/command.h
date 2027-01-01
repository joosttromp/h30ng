// Commands over UDP 1901, the protocol of Skydroid's tool: "fengyingdianzi:", command, length, data, xor of everything before
#ifndef COMMAND_H
#define COMMAND_H
#include "settings.h"
#define VERSION "H30NG 0.8"                                  // with the name: Skydroid's bootloader answers "1.0", its firmware "1.19"
typedef struct { uint32_t pass, pass_at, cause, from; } health_t;            // longest pass of the loop (ms), when; reason of the last start (chip register), counting since (ms)
/** [st], [h]: counters for "H30STAT?"; "H30STAT=0" sets them to zero. */
void command_start(settings_t *s, sticks_t *st, health_t *h);
/** Later answer, to whoever asked (radio). */
void command_answer(uint8_t cmd, const char *text);
/** Every pass: restarts when a command asked for it, after its answer has left. */
void command_poll(uint32_t now);
#endif
