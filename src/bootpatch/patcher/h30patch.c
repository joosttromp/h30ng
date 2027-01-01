/* H30NG boot patcher: the whole recipe in one program, used by the package builder (build.py) and by the app on the controller,
 * so both give the same result.
 *   h30patch check IMAGE FAMILY                       what is this image, does every edit fit? writes nothing
 *   h30patch patch IMAGE FAMILY own.gz magisk.gz OUT  FAMILY = LT9211 | MIPI
 *   h30patch evict PARTITION                          drop cached data after a write (for an honest read-back)
 * IMAGE = file or partition. Output: one "key=value" per line; "ok=1" last, or "error=<reason>" (exit status 1).
 * Edits (each must match exactly once, otherwise nothing is written):
 *   kernel       skip_initramfs -> want_initramfs inside the gzip stream, all other bits kept (Magisk may have done it already)
 *                Quick Charge out: two instructions of Qualcomm's charger driver (see quickcharge()); optional, skipped if not recognised
 *   device tree  of the 111 trees exactly one may fit: switch pins, USB-PD
 *   ramdisk      kept complete, our archive goes behind it. Clean image: own.gz (Magisk's init core as /init, the usual Magisk layout) plus
 *                a copy of the image's own /init as .backup/init. Image with Magisk: magisk.gz (overlay.d only), Magisk starts our services.
 *                Magisk's installer only sees the first archive, so it can be installed over our patch; then patch again.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <stdarg.h>
#include <fcntl.h>
#include <unistd.h>
typedef uint8_t u8; typedef uint32_t u32; typedef uint64_t u64;
#define PG 4096u
#define UP(x) (((x) + PG - 1) / PG * PG)
#define MAXIMG (64u << 20)
static void die(const char *f, ...) { va_list a; va_start(a, f); printf("error="); vprintf(f, a); printf("\n"); exit(1); }
static void *xm(size_t n) { void *p = calloc(1, n ? n : 1); if (!p) die("out of memory"); return p; }
static u32 le(const u8 *p) { return p[0] | p[1] << 8 | p[2] << 16 | (u32)p[3] << 24; }
static void ple(u8 *p, u32 v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
static u32 be(const u8 *p) { return (u32)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3]; }
static void pbe(u8 *p, u32 v) { p[0] = v >> 24; p[1] = v >> 16; p[2] = v >> 8; p[3] = v; }
static u8 *rd(const char *n, size_t max, size_t *len) {
    FILE *f = fopen(n, "rb"); if (!f) die("can't open %s", n);
    u8 *b = xm(max + 1); *len = fread(b, 1, max + 1, f); if (ferror(f)) die("can't read %s", n); fclose(f);
    if (*len > max) *len = max;
    return b;
}
static int count(const u8 *h, size_t n, const char *s, size_t m, const u8 **at) {
    int c = 0; const u8 *p = h, *e = h + n; while (p < e && (p = memmem(p, e - p, s, m))) { if (!c++ && at) *at = p; p++; } return c;
}
static u32 crc32_(const u8 *p, size_t n) {
    static u32 t[256]; if (!t[1]) for (int i = 0; i < 256; i++) { u32 c = i; for (int k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320u ^ (c >> 1) : c >> 1; t[i] = c; }
    u32 c = ~0u; while (n--) c = t[(c ^ *p++) & 255] ^ (c >> 8); return ~c;
}

/* ---- SHA-1 (boot image id) ---- */
typedef struct { u32 h[5]; u64 n; u8 b[64]; } Sha;
static void sha_blk(Sha *s, const u8 *p) {
    u32 w[80], a = s->h[0], b = s->h[1], c = s->h[2], d = s->h[3], e = s->h[4];
#define R(x, n) ((x) << (n) | (x) >> (32 - (n)))
    for (int i = 0; i < 16; i++) w[i] = be(p + 4 * i);
    for (int i = 16; i < 80; i++) w[i] = R(w[i-3] ^ w[i-8] ^ w[i-14] ^ w[i-16], 1);
    for (int i = 0; i < 80; i++) {
        u32 f, k; if (i < 20) f = (b & c) | (~b & d), k = 0x5A827999; else if (i < 40) f = b ^ c ^ d, k = 0x6ED9EBA1;
        else if (i < 60) f = (b & c) | (b & d) | (c & d), k = 0x8F1BBCDC; else f = b ^ c ^ d, k = 0xCA62C1D6;
        u32 t = R(a, 5) + f + e + k + w[i]; e = d; d = c; c = R(b, 30); b = a; a = t;
    }
    s->h[0] += a; s->h[1] += b; s->h[2] += c; s->h[3] += d; s->h[4] += e;
}
static void sha_add(Sha *s, const u8 *p, size_t n) { while (n--) { s->b[s->n++ & 63] = *p++; if (!(s->n & 63)) sha_blk(s, s->b); } }
static void sha_end(Sha *s, u8 *o) {
    u64 bits = s->n * 8; u8 x = 0x80, z = 0, l[8]; sha_add(s, &x, 1); while ((s->n & 63) != 56) sha_add(s, &z, 1);
    pbe(l, bits >> 32); pbe(l + 4, bits); sha_add(s, l, 8); for (int i = 0; i < 5; i++) pbe(o + 4 * i, s->h[i]);
}

