#include "map.h"

#define ROW(in, rev) (in), 100, 150, 200, (rev) ? 0 : 1
const uint8_t map_factory[MAP_LEN] = {
    ROW(3, 0), ROW(4, 0), ROW(2, 0), ROW(1, 0),     /* CH1-4: right X, right Y, left Y, left X */
    ROW(9, 0), ROW(10, 0), ROW(17, 0), ROW(18, 0),  /* SW1, SW2, L1, L2 */
    ROW(20, 0), ROW(8, 0), ROW(13, 0), ROW(14, 0),  /* R1, RTH, AUX1, AUX2 */
    ROW(5, 0), ROW(6, 0), ROW(15, 0), ROW(16, 0),   /* X3, Y3, X4, Y4 */
};

int map_valid(const uint8_t m[MAP_LEN])
{
    for (int i = 0; i < 16; i++) {
        const uint8_t *r = m + 5 * i;
        if (r[0] > MAP_MAX_INPUT || !(r[1] < r[2] && r[2] < r[3]) || r[4] > 1) return 0;
    }
    return 1;
}

/* CH1-4 inputs per stick mode (stock a9 layouts). Stock also reversed CH2/CH3 in modes 1/3/4 to keep its own pitch
 * direction; this firmware reads the right stick's up/down as up = high, so every mode is "not reversed" (flag 1). */
static const struct { uint8_t a, b, in[4], flag[4]; } modes[4] = {
    { 1, 0, { 3, 4, 2, 1 }, { 1, 1, 1, 1 } },   /* Mode 2 */
    { 0, 1, { 3, 2, 4, 1 }, { 1, 1, 1, 1 } },   /* Mode 1 */
    { 0, 0, { 1, 2, 4, 3 }, { 1, 1, 1, 1 } },   /* Mode 3 */
    { 1, 1, { 1, 4, 2, 3 }, { 1, 1, 1, 1 } },   /* Mode 4 */
};

int map_stick_mode_get(const uint8_t m[MAP_LEN], uint8_t out[2])
{
    for (int k = 0; k < 4; k++) {
        int ok = 1;
        for (int c = 0; c < 4; c++) if (m[5 * c] != modes[k].in[c]) ok = 0;
        if (ok) { out[0] = modes[k].a; out[1] = modes[k].b; return 1; }
    }
    out[0] = out[1] = 0xff;
    return 0;
}

int map_stick_mode_set(uint8_t m[MAP_LEN], uint8_t a, uint8_t b)
{
    for (int k = 0; k < 4; k++) {
        if (modes[k].a != a || modes[k].b != b) continue;
        for (int c = 0; c < 4; c++) { m[5 * c] = modes[k].in[c]; m[5 * c + 4] = modes[k].flag[c]; }
        return 1;
    }
    return 0;
}

int map_from_page(const volatile uint16_t *page, uint8_t m[MAP_LEN])
{
    if (page[MAP_PAGE_MAGIC_OFS / 2] != 0xABCD || page[MAP_PAGE_MAGIC_OFS / 2 + 1] != 0x0101) return 0;
    for (int i = 0; i < MAP_LEN; i++) m[i] = (uint8_t)page[i];
    return 1;   /* taken as stored (stock never validated); only e3 writes are checked */
}
