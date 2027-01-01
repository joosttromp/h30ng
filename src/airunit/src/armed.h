// Is the aircraft armed? Read from the MAVLink heartbeat of the flight controller that passes by on the serial ports. Never sends anything.
#ifndef ARMED_H
#define ARMED_H
#include <stdint.h>
#include <stdbool.h>
enum { A_UNKNOWN, A_DISARMED, A_ARMED };
typedef struct { uint8_t f[40]; uint8_t n; } mav_t;          // one per serial port
/** One byte from the flight controller. Returns the new state, or [old]: armed stays armed when MAVLink stops. */
int armed_byte(mav_t *m, uint8_t b, int old);
#endif