static void bootid(const u8 *k, u32 kn, const u8 *r, u32 rn, u8 *id) {
    Sha h = {{0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0}}; u8 l[4];
    sha_add(&h, k, kn); ple(l, kn); sha_add(&h, l, 4); sha_add(&h, r, rn); ple(l, rn); sha_add(&h, l, 4); ple(l, 0); sha_add(&h, l, 4); sha_end(&h, id);
}

/* ---- gzip: decode, remembering every token, so that a few bytes can be changed without recompressing ---- */
typedef struct { u64 bit; u32 len, out; uint16_t v, dist; int blk; } Tok;   /* v < 256 literal, 256 end of block, 257 match, 258 stored */
typedef struct { short count[16], sym[288]; uint16_t code[288]; u8 len[288]; } Huf;
typedef struct { const u8 *in; size_t inl, used; u8 *o; size_t on, cap; Tok *T; size_t nt, tcap; Huf *L, *D; int nb, bcap, keep; u64 end; } Gz;
static const u8 *I; static size_t IL; static u64 bp;
static u32 bits(int n) { u32 r = 0; if (bp + n > IL * 8) die("compressed data ends too early"); for (int i = 0; i < n; i++, bp++) r |= ((I[bp >> 3] >> (bp & 7)) & 1u) << i; return r; }
static void build(Huf *h, const u8 *l, int n) {
    memset(h, 0, sizeof *h); short of[17] = {0}; uint16_t nx[17] = {0};
    for (int i = 0; i < n; i++) h->count[l[i]]++;
    h->count[0] = 0; for (int i = 1; i < 16; i++) of[i + 1] = of[i] + h->count[i];
    int c = 0; for (int i = 1; i < 16; i++) { c = (c + h->count[i - 1]) << 1; nx[i] = c; }
    for (int i = 0; i < n; i++) { h->len[i] = l[i]; if (l[i]) { h->sym[of[l[i]]++] = i; h->code[i] = nx[l[i]]++; } }
}
static int dec(Huf *h) {
    int code = 0, first = 0, idx = 0;
    for (int l = 1; l <= 15; l++) { code |= bits(1); int c = h->count[l]; if (code - c < first) return h->sym[idx + code - first]; idx += c; first = (first + c) << 1; code <<= 1; }
    die("damaged compressed data"); return 0;
}
static const short LB[] = {3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258}, LX[] = {0,0,0,0,0,0,0,0,1,1,1,1,2,2,2,2,3,3,3,3,4,4,4,4,5,5,5,5,0};
static const int DB[] = {1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,1025,1537,2049,3073,4097,6145,8193,12289,16385,24577}, DX[] = {0,0,0,0,1,1,2,2,3,3,4,4,5,5,6,6,7,7,8,8,9,9,10,10,11,11,12,12,13,13};
static Tok *tok(Gz *g) {
    static Tok dummy; if (!g->keep) return &dummy;
    if (g->nt == g->tcap) { g->tcap = g->tcap ? g->tcap * 3 / 2 : 1 << 20; if (!(g->T = realloc(g->T, g->tcap * sizeof(Tok)))) die("out of memory"); }
    return &g->T[g->nt++];
}
static void room(Gz *g, size_t n) { if (g->on + n > g->cap) { g->cap = (g->on + n) * 3 / 2 + (1 << 20); if (g->cap > 1u << 28 || !(g->o = realloc(g->o, g->cap))) die("unpacked data too big"); } }
static void gunzip(Gz *g) {
    static const u8 or[19] = {16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15};
    if (g->inl < 18 || g->in[0] != 0x1f || g->in[1] != 0x8b || g->in[2] != 8) die("not gzip data");
    size_t p = 10; if (g->in[3] & ~8) die("unsupported gzip header");
    if (g->in[3] & 8) { while (p < g->inl && g->in[p]) p++; p++; }
    I = g->in; IL = g->inl; bp = p * 8; int last;
    do {
        if (g->nb == g->bcap) { g->bcap = g->bcap * 2 + 64; g->L = realloc(g->L, g->bcap * sizeof(Huf)); g->D = realloc(g->D, g->bcap * sizeof(Huf)); if (!g->L || !g->D) die("out of memory"); }
        Huf *L = &g->L[g->nb], *D = &g->D[g->nb]; last = bits(1); int ty = bits(2); u8 l[320] = {0};
        if (ty == 0) {
            bp = (bp + 7) & ~7ull; u32 n = bits(16); bits(16); if (bp / 8 + n > IL) die("compressed data ends too early");
            Tok *t = tok(g); t->bit = bp; t->out = g->on; t->blk = g->nb; t->v = 258; t->len = n;
            room(g, n); memcpy(g->o + g->on, I + bp / 8, n); g->on += n; bp += 8ull * n;
            t = tok(g); t->bit = bp; t->out = g->on; t->v = 256; t->len = 0; t->blk = g->nb++; continue;
        }
        if (ty == 1) { int i = 0; for (; i < 144; i++) l[i] = 8; for (; i < 256; i++) l[i] = 9; for (; i < 280; i++) l[i] = 7; for (; i < 288; i++) l[i] = 8; build(L, l, 288); memset(l, 5, 30); build(D, l, 30); }
        else if (ty == 2) {
            int nl = bits(5) + 257, nd = bits(5) + 1, nc = bits(4) + 4, i = 0; if (nl > 288) die("damaged compressed data");
            for (int j = 0; j < nc; j++) l[or[j]] = bits(3);
            Huf x; build(&x, l, 19); memset(l, 0, sizeof l);
            while (i < nl + nd) { int s = dec(&x); if (s < 16) { l[i++] = s; continue; } int pv = 0, r;
                if (s == 16) { if (!i) die("damaged compressed data"); pv = l[i - 1]; r = 3 + bits(2); } else if (s == 17) r = 3 + bits(3); else r = 11 + bits(7);
                if (i + r > nl + nd) die("damaged compressed data"); while (r--) l[i++] = pv; }
            build(L, l, nl); build(D, l + nl, nd);
        } else die("damaged compressed data");
        for (;;) {
            Tok *t = tok(g); t->bit = bp; t->out = g->on; t->blk = g->nb; int s = dec(L); room(g, 258);
            if (s < 256) { t->v = s; t->len = 1; g->o[g->on++] = s; }
            else if (s == 256) { t->v = 256; t->len = 0; break; }
            else { s -= 257; if (s > 28) die("damaged compressed data"); int n = LB[s] + bits(LX[s]); s = dec(D); if (s > 29) die("damaged compressed data"); size_t d = DB[s] + bits(DX[s]); if (d > g->on) die("damaged compressed data");
                t->v = 257; t->len = n; t->dist = d - 1; for (int i = 0; i < n; i++, g->on++) g->o[g->on] = g->o[g->on - d]; }
        }
        g->nb++;
    } while (!last);
    g->end = bp; size_t tr = (bp + 7) / 8; if (tr + 8 > g->inl) die("compressed data ends too early");
    if (le(g->in + tr) != crc32_(g->o, g->on) || le(g->in + tr + 4) != (u32)g->on) die("compressed data is damaged (checksum)");
    g->used = tr + 8;
}
static u8 *W; static u64 wb;
static void w(u32 v, int n) { for (int i = 0; i < n; i++, wb++) if ((v >> i) & 1) W[wb >> 3] |= 1 << (wb & 7); }
static void wh(Huf *h, int s) { if (!h->len[s]) die("kernel change doesn't fit (no code)"); for (int i = h->len[s] - 1; i >= 0; i--) w((h->code[s] >> i) & 1, 1); }
static void cp(const u8 *in, u64 a, u64 b) { for (; a < b; a++, wb++) if ((in[a >> 3] >> (a & 7)) & 1) W[wb >> 3] |= 1 << (wb & 7); }
/* overwrite m bytes at `at` in the unpacked data; returns the new gzip stream */
static u8 *regz(Gz *g, size_t at, const char *to, size_t m, size_t *len) {
    u8 *n = xm(g->on), *s = xm(g->on); memcpy(n, g->o, g->on); memcpy(s, g->o, g->on); memcpy(n + at, to, m);
    W = xm(g->used + 65536); wb = 0; u64 from = 0; size_t last = 0; Tok *T = g->T;
    for (size_t i = 0; i < g->nt; i++) {
        Tok *t = &T[i]; if (t->v == 256 || t->out + t->len <= at || t->out > at + (1 << 24)) continue; int bad = 0;
        for (u32 k = 0; k < t->len; k++) { u8 b = t->v == 258 ? g->in[(t->bit >> 3) + k] : t->v < 256 ? t->v : s[t->out + k - t->dist - 1]; if (b != n[t->out + k]) bad = 1; s[t->out + k] = n[t->out + k]; }
        if (!bad) continue;
        if (t->v == 258) die("kernel change doesn't fit (stored block)");
        cp(g->in, from, t->bit); for (u32 k = 0; k < t->len; k++) wh(&g->L[t->blk], n[t->out + k]);
        from = T[i + 1].bit; last = i;
    }
    size_t i = last + 1;             /* turn later matches of the same block into literals until the rest is byte-aligned again */
    while ((wb - from) & 7) {
        int need = (from - wb) & 7; size_t best = 0;
        for (size_t j = i; T[j].v != 256 && j < i + 4000; j++) if (T[j].v == 257) {
            int nb = 0, ok = 1; for (u32 k = 0; k < T[j].len; k++) { int z = g->L[T[j].blk].len[n[T[j].out + k]]; if (!z) ok = 0; nb += z; }
            int d = nb - (int)(T[j + 1].bit - T[j].bit); if (ok && d >= 0 && ((d - need) & 7) == 0) { best = j; break; } }
        if (!best) die("kernel change doesn't fit (alignment)");
        Tok *t = &T[best]; cp(g->in, from, t->bit); for (u32 k = 0; k < t->len; k++) wh(&g->L[t->blk], n[t->out + k]); from = T[best + 1].bit; i = best + 1;
    }
    cp(g->in, from, g->end); wb = (wb + 7) & ~7ull; w(crc32_(n, g->on), 16); w(crc32_(n, g->on) >> 16, 16); w(g->on, 16); w((u32)g->on >> 16, 16); *len = wb / 8;
    Gz c = {.in = W, .inl = *len}; gunzip(&c); if (c.used != *len || c.on != g->on || memcmp(c.o, n, g->on)) die("kernel change failed its own check");
    free(n); free(s); free(c.o); free(c.L); free(c.D); return W;
}

