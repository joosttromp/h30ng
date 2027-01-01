/* host tests for the telemetry store */
#include <stdio.h>
#include <string.h>
#include "telem.h"
static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)
static int mk(uint8_t *f, uint8_t type, int pl, uint8_t v)
{
    f[0] = 0xEA; f[1] = (uint8_t)(pl + 2); f[2] = type; memset(f + 3, v, (size_t)pl);
    f[pl + 3] = crsf_crc8(f + 2, pl + 1);
    return pl + 4;
}
int main(void)
{
    static telem_t t;
    uint8_t f[64], o[200], more; uint32_t last;
    CHECK(telem_read(&t, 0, 5, o, 200, &last, &more) == 0 && last == 0 && !more);
    /* routing */
    mk(f, 0x02, 15, 0); CHECK(telem_class(f, 19) == 1);
    mk(f, 0x26, 5, 0);  CHECK(telem_class(f, 9) == 1);        /* unknown low type: telemetry */
    mk(f, 0x3A, 5, 0);  CHECK(telem_class(f, 9) == 1);
    mk(f, 0x80, 8, 0xF2); CHECK(telem_class(f, 12) == 1);
    mk(f, 0x82, 18, 0x65); CHECK(telem_class(f, 22) == 1);
    mk(f, 0x82, 23, 0xA7); CHECK(telem_class(f, 27) == 0);
    mk(f, 0x29, 23, 1); CHECK(telem_class(f, 27) == 0);
    mk(f, 0x2B, 23, 1); CHECK(telem_class(f, 27) == 0);
    mk(f, 0xAA, 23, 1); CHECK(telem_class(f, 27) == -1);
    /* latest per type, count, age, order */
    telem_put(&t, f, mk(f, 0x08, 8, 1), 1000);
    telem_put(&t, f, mk(f, 0x1E, 6, 2), 1010);
    telem_put(&t, f, mk(f, 0x08, 8, 3), 1100);
    int n = telem_read(&t, 0, 1200, o, 200, &last, &more);
    CHECK(n == 2 + 10 + 2 + 12 && last == 3 && !more);
    CHECK(o[0] == 9 && o[1] == 1 && o[4] == 0x1E && o[12] == 5 && o[13] == 2 && o[16] == 0x08 && o[17] == 3);
    CHECK(telem_read(&t, last, 1200, o, 200, &last, &more) == 0 && last == 3);
    CHECK(telem_find(&t, 0x08) && telem_find(&t, 0x08)->f[3] == 3 && !telem_find(&t, 0x02));
    CHECK(telem_read(&t, 99, 99999, o, 200, &last, &more) == n && o[0] == 255);     /* reader from before a restart */
    /* passthrough ring: all kept in order, oldest overwritten, too old = not returned */
    uint32_t base = t.seq;
    for (int i = 0; i < 10; i++) telem_put(&t, f, mk(f, 0x80, 8, (uint8_t)i), 2000 + (uint32_t)i);
    n = telem_read(&t, base, 2020, o, 200, &last, &more);
    CHECK(n == 8 * 14 && o[5] == 2 && o[7 * 14 + 5] == 9 && o[1] == 3 && last == base + 10);
    CHECK(telem_read(&t, base, 4100, o, 200, &last, &more) == 0);
    /* does not fit: continues without losing or repeating a type */
    for (int i = 0; i < 10; i++) telem_put(&t, f, mk(f, (uint8_t)(0x10 + i), 40, (uint8_t)i), 5000);
    base += 10; int got = 0, rounds = 0;
    do { n = telem_read(&t, base, 5000, o, 200, &last, &more); CHECK(n <= 200 && n % 46 == 0);
         for (int k = 0; k < n; k += 46) CHECK(o[k + 4] == 0x10 + got++);
         base = last; rounds++; } while (more && rounds < 9);
    CHECK(got == 10 && rounds == 3);
    /* more types than slots: the longest unused is replaced, never the busy ones */
    memset(&t, 0, sizeof t);
    for (int i = 0; i < 40; i++) { telem_put(&t, f, mk(f, 0x14, 10, 7), 1); if (i != 0x14) telem_put(&t, f, mk(f, (uint8_t)i, 4, 1), 1); }
    CHECK(telem_find(&t, 0x14) && telem_find(&t, 0x14)->count == 40 && telem_find(&t, 39) && !telem_find(&t, 0));
    printf("test_telem: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    return fails != 0;
}
