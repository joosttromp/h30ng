// Serial ports <-> network. Serial 0: TCP and UDP 14550, serial 1: 14551. NC plug: only to the H30, UDP 14552 (telemetry of the flight controller).
// Every connection gets all data. One that reads too slowly loses data without holding up the others.
#ifndef BRIDGE_H
#define BRIDGE_H
#include "settings.h"
void bridge_start(void);
void bridge_poll(const settings_t *s, uint32_t now);
/** Port n (0, 1, 2 = NC plug) was set up again: everybody goes on with new data. */
void bridge_flush(int n);
/** From the MAVLink that passes by: armed.h. */
int bridge_armed(void);
typedef struct { uint32_t rx, tx, lost_slow, lost_full; } bridge_count_t;      // bytes; lost: reader too slow, serial port too slow
extern bridge_count_t bridge_count[3];
#endif