/* ---- device tree ---- */
typedef struct Prop { struct Prop *next; char *name; u8 *d; u32 n; } Prop;
typedef struct Node { struct Node *next, *kid, *up; char *name; Prop *p; } Node;
static char *why; static int fail(const char *f, ...) { va_list a; va_start(a, f); free(why); if (vasprintf(&why, f, a) < 0) why = 0; va_end(a); return 0; }
static Node *fdt_read(const u8 *b, u32 size) {
    u32 st = be(b + 8), str = be(b + 12), sn = be(b + 32), tn = be(b + 36); if (size < 40 || st > size || tn > size - st || str > size || sn > size - str || !sn || b[str + sn - 1]) die("damaged device tree");
    const u8 *p = b + st, *e = p + tn; Node *cur = 0, *root = 0;
    for (;;) {
        if (p + 4 > e) die("damaged device tree");
        u32 t = be(p); p += 4;
        if (t == 1) { Node *n = xm(sizeof *n); size_t l = strnlen((char *)p, e - p); if (p + l >= e) die("damaged device tree"); n->name = strdup((char *)p); p += (l + 4) & ~3ul; n->up = cur;
            if (cur) { Node **q = &cur->kid; while (*q) q = &(*q)->next; *q = n; } else if (root) die("damaged device tree"); else root = n;
            cur = n; }
        else if (t == 2) { if (!cur) die("damaged device tree"); cur = cur->up; }
        else if (t == 3) { if (!cur || p + 8 > e) die("damaged device tree"); u32 l = be(p), o = be(p + 4); p += 8; if (o >= sn || l > (size_t)(e - p)) die("damaged device tree");
            Prop *r = xm(sizeof *r), **q = &cur->p; r->name = strdup((char *)b + str + o); r->d = xm(l); memcpy(r->d, p, l); r->n = l; p += (l + 3) & ~3u; while (*q) q = &(*q)->next; *q = r; }
        else if (t == 9) break; else if (t != 4) die("damaged device tree");
    }
    if (!root || cur) die("damaged device tree"); return root;
}
static Prop *prop(Node *n, const char *k) { for (Prop *p = n->p; p; p = p->next) if (!strcmp(p->name, k)) return p; return 0; }
static void set(Node *n, const char *k, const void *d, u32 l) { Prop *p = prop(n, k); if (!p) { Prop **q = &n->p; while (*q) q = &(*q)->next; p = *q = xm(sizeof *p); p->name = strdup(k); } p->d = xm(l); memcpy(p->d, d, l); p->n = l; }
static int has(Node *n, const char *k, const char *s, u32 l) { Prop *p = prop(n, k); return p && p->n == l && !memcmp(p->d, s, l); }
/* nodes for which t(n) holds, whole tree */
static int walk(Node *n, int (*t)(Node *, const char *), const char *a, Node **r) { int c = 0; for (; n; n = n->next) { if (t(n, a) && !c++) *r = n; Node *x; int k = walk(n->kid, t, a, &x); if (k && !c) *r = x; c += k; } return c; }
static int byname(Node *n, const char *a) { return !strcmp(n->name, a); }
static int byprop(Node *n, const char *a) { return prop(n, a) != 0; }
static int bycomp(Node *n, const char *a) { return has(n, "compatible", a, strlen(a) + 1); }
static Node *one(Node *root, int (*t)(Node *, const char *), const char *a) { Node *r = 0; int c = walk(root, t, a, &r); if (c != 1) { fail("%s: expected once, found %d times", a, c); return 0; } return r; }
/* every edit already there: what is left of our patch after Magisk was installed or updated over it */
static int done(Node *root) {
    Node *g = 0, *n = 0; if (walk(root, byname, "skydroid_gpio_default", &g) != 1 || !walk(g->kid, byname, "radio_off", &n) || !walk(g->kid, byname, "speaker_on", &n)) return 0;
    return walk(root, byprop, "qcom,hvdcp-disable", &n) == 1 && !walk(root, byprop, "qcom,micro-usb", &n) && walk(root, bycomp, "qcom,qpnp-pdphy", &n) == 1 && has(n, "status", "okay", 5);
}
static int edit(Node *root, const char *fam) {
    int lt = !strcmp(fam, "LT9211"); Node *n, *g;
    static const char P[] = "gpio72\0gpio56\0gpio40\0gpio61";
    /* 1. pins of the power switches: own start states, released by the vendor driver (which gets pins of chips that aren't fitted) */
    struct { const char *prop, *state; u8 pin, lt, mipi, high, drive; } sw[] = {
        {"cx6602_vcc_en,gpio", "radio_off", 40, 43, 43, 0, 2}, {"fun_en,gpio", "fan_off", 55, 31, 42, 0, 2}, {"perp_vcc_en,gpio", "mcu_on", 72, 30, 30, 1, 8},
        {"usbA_5v_en,gpio", "usba_on", 56, 28, 28, 1, 8}, {"rtl8152_vcc_en,gpio", "eth_on", 61, 66, 31, 1, 8}, {"audio_spk_en,gpio", "speaker_on", 12, 29, 29, 1, 2}};
    /* the display bridge is only switched on in LT9211 images: the image must be for this hardware type */
    if (!(n = one(root, byname, "lt9211@2d"))) return 0;
    if (has(n, "status", "disabled", 9) == lt) return fail("this boot image is for the other hardware type (%s)", lt ? "MIPI" : "LT9211");
    if (done(root)) return 2;
    if (!(g = one(root, byname, "skydroid_gpio_default"))) return 0;
    int gone = 0;
    for (Node **q = &g->kid; *q;) { if ((!strcmp((*q)->name, "mux") || !strcmp((*q)->name, "config")) && has(*q, "pins", P, sizeof P)) { *q = (*q)->next; gone++; } else q = &(*q)->next; }
    if (gone != 2) return fail("switch pins: expected 2 groups, found %d", gone);
    Node **at = &g->kid;
    for (int i = 0; i < 6; i++) {
        if (!(n = one(root, byprop, sw[i].prop))) return 0;
        Prop *p = prop(n, sw[i].prop); if (p->n != 12 || be(p->d + 4) != sw[i].pin || be(p->d + 8)) return fail("%s is not on pin %d", sw[i].prop, sw[i].pin);
        pbe(p->d + 4, lt ? sw[i].lt : sw[i].mipi);
        Node *k = xm(sizeof *k); char pin[8]; u8 dr[4]; pbe(dr, sw[i].drive); k->name = strdup(sw[i].state); k->up = g;
        set(k, sw[i].high ? "output-high" : "output-low", "", 0); set(k, "bias-disable", "", 0); set(k, "drive-strength", dr, 4); set(k, "function", "gpio", 5);
        set(k, "pins", pin, snprintf(pin, sizeof pin, "gpio%d", sw[i].pin) + 1); k->next = *at; *at = k; at = &k->next;
    }
    const char *off[] = {"tca8418@34", "nq@28"};          /* not fitted; their pins are the ones handed out above */
    for (int i = 0; i < 2; i++) { if (!(n = one(root, byname, off[i]))) return 0; set(n, "status", "disabled", 9); }
    /* 2. USB-PD: Type-C mode instead of micro-USB, PD controller on, USB follows it, no Quick Charge */
    if (!(n = one(root, byprop, "qcom,micro-usb"))) return 0;
    for (Prop *p = n->p; p; p = p->next) if (!strcmp(p->name, "qcom,micro-usb")) p->name = "qcom,hvdcp-disable";
    if (!(n = one(root, bycomp, "qcom,qpnp-pdphy"))) return 0;
    if (!has(n, "status", "disabled", 9) || !prop(n, "phandle") || prop(n, "phandle")->n != 4) return fail("USB-PD controller has an unexpected state");
    set(n, "status", "okay", 5); u8 *ph = prop(n, "phandle")->d;
    if (!(n = one(root, byname, "ssusb@a800000"))) return 0;
    if (!prop(n, "extcon") || prop(n, "extcon")->n != 4) return fail("USB controller has an unexpected state");
    set(n, "extcon", ph, 4);
    if (lt) { static const char V[] = "wait,slotselect,verify"; Node *f = one(root, byprop, "fsmgr_flags"); if (!f) { Node *s = one(root, byname, "vendor"); f = s; }
        if (f && has(f, "fsmgr_flags", "wait,slotselect", 16)) return 1; if (!f || !has(f, "fsmgr_flags", V, sizeof V)) return fail("fsmgr_flags is not \"%s\"", V); set(f, "fsmgr_flags", "wait,slotselect", 16); }
    return 1;
}
static u8 *S; static u32 sl; static u8 *O; static u32 ol;
static u32 str(const char *k) { for (u32 i = 0; i < sl; i += strlen((char *)S + i) + 1) if (!strcmp((char *)S + i, k)) return i; u32 r = sl; strcpy((char *)S + sl, k); sl += strlen(k) + 1; return r; }
static void o4(u32 v) { pbe(O + ol, v); ol += 4; }
static void emit(Node *n) {
    o4(1); strcpy((char *)O + ol, n->name); ol += (strlen(n->name) + 4) & ~3u;
    for (Prop *p = n->p; p; p = p->next) { o4(3); o4(p->n); o4(str(p->name)); memcpy(O + ol, p->d, p->n); ol += (p->n + 3) & ~3u; }
    for (Node *k = n->kid; k; k = k->next) emit(k);
    o4(2);
}
static u8 *fdt_write(const u8 *old, u32 on, Node *root, u32 *len) {
    u32 rs = be(old + 16), st = be(old + 8), str0 = be(old + 12), sn = be(old + 32), cap = on + 65536;
    if (st < rs) die("unexpected device tree layout");
    S = xm(sn + 4096); memcpy(S, old + str0, sn); sl = sn; O = xm(cap); ol = st; memcpy(O, old, st); emit(root); o4(9);
    u32 so = ol; if (ol + sl > cap) die("device tree too big"); memcpy(O + ol, S, sl); ol += sl; while (ol & 3) ol++;
    pbe(O + 4, ol); pbe(O + 12, so); pbe(O + 32, sl); pbe(O + 36, so - st); *len = ol; free(S); return O;
}

