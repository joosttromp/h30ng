#include <math.h>
/* host tests for the CRSF frame builder */
#include <stdio.h>
#include <string.h>
#include "crsf.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static uint16_t unpack(const uint8_t *pl, int i)
{
    int bit = 11 * i;
    uint32_t v = pl[bit / 8] | (uint32_t)pl[bit / 8 + 1] << 8 | (uint32_t)pl[bit / 8 + 2] << 16;
    return (uint16_t)((v >> (bit % 8)) & 0x7FF);
}

int main(void)
{
    /* tick scale = the stock buffer minus 10 (as our patch): 1500 -> 992, 1000 -> 192, 2000 -> 1792 */
    CHECK(crsf_ticks(1500) == 992 && crsf_ticks(1000) == 192 && crsf_ticks(2000) == 1792);
    CHECK(crsf_ticks(988) == 172 && crsf_ticks(2012) == 1811);
    CHECK(crsf_ticks(0) == 0 && crsf_ticks(3000) == 2047);
    for (int us = 900; us <= 2100; us++) {
        int stock = ((us - 900) * 8 / 5 + 42) - 10;          /* stock buffer value - 10 (our patch) */
        CHECK(crsf_ticks((uint16_t)us) == stock);
    }

    /* known CRC: CRSF spec example-style check against a bitwise reference */
    uint16_t us[16];
    for (int i = 0; i < 16; i++) us[i] = (uint16_t)(1000 + 60 * i);
    uint8_t f[CRSF_FRAME_LEN];
    crsf_build(us, f);
    CHECK(f[0] == 0xEE && f[1] == 24 && f[2] == 0x16);
    CHECK(f[25] == crsf_crc8(f + 2, 23));
    for (int i = 0; i < 16; i++) CHECK(unpack(f + 3, i) == crsf_ticks(us[i]));
    uint8_t z[3] = { 0, 0, 0 };
    CHECK(crsf_crc8(z, 3) == 0);
    uint8_t one = 0x01;
    CHECK(crsf_crc8(&one, 1) == 0xD5);

    /* Skydroid radio frame: header, stock values (ticks + 10), CRC-16/XMODEM big-endian */
    uint8_t ck[9] = { '1', '2', '3', '4', '5', '6', '7', '8', '9' };
    CHECK(sky_crc16(ck, 9) == 0x31C3);                       /* CRC-16/XMODEM check value */
    uint8_t g[SKY_FRAME_LEN];
    sky_build(us, g);
    CHECK(g[0] == 0xFC && g[1] == 0xB1 && g[2] == 0x16);
    for (int i = 0; i < 16; i++) CHECK(unpack(g + 3, i) == ((us[i] - 900) * 8 / 5 + 42));
    uint16_t c16 = sky_crc16(g + 3, 22);
    CHECK(g[25] == (c16 >> 8) && g[26] == (c16 & 0xFF));
    for (int i = 0; i < 16; i++) us[i] = 1500;
    sky_build(us, g);
    CHECK(unpack(g + 3, 0) == 1002 && unpack(g + 3, 15) == 1002);
    for (int i = 0; i < 16; i++) us[i] = 3000;
    sky_build(us, g);
    CHECK(unpack(g + 3, 7) == 2047);

    printf("test_crsf: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    /* ---- two-way: receive parser (frame seen from the mLRS TX: ea 0c 14 ...) ---- */
    {
        uint8_t ls[14] = { 0xEA, 12, 0x14, 0xF2, 0x00, 0x64, 0xFF, 0x00, 0x01, 0x08, 0xF4, 0x64, 0x0A, 0 };
        ls[13] = crsf_crc8(ls + 2, 11);
        CHECK(crsf_frame_ok(ls, 14));
        crsf_rx_t r; crsf_rx_reset(&r);
        int got = 0;
        uint8_t junk[3] = { 0x00, 0xEA, 0x00 };            /* sync + bad length 0: resync */
        for (int i = 0; i < 3; i++) CHECK(crsf_rx_byte(&r, junk[i]) == 0);
        for (int i = 0; i < 14; i++) { int k = crsf_rx_byte(&r, ls[i]); if (k) got = k; }
        CHECK(got == 14 && !memcmp(r.f, ls, 14));
        ls[5] ^= 1;
        got = 0;
        for (int i = 0; i < 14; i++) { int k = crsf_rx_byte(&r, ls[i]); if (k) got = k; }
        CHECK(got == -1);
        CHECK(!crsf_frame_ok(ls, 14));
        uint8_t big[2] = { 0xC8, 63 };                     /* too long: dropped */
        CHECK(crsf_rx_byte(&r, big[0]) == 0 && crsf_rx_byte(&r, big[1]) == 0 && r.pos == 0);
        CHECK(crsf_is_sensor(0x14) && crsf_is_sensor(0x3A) && !crsf_is_sensor(0x29) && !crsf_is_sensor(0x82) && !crsf_is_sensor(0x2B));
    }
    /* ---- frames allowed from Android: 0xEE/0xC8, type >= 0x28, good CRC; never RC channels ---- */
    {
        uint8_t ping[6] = { 0xEE, 4, 0x28, 0x00, 0xEA, 0 };
        ping[5] = crsf_crc8(ping + 2, 3);
        CHECK(crsf_tx_allowed(ping, 6));
        CHECK(!crsf_tx_allowed(ping, 5));
        ping[0] = 0xEA; CHECK(!crsf_tx_allowed(ping, 6)); ping[0] = 0xEE;
        CHECK(!crsf_tx_allowed(f, CRSF_FRAME_LEN));          /* our own RC frame */
        uint8_t mb[8] = { 0xEE, 6, 0x81, 'O', 'W', 0xA3, 0, 0 };
        mb[7] = crsf_crc8(mb + 2, 5);
        CHECK(crsf_tx_allowed(mb, 8));
    }
    /* ---- queue ---- */
    {
        static crsf_q_t q;
        uint8_t a[CRSF_MAXF], o[CRSF_MAXF];
        CHECK(crsf_q_count(&q) == 0 && crsf_q_get(&q, o) == 0);
        for (int round = 0; round < 40; round++) {           /* wraps the indices many times */
            for (int i = 0; i < CRSF_QN; i++) { memset(a, round * 16 + i, sizeof a); CHECK(crsf_q_put(&q, a, 4 + i)); }
            CHECK(!crsf_q_put(&q, a, 4) && crsf_q_count(&q) == CRSF_QN);
            for (int i = 0; i < CRSF_QN; i++) {
                CHECK(crsf_q_peek_len(&q) == 4 + i);
                int n = crsf_q_get(&q, o);
                CHECK(n == 4 + i && o[0] == (uint8_t)(round * 16 + i) && o[n - 1] == (uint8_t)(round * 16 + i));
            }
            CHECK(crsf_q_count(&q) == 0);
        }
        CHECK(q.drops == 40);
        CHECK(!crsf_q_put(&q, a, 0) && !crsf_q_put(&q, a, CRSF_MAXF + 1));
    }
    /* ---- timing requests: frame recorded from a Nomad (2026-12-23): 6666 us, -2653 us ---- */
    {
        uint8_t t[15] = { 0xC8, 0x0D, 0x3A, 0xEA, 0xEE, 0x10, 0x00, 0x01, 0x04, 0x64, 0xFF, 0xFF, 0x98, 0x5E, 0xFE };
        uint32_t iv = 0; int32_t of = 0;
        CHECK(crsf_frame_ok(t, 15) && crsf_timing(t, 15, &iv, &of) && iv == 6666 && of == -2653);
        CHECK(crsf_next_interval(iv, &of) == 4013 && of == 0);            /* late: one shorter interval, then the plain one */
        CHECK(crsf_next_interval(iv, &of) == 6666 && of == 0);
        of = -6000; CHECK(crsf_next_interval(6666, &of) == 850 && of == -184);   /* the rest stays for the next one */
        CHECK(crsf_next_interval(6666, &of) == 6482 && of == 0);
        of = 300; CHECK(crsf_next_interval(2000, &of) == 2300 && of == 0);
        t[5] = 0x11; CHECK(!crsf_timing(t, 15, &iv, &of)); t[5] = 0x10;
        t[7] = 0; t[8] = 0; t[9] = 50; CHECK(!crsf_timing(t, 15, &iv, &of));                /* 5 us: nonsense... */
        t[8] = 0x13; t[9] = 0x88; CHECK(crsf_timing(t, 15, &iv, &of) && iv == 1000);   /* 500 us: every second */
        CHECK(!crsf_timing(t, 14, &iv, &of));
    }
    /* ---- closed loop with a pretend module: it reports the offset every 200 ms; our clock is off by e ppm ---- */
    {
        static const int32_t err[] = { 0, 4000, -4000, 20000, -25000 };
        static const uint32_t ivs[] = { 1000, 2000, 4000, 6666, 20000 };
        for (unsigned a = 0; a < 5; a++) for (unsigned b = 0; b < 5; b++) {
            uint32_t iv = ivs[b]; int32_t lag = 0, ppm = 0, rest = 0;
            double pos = 0, want = 0, last = 0, end = 0, worst = 0;     /* real time of our frames, of the module's slots */
            for (double next = 200000; want < 20e6; ) {
                double us = crsf_next_interval(iv, &lag) + crsf_drift(iv, ppm, &rest);
                pos += us / (1 + err[a] / 1e6); want += iv;
                if (pos >= next) {
                    double d = want - pos; d -= iv * floor(d / iv);      /* as ELRS: time since our frame, minus 100 us */
                    uint8_t t[15] = { 0xC8, 0x0D, 0x3A, 0xEA, 0xEE, 0x10 };
                    uint32_t w = iv * 10, i2; int32_t rep, o = (int32_t)(d * 10) - 1000;
                    for (int k = 0; k < 4; k++) { t[6 + k] = (uint8_t)(w >> (24 - 8 * k)); t[10 + k] = (uint8_t)((uint32_t)o >> (24 - 8 * k)); }
                    CHECK(crsf_timing(t, 15, &i2, &rep) && i2 == iv);
                    if (!lag) ppm = crsf_learn(ppm, iv, rep, (uint32_t)((pos - last) / 1000));
                    lag = rep; last = pos; next += 200000;
                    if (want > 10e6 && (rep > worst || -rep > worst)) worst = rep < 0 ? -rep : rep;
                    end = rep;
                }
            }
            /* unambiguous: less than half an interval of drift per report */
            int clear = iv >= 2000 && (err[a] < 0 ? -err[a] : err[a]) * 0.2 + 100 < iv / 2;
            if (clear && worst > 60) printf("err %d iv %u: worst %.0f end %.0f ppm %d\n", (int)err[a], (unsigned)iv, worst, end, (int)ppm);
            if (clear) CHECK(worst <= 60);
            CHECK(worst <= iv / 2 && ppm < CRSF_PPM_MAX && ppm > -CRSF_PPM_MAX);
            if (iv < 2000) CHECK(ppm == 0);
        }
    }
    return fails != 0;
}
