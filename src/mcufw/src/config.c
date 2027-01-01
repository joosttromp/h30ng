#include "config.h"
#include "map.h"

uint32_t cfg_crc32(const uint8_t *p, int n)
{
    uint32_t c = 0xFFFFFFFFu;
    while (n--) {
        c ^= *p++;
        for (int i = 0; i < 8; i++) c = (c & 1u) ? (c >> 1) ^ 0xEDB88320u : c >> 1;
    }
    return ~c;
}

static void put16(uint8_t *p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void put32(uint8_t *p, uint32_t v) { put16(p, (uint16_t)v); put16(p + 2, (uint16_t)(v >> 16)); }
static uint16_t get16(const uint8_t *p) { return (uint16_t)(p[0] | p[1] << 8); }
static uint32_t get32(const uint8_t *p) { return get16(p) | (uint32_t)get16(p + 2) << 16; }

static int cal_axis_ok(const cal_t *c, int k) { return c->lo[k] < c->mid[k] && c->mid[k] < c->hi[k] && c->hi[k] <= 4095; }

void cfg_factory(config_t *c)
{
    for (int i = 0; i < 16; i++) {
        c->ch[i].input = map_factory[5 * i];
        c->ch[i].flags = 0;
        c->ch[i].min = 1000;
        c->ch[i].max = 2000;
        c->ch[i].unassigned = 1500;
    }
    c->latching = 0x1F;
    c->multipos = 0;
    c->beep = 0;
    c->volume = 2;
    c->output = OUT_JACK_CRSF;
    c->speed = SPEED_400K;
    cal_default(&c->cal);
}

int cfg_valid(const config_t *c)
{
    for (int i = 0; i < 16; i++) {
        const chan_cfg_t *h = &c->ch[i];
        if (h->input > CFG_MAX_INPUT || h->flags > 1) return 0;
        if (h->min < CFG_US_MIN || h->max > CFG_US_MAX || h->min >= h->max) return 0;
        if (h->unassigned < CFG_US_MIN || h->unassigned > CFG_US_MAX) return 0;
    }
    if (c->latching > 0x1F || c->multipos > 0x1F || c->beep > 3 || c->volume < 1 || c->volume > 3) return 0;
    if (c->output > OUT_SKY_RADIO || c->speed > SPEED_1870K) return 0;
    for (int k = 0; k < N_ADC; k++) if (!cal_axis_ok(&c->cal, k)) return 0;
    return 1;
}

void cfg_to_body(const config_t *c, uint8_t b[CFG_BODY_LEN])
{
    for (int i = 0; i < 16; i++) {
        uint8_t *p = b + 8 * i;
        p[0] = c->ch[i].input;
        p[1] = c->ch[i].flags;
        put16(p + 2, c->ch[i].min);
        put16(p + 4, c->ch[i].max);
        put16(p + 6, c->ch[i].unassigned);
    }
    b[128] = c->latching; b[129] = c->multipos; b[130] = c->beep; b[131] = c->volume;
    for (int k = 0; k < N_ADC; k++) {
        put16(b + 132 + 2 * k, c->cal.hi[k]);
        put16(b + 152 + 2 * k, c->cal.mid[k]);
        put16(b + 172 + 2 * k, c->cal.lo[k]);
    }
    b[192] = c->output; b[193] = c->speed;
    for (int i = 194; i < CFG_BODY_LEN; i++) b[i] = 0;
}

int cfg_from_body(config_t *c, const uint8_t b[CFG_BODY_LEN])
{
    config_t t;
    for (int i = 0; i < 16; i++) {
        const uint8_t *p = b + 8 * i;
        t.ch[i].input = p[0];
        t.ch[i].flags = p[1];
        t.ch[i].min = get16(p + 2);
        t.ch[i].max = get16(p + 4);
        t.ch[i].unassigned = get16(p + 6);
    }
    t.latching = b[128]; t.multipos = b[129]; t.beep = b[130]; t.volume = b[131];
    for (int k = 0; k < N_ADC; k++) {
        t.cal.hi[k] = get16(b + 132 + 2 * k);
        t.cal.mid[k] = get16(b + 152 + 2 * k);
        t.cal.lo[k] = get16(b + 172 + 2 * k);
    }
    t.output = b[192]; t.speed = b[193];
    for (int i = 194; i < CFG_BODY_LEN; i++) if (b[i]) return 0;   /* reserved: must be 0 */
    if (!cfg_valid(&t)) return 0;
    *c = t;
    return 1;
}

void cfg_to_record(const config_t *c, uint32_t seq, uint8_t rec[CFG_REC_LEN])
{
    put32(rec, CFG_MAGIC);
    put16(rec + 4, CFG_FORMAT);
    put16(rec + 6, CFG_BODY_LEN);
    put32(rec + 8, seq);
    cfg_to_body(c, rec + CFG_HDR_LEN);
    put32(rec + CFG_HDR_LEN + CFG_BODY_LEN, cfg_crc32(rec, CFG_HDR_LEN + CFG_BODY_LEN));
}

int cfg_from_record(config_t *c, uint32_t *seq, const uint8_t *rec)
{
    if (get32(rec) != CFG_MAGIC) return 0;
    int fmt = get16(rec + 4), len = get16(rec + 6);
    if (!(fmt == CFG_FORMAT && len == CFG_BODY_LEN) && !(fmt == 1 && len == CFG_BODY_LEN_V1)) return 0;
    if (get32(rec + CFG_HDR_LEN + len) != cfg_crc32(rec, CFG_HDR_LEN + len)) return 0;
    uint8_t body[CFG_BODY_LEN] = { 0 };                      /* format 1: output byte + reserved = 0 */
    for (int i = 0; i < len; i++) body[i] = rec[CFG_HDR_LEN + i];
    if (!cfg_from_body(c, body)) return 0;
    *seq = get32(rec + 8);
    return 1;
}

int cfg_pick(const uint8_t *a, const uint8_t *b, config_t *c, uint32_t *seq)
{
    config_t ca, cb;
    uint32_t sa = 0, sb = 0;
    int va = cfg_from_record(&ca, &sa, a), vb = cfg_from_record(&cb, &sb, b);
    if (va && (!vb || (int32_t)(sa - sb) > 0)) { *c = ca; *seq = sa; return 1; }
    if (vb) { *c = cb; *seq = sb; return 2; }
    return 0;
}

void cfg_first(config_t *c, const volatile uint16_t *cal_page)
{
    cfg_factory(c);
    cal_t sc;
    if (cal_from_page(cal_page, &sc))
        for (int k = 0; k < N_ADC; k++)
            if (cal_axis_ok(&sc, k)) { c->cal.hi[k] = sc.hi[k]; c->cal.mid[k] = sc.mid[k]; c->cal.lo[k] = sc.lo[k]; }
}

void cfg_channels(const config_t *c, const uint16_t val[N_IN], uint16_t multipos_us, uint16_t us[16])
{
    for (int i = 0; i < 16; i++) {
        const chan_cfg_t *h = &c->ch[i];
        uint8_t in = h->input;
        if (in == IN_MULTIPOS) { us[i] = multipos_us ? multipos_us : h->unassigned; continue; }
        if (in == 0 || in >= N_IN || in == 7 || in == 11 || in == 12 || in == 19 || in == 22) {
            us[i] = h->unassigned;
            continue;
        }
        int32_t w = (h->flags & 1) ? val[in] : 1000 - val[in];   /* input values are stock-oriented (normal = 1000 - v) */
        us[i] = (uint16_t)(h->min + ((int32_t)(h->max - h->min) * w + 500) / 1000);
    }
}