/* ---- ramdisk ---- */
static u32 hex8(const u8 *p) { u32 v = 0; for (int i = 0; i < 8; i++) { int c = p[i]; v = v << 4 | (c <= '9' ? c - '0' : (c | 32) - 'a' + 10); } return v; }
static u8 *orig_init; static u32 orig_len;
/* 0 clean, 1 Magisk */
static int ramdisk(const u8 *r, u32 n) {
    Gz g = {.in = r, .inl = n}; gunzip(&g); int more = 0; for (size_t i = g.used; i < n; i++) if (r[i]) more = 1;
    int init = 0, adbd = 0, mcfg = 0, orig = 0, h30 = 0, end = 0, extra = 0; size_t i = 0;
    while (i + 110 <= g.on && !memcmp(g.o + i, "070701", 6)) {
        u32 fs = hex8(g.o + i + 54), ns = hex8(g.o + i + 94); if (i + 110 + ns > g.on || !ns || fs > g.on) break;
        const char *a = (char *)g.o + i + 110; if (g.o[i + 110 + ns - 1]) break;
        if (!strcmp(a, "TRAILER!!!")) { end = 1; break; }
        if (!strcmp(a, "init")) { size_t d = (i + 110 + ns + 3) & ~3ul; if (d + fs > g.on || fs < 65536 || memcmp(g.o + d, "\177ELF", 4)) die("/init is not a program"); orig_init = xm(fs); memcpy(orig_init, g.o + d, fs); orig_len = fs; }
        init |= !strcmp(a, "init"); adbd |= !strcmp(a, "sbin/adbd"); mcfg |= !strcmp(a, ".backup/.magisk"); orig |= !strcmp(a, ".backup/init"); h30 |= strstr(a, "h30") != 0;
        if (!strncmp(a, "overlay.d/", 10) && strcmp(a, "overlay.d/sbin") && !strstr(a, "magisk") && !strstr(a, "stub.xz") && !strstr(a, "init-ld")) { extra++; if (!strstr(a, "h30")) printf("extra=%s\n", a); }
        i = (i + 110 + ns + 3) & ~3ul; i = (i + fs + 3) & ~3ul;
    }
    free(g.o); free(g.L); free(g.D);
    if (!end || !init || !adbd) die("the startup files have an unknown layout");
    if (h30) die("it already contains H30NG parts");
    if (more) die("there are extra startup files behind the original ones");
    if (mcfg != orig || (extra && !mcfg)) die("the startup files were changed in an unknown way");
    return mcfg;
}

