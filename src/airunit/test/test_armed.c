#include "armed.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define CHECK(x) do { if (!(x)) { printf("FAILED line %d: %s\n", __LINE__, #x); return 1; } } while (0)
static unsigned beat(uint8_t *o, int two, int comp, int type, int autopilot, int armed) {
    uint8_t h1[6] = { 0xFE, 9, (uint8_t)rand(), 1, (uint8_t)comp, 0 }, h2[10] = { 0xFD, 9, 0, 0, (uint8_t)rand(), 1, (uint8_t)comp, 0, 0, 0 }; unsigned h = two ? 10 : 6; memcpy(o, two ? h2 : h1, h);
    uint8_t p[9] = { (uint8_t)rand(), 0, 0, 0, (uint8_t)type, (uint8_t)autopilot, (uint8_t)((rand() & 0x7F) | (armed ? 0x80 : 0)), 4, 3 }; memcpy(o + h, p, 9);
    uint16_t c = 0xFFFF; for (unsigned i = 1; i <= h + 9; i++) { uint8_t b = i == h + 9 ? 50 : o[i]; uint8_t t = b ^ (c & 255); t ^= (uint8_t)(t << 4); c = (uint16_t)((c >> 8) ^ (t << 8) ^ (t << 3) ^ (t >> 4)); }
    o[h + 9] = (uint8_t)c; o[h + 10] = (uint8_t)(c >> 8); return h + 11;
}
int main(void) {
    mav_t m = {0}; int a = A_UNKNOWN, found = 0; uint8_t b[40]; srand(1);
    for (int i = 0; i < 200000; i++) {
        for (int k = rand() % 60; k; k--) { uint8_t x = (uint8_t)(rand() % 4 ? rand() : rand() % 2 ? 0xFD : 0xFE); int o = a; a = armed_byte(&m, x, a); CHECK(a == o); }      // noise never changes it
        int arm = rand() & 1, kind = rand() % 8, comp = kind == 0 ? 190 : 1, type = kind == 1 ? 6 : 1, ap = kind == 2 ? 8 : 3, o = a; unsigned n = beat(b, rand() & 1, comp, type, ap, arm);
        if (kind == 3) b[8 + rand() % 5] ^= (uint8_t)(1 << rand() % 8);
        for (unsigned k = 0; k < n; k++) a = armed_byte(&m, b[k], a);
        if (kind < 4) { CHECK(a == o); continue; }
        if (a != (arm ? A_ARMED : A_DISARMED)) { for (int k = 0; k < 40; k++) a = armed_byte(&m, 0, a); }       // noise before it may look like a start: found a little later
        CHECK(a == (arm ? A_ARMED : A_DISARMED)); found++;
    }
    printf("%d heartbeats among noise, others and damaged ones: always the right state\n", found); puts("test_armed: ok"); return 0;
}
