#include "settings.h"
#define MARK 0x31554148u                                     // "HAU1"
typedef struct { uint32_t mark, seq; settings_t s; uint32_t crc, zero; } record_t;
_Static_assert(sizeof(settings_t) == 48, "settings"); _Static_assert(sizeof(record_t) == RECORD, "record");
static uint32_t crc32(const uint8_t *p, unsigned n) {
    uint32_t c = ~0u;
    while (n--) { c ^= *p++; for (int i = 0; i < 8; i++) c = c & 1 ? c >> 1 ^ 0xEDB88320u : c >> 1; }
    return ~c;
}
static const record_t *rec(const flash_if *f, int page, unsigned i) { return (const record_t *)(const void *)(f->at(page) + i * RECORD); }
static bool good(const record_t *r) { return r->mark == MARK && r->zero == 0 && r->crc == crc32((const uint8_t *)r, 56); }
static bool blank(const record_t *r) { const uint32_t *w = (const uint32_t *)(const void *)r; for (int i = 0; i < RECORD / 4; i++) if (w[i] != ~0u) return false; return true; }
static const record_t *newest(const flash_if *f) {
    const record_t *b = 0;
    for (int p = 0; p < 2; p++) for (unsigned i = 0; i < PAGE_SIZE / RECORD; i++) { const record_t *r = rec(f, p, i); if (good(r) && (!b || (int32_t)(r->seq - b->seq) > 0)) b = r; }
    return b;
}
static bool same(const settings_t *a, const settings_t *b) { const uint8_t *x = (const uint8_t *)a, *y = (const uint8_t *)b; for (unsigned i = 0; i < sizeof *a; i++) if (x[i] != y[i]) return false; return true; }
/** Into the first empty place that takes it; a place where the power went halfway is skipped. */
static bool put(const flash_if *f, int page, const record_t *r) {
    for (unsigned i = 0; i < PAGE_SIZE / RECORD; i++) if (blank(rec(f, page, i))) {
        if (!f->write(page, i * RECORD, (const uint32_t *)(const void *)r, RECORD / 4)) continue;
        const record_t *q = rec(f, page, i); if (good(q) && q->seq == r->seq && same(&q->s, &r->s)) return true;
    }
    return false;
}
bool settings_load(const flash_if *f, settings_t *s) { const record_t *r = newest(f); if (!r) return false; *s = r->s; return true; }
bool settings_save(const flash_if *f, const settings_t *s) {
    const record_t *old = newest(f); if (old && same(&old->s, s)) return true;
    record_t r = { MARK, old ? old->seq + 1 : 1, *s, 0, 0 }; r.crc = crc32((const uint8_t *)&r, 56);
    if (put(f, 0, &r)) return true;
    // Main page full. Never erase the page with the only good settings: after a power cut the newest can be in the spare page
    if (old && (const uint8_t *)old >= f->at(1) && (const uint8_t *)old < f->at(1) + PAGE_SIZE) return f->erase(0) && put(f, 0, &r);
    // first safe in the spare page, then clean the main one
    if (!f->erase(1) || !put(f, 1, &r)) return false;
    if (!f->erase(0)) return true;                           // stored in the spare page: still found
    put(f, 0, &r); return true;
}
