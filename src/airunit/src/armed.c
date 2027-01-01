#include "armed.h"
static uint16_t x25(const uint8_t *p, unsigned n) {
    uint16_t c = 0xFFFF;
    for (unsigned i = 0; i <= n; i++) { uint8_t t = (uint8_t)((i < n ? p[i] : 50) ^ c); t ^= (uint8_t)(t << 4); c = (uint16_t)(c >> 8 ^ t << 8 ^ t << 3 ^ t >> 4); }      // 50: fixed extra byte of the heartbeat
    return c;
}
// MAVLink 1: FE len seq sys comp 00; MAVLink 2: FD len flags flags seq sys comp 00 00 00. Heartbeat: 9 bytes
static bool fits(const uint8_t *f, unsigned n) {
    bool two = f[0] == 0xFD; if (!two && f[0] != 0xFE) return false;
    if (n > 1 && f[1] != 9) return false;
    if (two) { for (unsigned i = 7; i < n && i < 10; i++) if (f[i]) return false; return true; }
    return n < 6 || f[5] == 0;
}
int armed_byte(mav_t *m, uint8_t b, int old) {
    m->f[m->n++] = b;
    while (m->n && !fits(m->f, m->n)) { m->n--; for (unsigned i = 0; i < m->n; i++) m->f[i] = m->f[i + 1]; }
    unsigned h = m->f[0] == 0xFD ? 10 : 6; if (m->n < h + 11) return old;
    const uint8_t *p = m->f + h; uint16_t c = x25(m->f + 1, h - 1 + 9); uint8_t comp = m->f[h == 10 ? 6 : 4];
    if (c == (p[9] | p[10] << 8)) { m->n = 0; return p[5] != 8 && p[4] != 6 && comp == 1 ? (p[6] & 0x80 ? A_ARMED : A_DISARMED) : old; }      // not from a ground station or a gimbal
    do { m->n--; for (unsigned i = 0; i < m->n; i++) m->f[i] = m->f[i + 1]; } while (m->n && !fits(m->f, m->n));
    return old;
}
