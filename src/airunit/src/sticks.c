#include "sticks.h"
uint16_t crc16(const uint8_t *p, unsigned n) {
    uint16_t c = 0;
    while (n--) { c ^= (uint16_t)(*p++ << 8); for (int i = 0; i < 8; i++) c = (uint16_t)(c & 0x8000 ? c << 1 ^ 0x1021 : c << 1); }
    return c;
}
uint8_t crc8(const uint8_t *p, unsigned n) {
    uint8_t c = 0;
    while (n--) { c ^= *p++; for (int i = 0; i < 8; i++) c = (uint8_t)(c & 0x80 ? c << 1 ^ 0xD5 : c << 1); }
    return c;
}
// Frame: FC B1 16, 22 bytes channels, CRC-16 of those 22, high byte first
static bool fits(const uint8_t *r, unsigned n) {
    static const uint8_t head[3] = {0xFC, 0xB1, 22};
    for (unsigned i = 0; i < n && i < 3; i++) if (r[i] != head[i]) return false;
    return true;
}
void sticks_byte(sticks_t *s, uint8_t b, uint32_t now) {
    s->rx[s->n++] = b;
    if (s->n == sizeof s->rx && fits(s->rx, 3)) {
        if (crc16(s->rx + 3, 22) == (uint16_t)(s->rx[25] << 8 | s->rx[26])) {
            for (int i = 0; i < 22; i++) s->ch[i] = s->rx[3 + i];
            uint32_t g = s->have ? now - s->at : 0; if (g > s->gap) { s->gap = g; s->gap_at = now; } if (g > 100) s->gaps++;
            sticks_quality(s, now); s->per[s->slot % 11]++;
            s->have = s->fresh = true; s->at = now; s->good++; s->n = 0; return;
        }
        s->bad++;
        goto next;                        // a damaged frame may hide the start of a good one: look on inside it
    }
    if (fits(s->rx, s->n)) return;
next:
    do { s->n--; for (unsigned i = 0; i < s->n; i++) s->rx[i] = s->rx[i + 1]; } while (s->n && !fits(s->rx, s->n));
}
unsigned sticks_quality(sticks_t *s, uint32_t now) {
    uint32_t t = now / 100; if (t - s->slot > 11) s->slot = t - 11;
    while (s->slot != t) s->per[++s->slot % 11] = 0;
    unsigned n = 0; for (unsigned i = 1; i <= 10; i++) n += s->per[(s->slot + i) % 11];
    return n > 100 ? 100 : n;
}
unsigned crsf_link(uint8_t r1, uint8_t r2, unsigned q, int8_t snr, uint8_t ant, uint8_t *o) {
    const uint8_t f[13] = { 0xC8, 12, 0x14, r1, r2, (uint8_t)q, (uint8_t)snr, ant, 2, 0, 0, 0, 0 };      // 2 = the fast mode of CRSF; power of the H30 and the other direction: not known here
    for (int i = 0; i < 13; i++) o[i] = f[i];
    o[13] = crc8(o + 2, 11); return LINK_LEN;
}
bool sticks_lost(const sticks_t *s, uint32_t now) { return !s->have || now - s->at >= FAILSAFE_MS; }

static unsigned crsf(const sticks_t *s, uint8_t *o) {
    uint32_t in = 0, out = 0; int ib = 0, ob = 0; const uint8_t *p = s->ch; uint8_t *q = o + 3;
    o[0] = 0xC8; o[1] = 24; o[2] = 0x16;
    for (int c = 0; c < CHANNELS; c++) {
        while (ib < 11) { in |= (uint32_t)*p++ << ib; ib += 8; }
        uint32_t v = in & 0x7FF; in >>= 11; ib -= 11; v = v > 10 ? v - 10 : 0;
        out |= v << ob; ob += 11;
        while (ob >= 8) { *q++ = (uint8_t)out; out >>= 8; ob -= 8; }
    }
    o[25] = crc8(o + 2, 23); return CRSF_LEN;
}
unsigned sticks_send(sticks_t *s, uint8_t output, uint32_t now, uint8_t *o) {
    if (!s->have) return 0;                                  // nothing before the first good frame, as Skydroid's
    if (output != OUT_SBUS) {                                // CRSF: only new frames. Silence tells the flight controller that the link is gone
        if (!s->fresh) return 0;
        s->fresh = false; s->sent = now; return crsf(s, o);
    }
    if (!s->fresh && now - s->sent < SBUS_REPEAT_MS) return 0;
    s->fresh = false; s->sent = now;
    uint32_t age = now - s->at;
    o[0] = 0x0F; for (int i = 0; i < 22; i++) o[1 + i] = s->ch[i];
    o[23] = (uint8_t)((age >= FRAME_LOST_MS ? 4 : 0) | (age >= FAILSAFE_MS ? 8 : 0)); o[24] = 0;
    return SBUS_LEN;
}
