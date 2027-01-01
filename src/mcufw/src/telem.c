#include "telem.h"

int telem_class(const uint8_t *f, int n)
{
    uint8_t t = f[2];
    if (t < 0x28 || crsf_is_sensor(t) || t == 0x80) return 1;
    if (t == 0x82) return n > 4 && (f[3] & 0xE0) != 0xA0;     /* mLRS statistics; its command replies (0xA0..) are for Lua */
    if (t == 0xAA) return -1;
    return 0;
}

const telem_slot_t *telem_find(const telem_t *t, uint8_t type)
{
    for (int i = 0; i < TELEM_TYPES; i++) if (t->s[i].seq && t->s[i].f[2] == type) return &t->s[i];
    return 0;
}

void telem_put(telem_t *t, const uint8_t *f, int n, uint32_t now)
{
    telem_slot_t *s;
    if (n < 4 || n > CRSF_MAXF) return;
    if (f[2] == 0x80) {
        s = &t->s[TELEM_TYPES + t->ring_pos];
        t->ring_pos = (uint8_t)((t->ring_pos + 1) % TELEM_RING);
        s->count = ++t->ring_count;
    } else {
        s = (telem_slot_t *)telem_find(t, f[2]);
        if (!s) {                                             /* empty slot, else the longest unused type */
            s = &t->s[0];
            for (int i = 1; i < TELEM_TYPES; i++) if (t->s[i].seq < s->seq) s = &t->s[i];
            s->count = 0;
        }
        s->count++;
    }
    for (int i = 0; i < n; i++) s->f[i] = f[i];
    s->len = (uint8_t)n;
    s->ms = now;
    s->seq = ++t->seq;
}

int telem_read(const telem_t *t, uint32_t since, uint32_t now, uint8_t *out, int max, uint32_t *last, uint8_t *more)
{
    int n = 0;
    if (since > t->seq) since = 0;
    *last = since;
    *more = 0;
    for (;;) {
        const telem_slot_t *b = 0;
        for (int i = 0; i < TELEM_TYPES + TELEM_RING; i++) {
            const telem_slot_t *s = &t->s[i];
            if (s->seq <= *last || (b && s->seq > b->seq)) continue;
            if (i >= TELEM_TYPES && now - s->ms > TELEM_RING_MAX_MS) continue;
            b = s;
        }
        if (!b) return n;
        if (n + 2 + b->len > max) { *more = 1; return n; }
        uint32_t age = (now - b->ms) / 20;
        out[n++] = (uint8_t)(age > 255 ? 255 : age);
        out[n++] = b->count;
        for (int i = 0; i < b->len; i++) out[n++] = b->f[i];
        *last = b->seq;
    }
}
