// Chip start, clock, time, pins, watchdog
#ifndef BOARD_H
#define BOARD_H
#include <stdint.h>
#include <stdbool.h>
void board_init(void);
/** Milliseconds since the start. Must be called at least every 6 s. */
uint32_t ms(void);
void pin(uint32_t gpio, int n, int mode);
void watchdog_start(void);
void watchdog_feed(void);
void __attribute__((noreturn)) restart(void);
void led(bool on);
/** SET button or KEY plug. */
bool button(void);
#endif