/* forget what is cached of a partition that was just written, so that the next read really comes from the storage */
static int evict(const char *n) {
    int f = open(n, O_RDWR); if (f < 0) die("can't open %s", n);
    if (fsync(f) || posix_fadvise(f, 0, 0, POSIX_FADV_DONTNEED)) die("can't flush %s", n); close(f); printf("ok=1\n"); return 0;
}
/* the image's own /init as a small archive: .backup/init (gzip without compression) */
static u8 *backup_init(size_t *len) {
    u8 *a = xm(orig_len + 1024), *p = a; const char *N[] = {".backup/init", "TRAILER!!!"};
    for (int i = 0; i < 2; i++) {
        u32 fs = i ? 0 : orig_len, ns = strlen(N[i]) + 1;
        p += sprintf((char *)p, "070701%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X", 722000 + i, i ? 0 : 0100750, 0, 0, 1, 0, fs, 0, 0, 0, 0, ns, 0);
        memcpy(p, N[i], ns); p += ns; while ((p - a) & 3) *p++ = 0; memcpy(p, orig_init, fs); p += fs; while ((p - a) & 3) *p++ = 0;
    }
    while ((p - a) & 511) *p++ = 0;
    size_t n = p - a, at = 0; u8 *z = xm(n + n / 65535 * 5 + 64), *q = z; static const u8 H[10] = {0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 3}; memcpy(q, H, 10); q += 10;
    while (at < n) { u32 m = n - at > 65535 ? 65535 : n - at; *q++ = at + m == n; *q++ = m; *q++ = m >> 8; *q++ = ~m; *q++ = ~m >> 8; memcpy(q, a + at, m); q += m; at += m; }
    ple(q, crc32_(a, n)); ple(q + 4, n); q += 8; free(a); *len = q - z;
    Gz t = {.in = z, .inl = *len}; gunzip(&t); if (t.used != *len || t.on != n) die("backup of /init failed its own check"); return z;
}
/* Take Quick Charge out of the charger driver (smb-lib), beyond the driver's own "disabled", which only stops the voltage changes:
 *  1. smblib_hvdcp_enable_vote_callback writes 0x04 = "keep detecting" to register 0x1362 when disabled  -> 0
 *  2. smblib_handle_usb_source_change lets USB-PD start at once for computers, but for wall chargers only when the Quick Charge
 *     detection is over (never comes now, took 1.8 s before) -> jump to the part that releases the lock "HVDCP_TIMEOUT_VOTER"
 * Found by the instructions around them and, for 2, by the address of that name. Returns 2 when both are found (done or to do). */
