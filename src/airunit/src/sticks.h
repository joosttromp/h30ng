// Sticks: frames from the radio -> SBUS or CRSF for the flight controller. No hardware in here, so all of it is tested on the PC.
#ifndef STICKS_H
#define STICKS_H
#include <stdint.h>
#include <stdbool.h>
enum { OUT_SBUS, OUT_CRSF_NC, OUT_CRSF_S1, OUT_COUNT };      // the values are stored in flash: never renumber
enum { SBUS_LEN = 25, CRSF_LEN = 26, CHANNELS = 16 };
enum { SBUS_REPEAT_MS = 15,       // no new stick frame for this long: send the last one again, flight controllers expect a steady stream
       FRAME_LOST_MS = 25,        // SBUS "frame lost" flag. The radio brings a frame every 10 ms, now and then after 24
       FAILSAFE_MS = 500 };       // SBUS failsafe flag
typedef struct {
    uint8_t rx[27]; uint8_t n;            // frame being received
    uint8_t ch[22];                       // last good one: 16 x 11 bit, CRSF value + 10
    bool have, fresh; uint32_t at, sent;  // ms of the last good frame, of the last one sent
    uint32_t good, bad;                   // counters
    uint32_t gap, gap_at, gaps;           // longest time between two good frames, when it ended (ms), how many were over 100 ms
    uint8_t per[11]; uint32_t slot;       // good frames per tenth of a second: ten whole ones and the present one
} sticks_t;
uint16_t crc16(const uint8_t *p, unsigned n);                // XMODEM
uint8_t crc8(const uint8_t *p, unsigned n);                  // DVB-S2, as CRSF uses
/** One byte from the radio. */
void sticks_byte(sticks_t *s, uint8_t b, uint32_t now);
/** Call in every pass while the output is free. Writes the frame to send to [o] (CRSF_LEN bytes) and returns its length, 0 = nothing now. */
unsigned sticks_send(sticks_t *s, uint8_t output, uint32_t now, uint8_t *o);
/** Stick frames that came in during the last second, at most 100 (the H30 sends 100): link quality in %. */
unsigned sticks_quality(sticks_t *s, uint32_t now);
/** CRSF link statistics for the flight controller: -dBm per antenna, quality, SNR, antenna in use. Returns the length. */
enum { LINK_LEN = 14 };
unsigned crsf_link(uint8_t rssi1, uint8_t rssi2, unsigned quality, int8_t snr, uint8_t antenna, uint8_t *o);
/** No good frame for FAILSAFE_MS, or never one. */
bool sticks_lost(const sticks_t *s, uint32_t now);
#endif
