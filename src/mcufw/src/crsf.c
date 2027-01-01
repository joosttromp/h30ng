#include "crsf.h"

uint8_t crsf_crc8(const uint8_t *p, int n)
{
    uint8_t c = 0;
    while (n--) {
        c ^= *p++;
        for (int i = 0; i < 8; i++) c = (c & 0x80) ? (uint8_t)((c << 1) ^ 0xD5) : (uint8_t)(c << 1);
    }
    return c;
}

uint16_t crsf_ticks(uint16_t us)
{
    int32_t t = us < 900 ? 0 : ((int32_t)us - 900) * 8 / 5 + 32;
    return (uint16_t)(t > 2047 ? 2047 : t);
}

static void pack11(const uint16_t us[16], uint16_t add, uint8_t *o)   /* 16 x 11 bit, LSB first -> 22 bytes */
{
    uint32_t acc = 0;
    int bits = 0;
    for (int i = 0; i < 16; i++) {
        uint32_t t = crsf_ticks(us[i]) + add;
        acc |= (t > 2047 ? 2047 : t) << bits;
        bits += 11;
        while (bits >= 8) { *o++ = (uint8_t)acc; acc >>= 8; bits -= 8; }
    }
}

void crsf_build(const uint16_t us[16], uint8_t f[CRSF_FRAME_LEN])
{
    f[0] = CRSF_SYNC_MODULE;
    f[1] = 24;
    f[2] = 0x16;
    pack11(us, 0, f + 3);
    f[25] = crsf_crc8(&f[2], 23);
}

uint16_t sky_crc16(const uint8_t *p, int n)
{
    uint16_t c = 0;
    while (n--) {
        c ^= (uint16_t)(*p++ << 8);
        for (int i = 0; i < 8; i++) c = (c & 0x8000) ? (uint16_t)((c << 1) ^ 0x1021) : (uint16_t)(c << 1);
    }
    return c;
}

void sky_build(const uint16_t us[16], uint8_t f[SKY_FRAME_LEN])
{
    f[0] = 0xFC;
    f[1] = 0xB1;
    f[2] = 0x16;
    pack11(us, 10, f + 3);
    uint16_t c = sky_crc16(f + 3, 22);
    f[25] = (uint8_t)(c >> 8);
    f[26] = (uint8_t)c;
}

/* ---- two-way CRSF ---- */
void crsf_rx_reset(crsf_rx_t *r) { r->pos = 0; }

int crsf_rx_byte(crsf_rx_t *r, uint8_t b)
{
    if (r->pos == 0) {
        if (b == CRSF_ADDR_RADIO || b == CRSF_ADDR_SYNC) r->f[r->pos++] = b;
        return 0;
    }
    if (r->pos == 1 && (b < 2 || b > CRSF_MAXF - 2)) {   /* bad length: maybe this byte starts a frame */
        r->pos = 0;
        return crsf_rx_byte(r, b);
    }
    r->f[r->pos++] = b;
    if (r->pos < 2 || r->pos < r->f[1] + 2) return 0;
    int n = r->pos;
    r->pos = 0;
    return crsf_crc8(r->f + 2, n - 3) == r->f[n - 1] ? n : -1;
}

int crsf_frame_ok(const uint8_t *f, int n)
{
    if (n < 4 || n > CRSF_MAXF || f[1] != n - 2) return 0;
    return crsf_crc8(f + 2, n - 3) == f[n - 1];
}

int crsf_is_sensor(uint8_t t)
{
    switch (t) {
    case 0x02: case 0x07: case 0x08: case 0x09: case 0x0A: case 0x0B: case 0x0C: case 0x0D: case 0x0E:
    case 0x14: case 0x1C: case 0x1D: case 0x1E: case 0x21: case 0x3A:
        return 1;
    default:
        return 0;
    }
}

