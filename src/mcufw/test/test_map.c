/* host tests for the channel map / stick mode logic */
#include <stdio.h>
#include <string.h>
#include "map.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static void unhex(const char *s, uint8_t *o) { for (int i = 0; s[2 * i]; i++) sscanf(s + 2 * i, "%2hhx", &o[i]); }

int main(void)
{
    uint8_t m[MAP_LEN], ref[MAP_LEN], mode[2];

    /* Factory = H30NG app FACTORY_MAP_NG (AETR 1000-2000; right stick Y fixed in firmware) */
    unhex("036496c801046496c801026496c801016496c801096496c8010a6496c801116496c801126496c801"
          "146496c801086496c8010d6496c8010e6496c801056496c801066496c8010f6496c801106496c801", ref);
    CHECK(!memcmp(map_factory, ref, MAP_LEN));
    CHECK(map_valid(map_factory));

    /* a stock map: a9 read gave 01 00 on stock */
    unhex("036996c301046996c301026996c301016996c301096996c3010a6996c301116996c301126996c301"
          "146996c301086996c3010d6996c3010e6996c301056996c301066996c3010f6996c301106996c301", m);
    CHECK(map_valid(m));
    CHECK(map_stick_mode_get(m, mode) && mode[0] == 1 && mode[1] == 0);

    /* every mode: set then read back the same; rows 5..16 untouched */
    static const uint8_t ab[4][2] = { { 1, 0 }, { 0, 1 }, { 0, 0 }, { 1, 1 } };
    for (int k = 0; k < 4; k++) {
        memcpy(ref, m, MAP_LEN);
        CHECK(map_stick_mode_set(m, ab[k][0], ab[k][1]));
        CHECK(map_stick_mode_get(m, mode) && mode[0] == ab[k][0] && mode[1] == ab[k][1]);
        CHECK(!memcmp(m + 20, ref + 20, MAP_LEN - 20));
        CHECK(map_valid(m));
    }
    /* Mode 1 = throttle right stick: CH3 = right Y (4), CH2 = left Y (2), nothing reversed */
    CHECK(map_stick_mode_set(m, 0, 1) && m[10] == 4 && m[5] == 2 && m[4] == 1 && m[9] == 1 && m[14] == 1 && m[19] == 1);
    CHECK(!map_stick_mode_set(m, 2, 0));

    /* unknown layout */
    memcpy(m, map_factory, MAP_LEN); m[0] = 9;
    CHECK(!map_stick_mode_get(m, mode) && mode[0] == 0xff && mode[1] == 0xff);

    /* validation */
    memcpy(m, map_factory, MAP_LEN); m[5 * 3] = 23;       CHECK(!map_valid(m));
    memcpy(m, map_factory, MAP_LEN); m[5 * 3 + 4] = 2;    CHECK(!map_valid(m));
    memcpy(m, map_factory, MAP_LEN); m[1] = 150;          CHECK(!map_valid(m));   /* min == centre */
    memcpy(m, map_factory, MAP_LEN); m[3] = 150;          CHECK(!map_valid(m));   /* max == centre */
    memcpy(m, map_factory, MAP_LEN); m[0] = 0;            CHECK(map_valid(m));    /* unassigned is fine */

    /* page codec */
    uint16_t page[512];
    memset(page, 0xff, sizeof page);
    CHECK(!map_from_page(page, m));
    for (int i = 0; i < MAP_LEN; i++) page[i] = map_factory[i];
    page[0x80] = 0xABCD; page[0x81] = 0x0101;
    CHECK(map_from_page(page, m) && !memcmp(m, map_factory, MAP_LEN));
    page[0x81] = 0x0102;
    CHECK(!map_from_page(page, m));

    printf("test_map: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    return fails != 0;
}
