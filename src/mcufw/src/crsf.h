/* CRSF RC_CHANNELS_PACKED frame (TBS CRSF spec): [sync][len 24][type 0x16][22 bytes 16 x 11 bit LSB first][crc8 0xD5].
 * Pure C, host-tested (test/test_crsf.c). */
#ifndef CRSF_H
#define CRSF_H
#include <stdint.h>

#define CRSF_FRAME_LEN 26
#define CRSF_SYNC_MODULE 0xEE      /* address of a TX module (what radios send to their module) */

uint8_t crsf_crc8(const uint8_t *p, int n);
/* us -> CRSF ticks as the stock 11-bit buffer did: (us - 900) * 8 / 5 + 32 (1500 us = 992), clamped 0..2047 */
uint16_t crsf_ticks(uint16_t us);
void crsf_build(const uint16_t us[16], uint8_t f[CRSF_FRAME_LEN]);

/* Built-in Skydroid radio frame (stock firmware, USART1 TX on PA9, 115200 8N1, every 10 ms):
 * [0xFC][0xB1][0x16][22 bytes: 16 x 11 bit LSB first][CRC-16/XMODEM of the 22 bytes, big-endian]. Channel value
 * = the stock 11-bit buffer = CRSF ticks + 10 (1500 us = 1002), clamped 0..2047. */
#define SKY_FRAME_LEN 27
uint16_t sky_crc16(const uint8_t *p, int n);
void sky_build(const uint16_t us[16], uint8_t f[SKY_FRAME_LEN]);

/* ---- two-way CRSF on the jack (fw 0.9): frames from the module, frame queues for the Lua host on Android ----
 * Frame = [addr][len = type + payload + crc][type][payload][crc8 over type+payload]; total = len + 2 <= 64. */
#define CRSF_MAXF        64
#define CRSF_ADDR_RADIO  0xEA      /* the radio (what modules send to) */
#define CRSF_ADDR_SYNC   0xC8
#define CRSF_LINK_STATS  0x14

typedef struct { uint8_t pos; uint8_t f[CRSF_MAXF]; } crsf_rx_t;
void crsf_rx_reset(crsf_rx_t *r);
/* feed one byte from the module; returns the frame length when r->f holds a complete frame with a good CRC,
 * -1 for a complete frame with a bad CRC, 0 otherwise */
int crsf_rx_byte(crsf_rx_t *r, uint8_t b);
/* frame check: length byte consistent with n, 2 <= len <= 62, CRC good */
int crsf_frame_ok(const uint8_t *f, int n);
/* telemetry sensor types (GPS, battery, link stats, attitude...): EdgeTX keeps these away from Lua */
int crsf_is_sensor(uint8_t type);
/* frames Android may send to the module: to the module (0xEE) or sync (0xC8), type >= 0x28 (parameters, commands,
 * mLRS 0x81), never RC channels */
int crsf_tx_allowed(const uint8_t *f, int n);

/* Timing request from the module (0x3A, subtype 0x10; "CRSF shot", EdgeTX "module sync"): the interval it wants between
 * our frames and how early (+) or late (-) they arrive, both in 0.1 us. Returns 1 and whole us, 0 for other frames. */
int crsf_timing(const uint8_t *f, int n, uint32_t *interval_us, int32_t *offset_us);
/* As EdgeTX: next frame interval = the wanted one + what is left of the offset, within 850..50000 us; *lag keeps the rest. */
#define CRSF_MIN_US 850
#define CRSF_MAX_US 50000
uint32_t crsf_next_interval(uint32_t interval_us, int32_t *lag);
/* Our clock (internal oscillator, up to a few % off) against the module's: an offset that comes back after it was corrected is
 * drift. Learned in ppm (+ = we run fast) from the offset built up in elapsed_ms; below 2000 us an offset is ambiguous (fast or
 * slow by a whole interval), so there it only refines what was learned at a lower rate; crsf_drift = us to add to this interval. */
#define CRSF_PPM_MAX 30000
int32_t crsf_learn(int32_t ppm, uint32_t interval_us, int32_t offset_us, uint32_t elapsed_ms);
int32_t crsf_drift(uint32_t interval_us, int32_t ppm, int32_t *rest);

#define CRSF_QN 8
typedef struct {
    volatile uint8_t head, tail;   /* head written by the producer, tail by the consumer */
    uint8_t drops;
    uint8_t len[CRSF_QN];
    uint8_t f[CRSF_QN][CRSF_MAXF];
} crsf_q_t;
int crsf_q_count(const crsf_q_t *q);
int crsf_q_put(crsf_q_t *q, const uint8_t *f, int n);     /* 1 ok, 0 full (drops++) */
int crsf_q_get(crsf_q_t *q, uint8_t *out);                /* frame length, 0 if empty */
int crsf_q_peek_len(const crsf_q_t *q);                   /* length of the next frame, 0 if empty */

#endif