int crsf_tx_allowed(const uint8_t *f, int n)
{
    return crsf_frame_ok(f, n) && (f[0] == CRSF_SYNC_MODULE || f[0] == CRSF_ADDR_SYNC) && f[2] >= 0x28;
}

int crsf_q_count(const crsf_q_t *q) { return (uint8_t)(q->head - q->tail) % (2 * CRSF_QN); }

int crsf_q_put(crsf_q_t *q, const uint8_t *f, int n)
{
    if (n < 1 || n > CRSF_MAXF) return 0;
    if (crsf_q_count(q) >= CRSF_QN) { if (q->drops < 255) q->drops++; return 0; }
    uint8_t s = q->head % CRSF_QN;
    for (int i = 0; i < n; i++) q->f[s][i] = f[i];
    q->len[s] = (uint8_t)n;
    q->head = (uint8_t)((q->head + 1) % (2 * CRSF_QN));
    return 1;
}

int crsf_q_peek_len(const crsf_q_t *q) { return crsf_q_count(q) ? q->len[q->tail % CRSF_QN] : 0; }

int crsf_q_get(crsf_q_t *q, uint8_t *out)
{
    if (!crsf_q_count(q)) return 0;
    uint8_t s = q->tail % CRSF_QN;
    int n = q->len[s];
    for (int i = 0; i < n; i++) out[i] = q->f[s][i];
    q->tail = (uint8_t)((q->tail + 1) % (2 * CRSF_QN));
    return n;
}

int crsf_timing(const uint8_t *f, int n, uint32_t *interval_us, int32_t *offset_us)
{
    if (n < 15 || f[2] != 0x3A || f[3] != CRSF_ADDR_RADIO || f[5] != 0x10) return 0;
    uint32_t iv = (uint32_t)f[6] << 24 | (uint32_t)f[7] << 16 | (uint32_t)f[8] << 8 | f[9];
    int32_t of = (int32_t)((uint32_t)f[10] << 24 | (uint32_t)f[11] << 16 | (uint32_t)f[12] << 8 | f[13]);
    iv /= 10; of /= 10;
    if (iv < 100 || iv > CRSF_MAX_US) return 0;
    while (iv < CRSF_MIN_US) iv *= 2;                   /* faster than we can: every 2nd, 4th... */
    of %= (int32_t)iv;                                  /* ELRS reports "a little late" as "almost one interval early" */
    if (of > (int32_t)iv / 2) of -= (int32_t)iv;
    if (of < -(int32_t)iv / 2) of += (int32_t)iv;
    *interval_us = iv; *offset_us = of;
    return 1;
}

uint32_t crsf_next_interval(uint32_t interval_us, int32_t *lag)
{
    int32_t t = (int32_t)interval_us + *lag;
    if (t < CRSF_MIN_US) t = CRSF_MIN_US;
    if (t > CRSF_MAX_US) t = CRSF_MAX_US;
    *lag -= t - (int32_t)interval_us;
    return (uint32_t)t;
}

int32_t crsf_learn(int32_t ppm, uint32_t interval_us, int32_t offset_us, uint32_t elapsed_ms)
{
    if (elapsed_ms < 50 || elapsed_ms > 1000) return ppm;
    if (interval_us < 2000 && (!ppm || offset_us > (int32_t)interval_us / 3 || offset_us < -(int32_t)interval_us / 3)) return ppm;
    ppm += offset_us * 1000 / (int32_t)elapsed_ms / 4;
    return ppm > CRSF_PPM_MAX ? CRSF_PPM_MAX : ppm < -CRSF_PPM_MAX ? -CRSF_PPM_MAX : ppm;
}

int32_t crsf_drift(uint32_t interval_us, int32_t ppm, int32_t *rest)
{
    *rest += (int32_t)interval_us * ppm;                /* at most 50000 * 30000 + 1000000: fits */
    int32_t us = *rest / 1000000;
    *rest -= us * 1000000;
    return us;
}
