#include "sticks.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static int fails; static void check(int ok, const char *n) { if (!ok) { printf("FAIL %s\n", n); fails++; } }
static void make(uint8_t *f, const unsigned *v) { memset(f, 0, 27); f[0] = 0xFC; f[1] = 0xB1; f[2] = 22;
    for (int i = 0; i < 16; i++) for (int b = 0; b < 11; b++) if (v[i] >> b & 1) f[3 + (i * 11 + b) / 8] |= (uint8_t)(1 << (i * 11 + b) % 8);
    uint16_t c = crc16(f + 3, 22); f[25] = (uint8_t)(c >> 8); f[26] = (uint8_t)c; }
static unsigned get(const uint8_t *p, int i) { unsigned v = 0; for (int b = 0; b < 11; b++) v |= (unsigned)(p[(i * 11 + b) / 8] >> (i * 11 + b) % 8 & 1) << b; return v; }
int main(void) {
    check(crc16((const uint8_t *)"123456789", 9) == 0x31C3, "crc16"); check(crc8((const uint8_t *)"123456789", 9) == 0xBC, "crc8");
    srand(1); sticks_t s = {0}; uint8_t f[27], o[32]; unsigned v[16]; uint32_t t = 4294967000u;      // the ms counter overflows during the test
    check(sticks_lost(&s, t) && !sticks_send(&s, OUT_SBUS, t, o) && !sticks_send(&s, OUT_CRSF_S1, t, o), "silent before the first frame");
    // good frames between random bytes, damaged frames and pieces of frames: every good one is found, never a wrong value
    unsigned sent = 0, found = 0;
    for (int k = 0; k < 200000; k++) {
        for (int i = 0; i < 16; i++) v[i] = (unsigned)rand() & 2047;
        make(f, v); int what = rand() % 6;
        if (what == 0) for (int n = rand() % 40; n--;) sticks_byte(&s, (uint8_t)rand(), t);
        if (what == 1) { uint8_t g[27]; memcpy(g, f, 27); g[3 + rand() % 24] ^= (uint8_t)(1 << rand() % 8); for (int i = 0; i < 27; i++) sticks_byte(&s, g[i], t); }
        if (what == 2) for (int i = 0, n = rand() % 27; i < n; i++) sticks_byte(&s, f[i], t);
        if (what == 3) { sticks_byte(&s, 0xFC, t); if (rand() & 1) sticks_byte(&s, 0xB1, t); }
        s.fresh = false; uint32_t g0 = s.good; for (int i = 0; i < 27; i++) sticks_byte(&s, f[i], t);
        sent++; t += 10;
        if (s.good == g0) { for (int i = 0; i < 27; i++) sticks_byte(&s, f[i], t); }                  // random bytes looked like a head: the next frame repairs it
        else found++;
        check(s.fresh && !memcmp(s.ch, f + 3, 22), "values equal");
        uint8_t out = (uint8_t)(rand() % 3); unsigned n = sticks_send(&s, out, t, o);
        if (out == OUT_SBUS) { check(n == 25 && o[0] == 0x0F && o[24] == 0 && o[23] == 0, "sbus"); for (int i = 0; i < 16; i++) check(get(o + 1, i) == v[i], "sbus channel"); }
        else { check(n == 26 && o[0] == 0xC8 && o[1] == 24 && o[2] == 0x16 && o[25] == crc8(o + 2, 23), "crsf"); for (int i = 0; i < 16; i++) check(get(o + 3, i) == (v[i] > 10 ? v[i] - 10 : 0), "crsf channel"); }
        check(!sticks_send(&s, out, t, o), "sent once");
        if (fails > 5) return 1;
    }
    check(found == sent, "every good frame found at once"); printf("frames %u, found at once %u, damaged %u\n", sent, found, s.bad);
    // link loss, ms by ms
    for (int out = 0; out < 3; out++) {
        make(f, v); for (int i = 0; i < 27; i++) sticks_byte(&s, f[i], t);
        check(sticks_send(&s, (uint8_t)out, t, o) > 0, "sent at once, no fixed cycle"); uint32_t t0 = t; int lostAt = -1, fsAt = -1, n = 0; uint32_t last = t, gap = 0;
        while (t - t0 < 3000) { t++; if (sticks_send(&s, (uint8_t)out, t, o)) { n++; if (t - last > gap) gap = t - last; last = t; if (lostAt < 0 && o[23] & 4) lostAt = (int)(t - t0); if (fsAt < 0 && o[23] & 8) fsAt = (int)(t - t0); check(!memcmp(o + 1, f + 3, 22), "last values"); }
            check(sticks_lost(&s, t) == (t - t0 >= 500), "lost after 500 ms"); }
        if (out == OUT_SBUS) { printf("SBUS: frame lost flag after %d ms, failsafe flag after %d ms, longest pause %u ms\n", lostAt, fsAt, gap); check(lostAt >= 25 && lostAt <= 40 && fsAt >= 500 && fsAt < 515 && gap == 15, "sbus flags"); }
        else check(n == 0, "crsf stops at once");
        make(f, v); for (int i = 0; i < 27; i++) sticks_byte(&s, f[i], t);
        unsigned k = sticks_send(&s, (uint8_t)out, t, o); check(k && (out || o[23] == 0), "back at once, flags gone");
    }
    puts(fails ? "test_sticks: FAILED" : "test_sticks: ok"); return fails != 0;
}