typedef struct { size_t at; u8 to[4]; } Ed;
static int quickcharge(const Gz *g, Ed *e, int *ne) {
    const u8 *k = g->o, *nm; size_t n = g->on & ~3ul, h1 = 0, h2 = 0; int c1 = 0, c2 = 0; *ne = 0;
    if (count(k, g->on, "HVDCP_TIMEOUT_VOTER", 20, &nm) != 1) return 0;
    for (size_t i = 0; i + 52 <= n; i += 4) {
        const u8 *q = k + i; u32 a = le(q);
        if (a == 0x6b1f027f && le(q + 4) == 0x52800883 && (le(q + 8) & ~0x80u) == 0x52800004 && le(q + 12) == 0x2a0303e2 && le(q + 20) == 0x52826c41) { h1 = i + 8; c1++; }
        if ((a & 0xffc003ff) != 0xf9400260 || le(q + 12) != 0x52800002 || le(q + 16) != 0x52800003 || le(q + 24) != 0x14000009 || le(q + 32) != 0x360000e0 || le(q + 40) != 0x52800100 || le(q + 48) != 0xd2801f43) continue;
        u32 ad = le(q + 4), im = le(q + 8); if ((ad & 0x9f00001f) != 0x90000001 || (im & 0xffc003ff) != 0x91000021) continue;
        int64_t pg = (int64_t)((ad >> 5 & 0x7ffff) << 2 | (ad >> 29 & 3)); if (pg >> 20) pg -= 1 << 21;
        if ((int64_t)((i + 4) & ~0xfffull) + pg * 4096 + (im >> 10 & 0xfff) != nm - k) continue;
        u32 x = le(q + 28); if (x != 0x17fffff9 && (x & 0xffc003ff) != 0xb9400260) continue;
        h2 = i + 28; c2++;
    }
    if (c1 != 1 || c2 != 1) return 0;
    if (le(k + h1) != 0x52800004) { e[*ne].at = h1; ple(e[(*ne)++].to, 0x52800004); }
    if (le(k + h2) != 0x17fffff9) { e[*ne].at = h2; ple(e[(*ne)++].to, 0x17fffff9); }
    return 2;
}
int main(int c, char **v) {
    if (c == 3 && !strcmp(v[1], "evict")) return evict(v[2]);
    int patch = c == 7 && !strcmp(v[1], "patch"); if (!patch && !(c == 4 && !strcmp(v[1], "check"))) { fprintf(stderr, "usage: h30patch check IMAGE FAMILY | patch IMAGE FAMILY own.gz magisk.gz OUT\n"); return 2; }
    const char *fam = v[3]; if (strcmp(fam, "LT9211") && strcmp(fam, "MIPI")) die("unknown hardware type %s", fam);
    size_t n; u8 *b = rd(v[2], MAXIMG, &n); if (n < PG || memcmp(b, "ANDROID!", 8)) die("not a boot image");
    u32 k = le(b + 8), r = le(b + 16), s2 = le(b + 24); if (le(b + 36) != PG || s2 || !k || !r || k > MAXIMG || r > MAXIMG || PG + UP(k) + UP(r) > n) die("unexpected boot image layout");
    u32 size = PG + UP(k) + UP(r); printf("size=%u\n", size); u8 *ker = b + PG, *ram = b + PG + UP(k);
    if (le(b + 40) != 0) die("unexpected boot image version");
    if (memcmp(b + 576, (u8[20]){0}, 20) == 0) printf("note=no checksum in the image\n"); else { u8 id[20]; bootid(ker, k, ram, r, id); if (memcmp(id, b + 576, 20)) die("the boot image is damaged (checksum)"); }
    Gz g = {.in = ker, .inl = k, .keep = 1}; gunzip(&g);
    const u8 *lv; if (count(g.o, g.on, "Linux version ", 14, &lv)) printf("kernel=%.*s\n", (int)strcspn((char *)lv, "\n"), lv);
    int magisk = ramdisk(ram, r); printf("layout=%s\n", magisk ? "magisk" : "clean");
    const u8 *at; int skip = count(g.o, g.on, "skip_initramfs", 15, &at), want = count(g.o, g.on, "want_initramfs", 15, 0); size_t zl = g.used; u8 *z = ker;
    Ed ed[3]; int ne = 0; printf("quickcharge=%s\n", quickcharge(&g, ed, &ne) ? "out" : "left");
    if (skip == 1 && !want) { ed[ne].at = at - g.o; memcpy(ed[ne++].to, "want", 4); } else if (skip || want != 1) die("the kernel doesn't have the expected start option (%d, %d)", skip, want);
    size_t kused = g.used;
    if (patch) for (int i = 0; i < ne; i++) {                 /* one change per pass: after each one the stream is complete and checked */
        z = regz(&g, ed[i].at, (char *)ed[i].to, 4, &zl);
        if (i < ne - 1) { free(g.o); free(g.T); free(g.L); free(g.D); g = (Gz){.in = z, .inl = zl, .keep = 1}; gunzip(&g); }
    }
    u8 *dt = ker + kused, *hit = 0, *nd = 0; u32 dn = k - kused, i = 0, hn = 0, nn = 0; int all = 0, boards = 0, fits = 0; char *w1 = 0;
    while (i < dn) {
        if (dn - i < 40 || be(dt + i) != 0xd00dfeed || be(dt + i + 4) < 40 || be(dt + i + 4) > dn - i) die("unexpected data behind the kernel");
        u32 l = be(dt + i + 4); Node *root = fdt_read(dt + i, l); all++;
        Prop *m = prop(root, "model"), *id = prop(root, "qcom,msm-id"), *bd = prop(root, "qcom,board-id"), *pm = prop(root, "qcom,pmic-id");
        int mtp = id && bd && id->n == 8 && bd->n == 8 && be(id->d) == 0x13d && be(bd->d) == 8 && be(bd->d + 4) == 0
            && pm && pm->n >= 8 && be(pm->d) == 0x1001b && be(pm->d + 4) == 0x101011a;     /* what every H30 reports */
        boards += mtp;
        int e = mtp ? edit(root, fam) : 0;
        if (e) { fits++; hit = dt + i; hn = l; if (e == 2) { nd = hit; nn = l; printf("dt_done=1\n"); } else nd = fdt_write(dt + i, l, root, &nn); printf("dt=%d\nmodel=%.*s\n", all - 1, m ? (int)m->n - 1 : 0, m ? (char *)m->d : ""); }
        else if (mtp && !w1 && why) w1 = strdup(why);
        i += l;
    }
    if (fits != 1) die("device tree: %d of %d for this board fit%s%s", fits, boards, w1 ? ", " : "", w1 ? w1 : "");
    if (!patch) { printf("ok=1\n"); return 0; }
    size_t xn; u8 *x = rd(v[magisk ? 5 : 4], 16 << 20, &xn); { Gz t = {.in = x, .inl = xn}; gunzip(&t); }
    if (!magisk) { size_t bn; u8 *bi = backup_init(&bn), *y = xm(((xn + 3) & ~3ul) + bn); memcpy(y, x, xn); xn = (xn + 3) & ~3ul; memcpy(y + xn, bi, bn); xn += bn; x = y; }
    u32 pre = hit - dt, k2 = zl + pre + nn + (dn - pre - hn), r2 = ((r + 3) & ~3u) + xn; u64 tot = (u64)PG + UP(k2) + UP(r2); if (tot > MAXIMG) die("the result doesn't fit the boot partition");
    u8 *o = xm(tot), *q = o + PG; memcpy(o, b, PG); memcpy(q, z, zl); q += zl; memcpy(q, dt, pre); q += pre; memcpy(q, nd, nn); q += nn; memcpy(q, hit + hn, dn - pre - hn);
    q = o + PG + UP(k2); memcpy(q, ram, r); memcpy(q + ((r + 3) & ~3u), x, xn);
    char *cmd = (char *)o + 64, *at2; static const char add[] = " rdinit=/h30init"; o[575] = 0;      /* start options: patches up to 1.8 used rdinit */
    if ((at2 = strstr(cmd, add))) memmove(at2, at2 + sizeof add - 1, strlen(at2 + sizeof add - 1) + 1);
    if (strstr(cmd, "rdinit=")) die("the start options were changed in an unknown way");
    /* after a kernel crash: restart (after 5 s) instead of waiting in crash-dump mode, so a slot that can't start falls back by itself */
    static const char dl[] = " msm_poweroff.download_mode=0";
    if (!strstr(cmd, "msm_poweroff.download_mode=")) { if (strlen(cmd) + sizeof dl > 512) die("no room for the start options"); strcat(cmd, dl); }
    { size_t l = strlen(cmd); memset(cmd + l, 0, 512 - l); }
    ple(o + 8, k2); ple(o + 16, r2); memset(o + 576, 0, 32); bootid(o + PG, k2, o + PG + UP(k2), r2, o + 576);
    FILE *f = fopen(v[6], "wb"); if (!f || fwrite(o, 1, tot, f) != tot || fclose(f)) die("can't write %s", v[6]);
    printf("patched_size=%llu\nok=1\n", (unsigned long long)tot); return 0;
}
