/* Telemetry from the module on the jack (fw 0.11): the latest frame per CRSF type plus a short ring for ArduPilot
 * passthrough (0x80: every frame carries other packets, texts come in pieces). RAM only, nothing is logged.
 * The chip does not interpret values: a reader sends the last sequence number it saw and gets every newer frame.
 * Pure C, host-tested (test/test_telem.c). */
#ifndef TELEM_H
#define TELEM_H
#include <stdint.h>
#include "crsf.h"

#define TELEM_TYPES 18             /* one slot per frame type; when full the longest unused one is replaced */
#define TELEM_RING  8              /* last passthrough frames */
#define TELEM_RING_MAX_MS 2000     /* older ones are not returned (events, not state) */

typedef struct {
    uint32_t seq;                  /* 0 = empty */
    uint32_t ms;                   /* arrival */
    uint8_t count;                 /* frames of this type, wraps: the reader gets the rate from it */
    uint8_t len;
    uint8_t f[CRSF_MAXF];
} telem_slot_t;

typedef struct {
    uint32_t seq;                  /* of the newest frame */
    uint8_t ring_pos, ring_count;
    telem_slot_t s[TELEM_TYPES + TELEM_RING];     /* types first, then the ring */
} telem_t;

/* where a good frame from the module goes: 1 telemetry, 0 Lua queue, -1 nowhere (MAVLink envelope) */
int telem_class(const uint8_t *f, int n);
void telem_put(telem_t *t, const uint8_t *f, int n, uint32_t now);
const telem_slot_t *telem_find(const telem_t *t, uint8_t type);   /* latest frame of a type, NULL if none */
/* Frames newer than since, oldest first, as {age in 20 ms (255 = 5.1 s or more), count, frame}. Returns the bytes written
 * (<= max); *last = sequence number to pass next time; *more = 1 when newer frames did not fit. A since from before a
 * restart (larger than the newest number) reads everything. */
int telem_read(const telem_t *t, uint32_t since, uint32_t now, uint8_t *out, int max, uint32_t *last, uint8_t *more);

#endif
