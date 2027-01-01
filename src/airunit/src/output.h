// Which port does what: output to the flight controller and the two free serial ports
#ifndef OUTPUT_H
#define OUTPUT_H
#include "settings.h"
#include "radio.h"
extern const uint32_t SPEED[SPEEDS];
void output_start(const settings_t *s);
/** Every pass: changes the output when asked for and the ports are quiet, and sends the sticks. */
void output_poll(const settings_t *s, sticks_t *st, const link_t *l, uint32_t now);
/** Serial 0 (0) or serial 1 (1) with the speed of the settings. */
void serial_open(const settings_t *s, int n);
/** Serial 1 belongs to CRSF, or is about to: network data must stay off it. */
bool serial1_taken(const settings_t *s);
/** The NC plug is in use for CRSF. */
bool nc_in_use(void);
#endif
