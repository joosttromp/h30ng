/*
 * h30ng_lua: Lua tool-script host for H30NG (ExpressLRS elrs.lua, mLRS mLRS.lua, ...).
 * Lua 5.3.6 (as EdgeTX) + the part of the EdgeTX Lua API that radio tool scripts use, on an 800x480 virtual screen.
 * Runs as a plain process (no root): the H30NG app (or a test tool on the Pi) talks to it over stdin/stdout, one line
 * per message. The CRSF transport (SKY MCU c0/c1/c2) stays in the app; this process only sees frames as hex.
 *
 * stdin:
 *   font <size 0-5> <bold 0/1> <line height> <ascent> <w32> ... <w126>   text metrics (px) measured by the renderer
 *   pal <index> <rrggbb>          theme colour (indices: see COL_*)
 *   load <path>                   load a script, call its init()      -> "ok" | "err <msg>"
 *   rx <hex>                      CRSF frame from the module (addr len type payload crc)
 *   run <event>                   one run() cycle; event = 0 | ENTER | EXIT | NEXT | PREV | ENTER_LONG | MENU | PAGE_NEXT | PAGE_PREV
 *   quit
 * stdout (for "run"):
 *   tx <hex>                      CRSF frame for the module (one per crossfireTelemetryPush)
 *   frame W H ... end             the whole screen, only when it changed:
 *       C rrggbb | F x y w h rrggbb | B x y w h t rrggbb | L x1 y1 x2 y2 dotted rrggbb |
 *       P x0 y0 x1 y1 x2 y2 rrggbb | T x y size bold rrggbb <text>      (text: rest of the line)
 *   log <text>                    print() from the script
 *   ret <n>                       run() returned n (non-zero: the script wants to exit) | "err <msg>" (script stopped)
 *
 * Build (Pi): see build.sh (static aarch64, also runs on the Pi itself for tests).
 */
#include <ctype.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"

#define LCD_W 800
#define LCD_H 480

/* ---- flags (our own values; scripts only use the names) ---- */
#define F_INVERS   0x0001
#define F_BLINK    0x0002
#define F_RIGHT    0x0004
#define F_CENTER   0x0008
#define F_VCENTER  0x0010
#define F_SHADOWED 0x0020
#define F_PREC1    0x0040
#define F_PREC2    0x0080
#define F_BOLD     0x0100
#define F_LEADING0 0x0200
#define F_SIZE_SH  10            /* 3 bits: 0 STD, 1 TIN, 2 SML, 3 MID, 4 DBL, 5 XXL */
#define F_RGB      0x8000
#define COLOR_SH   16

enum { COL_DEFAULT = 0, COL_CUSTOM, COL_PRIMARY1, COL_PRIMARY2, COL_PRIMARY3, COL_SECONDARY1, COL_SECONDARY2,
       COL_SECONDARY3, COL_FOCUS, COL_EDIT, COL_ACTIVE, COL_WARNING, COL_DISABLED, COL_N };
/* dark theme default (EdgeTX roles: PRIMARY1 text, PRIMARY2 text on accents, SECONDARY1 accent text / title bars,
 * SECONDARY3 background); the app sends its own with "pal" */
static uint32_t pal[COL_N] = {
    0xE6E8EC, 0xFFFFFF, 0xE6E8EC, 0xFFFFFF, 0x9AA3AF, 0x4C8DF6, 0x2A313B, 0x161B22, 0x2F81F7, 0x15803D, 0xF5A524,
    0xE5484D, 0x6B7280,
};

/* ---- events ---- */
#define EV_PREV 101
#define EV_NEXT 102
#define EV_ENTER 103
#define EV_ENTER_LONG 104
#define EV_EXIT 105
#define EV_MENU 106
#define EV_MENU_LONG 107
#define EV_PAGE_PREV 108
#define EV_PAGE_NEXT 109
#define EV_TOUCH_FIRST 120
#define EV_TOUCH_BREAK 121
#define EV_TOUCH_SLIDE 122
#define EV_TOUCH_TAP 123

/* ---- font metrics ---- */
typedef struct { int h, asc; float w[95]; } font_t;
static font_t fonts[6][2];
static const int def_px[6] = { 16, 10, 13, 22, 32, 48 };

static void fonts_default(void)
{
    for (int s = 0; s < 6; s++)
        for (int b = 0; b < 2; b++) {
            font_t *f = &fonts[s][b];
            f->h = def_px[s] * 4 / 3;
            f->asc = def_px[s];
            for (int i = 0; i < 95; i++) f->w[i] = def_px[s] * (b ? 0.6f : 0.56f);
        }
}

static int text_width(const char *t, size_t n, int size, int bold)
{
    const font_t *f = &fonts[size][bold];
    float w = 0;
    for (size_t i = 0; i < n; i++) {
        unsigned char c = (unsigned char)t[i];
        if (c >= 0x80 && c < 0xC0) continue;          /* UTF-8 continuation */
        w += (c >= 32 && c < 127) ? f->w[c - 32] : f->w['M' - 32];
    }
    return (int)(w + 0.5f);
}

/* ---- display list ---- */
static char *dl; static size_t dl_len, dl_cap;     /* script drawing (kept between runs, like the radio screen) */
static char *ov; static size_t ov_len, ov_cap;     /* popups: rebuilt every run */
static int in_overlay;
static uint64_t last_hash; static int had_overlay;
static int last_x;                                  /* lcd.getLastPos */

static void bput(char **b, size_t *len, size_t *cap, const char *s, size_t n)
{
    if (*len + n + 1 > *cap) {
        size_t c = *cap ? *cap * 2 : 8192;
        while (c < *len + n + 1) c *= 2;
        char *nb = realloc(*b, c);
        if (!nb) { fprintf(stderr, "out of memory\n"); exit(3); }
        *b = nb; *cap = c;
    }
    memcpy(*b + *len, s, n); *len += n; (*b)[*len] = 0;
}

static void op(const char *fmt, ...)
{
    char tmp[1024];
    va_list ap; va_start(ap, fmt);
    int n = vsnprintf(tmp, sizeof tmp - 2, fmt, ap);
    va_end(ap);
    if (n < 0) return;
    if (n > (int)sizeof tmp - 3) n = (int)sizeof tmp - 3;
    tmp[n++] = '\n';
    if (in_overlay) bput(&ov, &ov_len, &ov_cap, tmp, (size_t)n);
    else {
        if (dl_len > (4u << 20)) return;          /* runaway script: cap the list */
        bput(&dl, &dl_len, &dl_cap, tmp, (size_t)n);
    }
}

static uint64_t fnv(const char *p, size_t n, uint64_t h)
{
    for (size_t i = 0; i < n; i++) { h ^= (unsigned char)p[i]; h *= 1099511628211ull; }
    return h;
}

static void frame_flush(void)
{
    uint64_t h = fnv(ov, ov_len, fnv(dl, dl_len, 14695981039346656037ull));
    if (h == last_hash) return;
    last_hash = h;
    printf("frame %d %d\n", LCD_W, LCD_H);
    if (dl_len) fwrite(dl, 1, dl_len, stdout);
    if (ov_len) fwrite(ov, 1, ov_len, stdout);
    printf("end\n");
}

/* ---- colours ---- */
static uint32_t colour(lua_Integer flags, int def)
{
    if (flags & F_RGB) return (uint32_t)((flags >> COLOR_SH) & 0xFFFFFF);
    int idx = (int)((flags >> COLOR_SH) & 0xFF);
    if (idx <= 0 || idx >= COL_N) idx = def;
    return pal[idx];
}
static lua_Integer rgbflag(uint32_t rgb) { return ((lua_Integer)(rgb & 0xFFFFFF) << COLOR_SH) | F_RGB; }

static lua_Integer optflags(lua_State *L, int i)
{
    if (lua_isnoneornil(L, i)) return 0;
    if (lua_isinteger(L, i)) return lua_tointeger(L, i);
    if (lua_isnumber(L, i)) return (lua_Integer)lua_tonumber(L, i);
    return 0;
}
static int iarg(lua_State *L, int i) { return (int)luaL_checknumber(L, i); }

/* ---- lcd ---- */
static int l_clear(lua_State *L)
{
    dl_len = 0; if (dl) dl[0] = 0;
    uint32_t c = lua_isnoneornil(L, 1) ? pal[COL_SECONDARY3] : colour(optflags(L, 1), COL_SECONDARY3);
    op("C %06x", c);
    return 0;
}

static void text_op(const char *t, size_t n, int x, int y, lua_Integer fl, int has_col)
{
    int size = (int)((fl >> F_SIZE_SH) & 7); if (size > 5) size = 0;
    int bold = (fl & F_BOLD) ? 1 : 0;
    int w = text_width(t, n, size, bold), h = fonts[size][bold].h;
    if (fl & F_RIGHT) x -= w;
    else if (fl & F_CENTER) x -= w / 2;
    if (fl & F_VCENTER) y -= h / 2;
    uint32_t col = has_col ? colour(fl, COL_PRIMARY1) : pal[COL_PRIMARY1];
    if (fl & F_INVERS) {
        op("F %d %d %d %d %06x", x - 2, y, w + 4, h, pal[(fl & F_BLINK) ? COL_EDIT : COL_FOCUS]);   /* INVERS + BLINK = being edited */
        col = pal[COL_PRIMARY2];
    }
    char clean[512]; size_t k = 0;
    for (size_t i = 0; i < n && k < sizeof clean - 1; i++) {
        unsigned char c = (unsigned char)t[i];
        clean[k++] = (c < 32 || c == 127) ? ' ' : (char)c;
    }
    clean[k] = 0;
    op("T %d %d %d %d %06x %s", x, y, size, bold, col, clean);
    last_x = x + w;
}

static int l_drawText(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2);
    size_t n; const char *t = luaL_tolstring(L, 3, &n);
    lua_Integer fl = optflags(L, 4);
    text_op(t, n, x, y, fl, 1);
    return 0;
}

static int l_drawNumber(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2);
    lua_Integer v = (lua_Integer)luaL_checknumber(L, 3), fl = optflags(L, 4);
    char b[48];
    if (fl & F_PREC2) snprintf(b, sizeof b, "%s%lld.%02lld", v < 0 ? "-" : "", llabs(v) / 100, llabs(v) % 100);
    else if (fl & F_PREC1) snprintf(b, sizeof b, "%s%lld.%lld", v < 0 ? "-" : "", llabs(v) / 10, llabs(v) % 10);
    else snprintf(b, sizeof b, "%lld", (long long)v);
    text_op(b, strlen(b), x, y, fl, 1);
    return 0;
}

static int l_sizeText(lua_State *L)
{
    size_t n; const char *t = luaL_tolstring(L, 1, &n);
    lua_Integer fl = optflags(L, 2);
    int size = (int)((fl >> F_SIZE_SH) & 7); if (size > 5) size = 0;
    int bold = (fl & F_BOLD) ? 1 : 0;
    lua_pushinteger(L, text_width(t, n, size, bold));
    lua_pushinteger(L, fonts[size][bold].h);
    return 2;
}

static int l_getTextWidth(lua_State *L)
{
    size_t n; const char *t = luaL_tolstring(L, 1, &n);
    lua_Integer cnt = lua_isnoneornil(L, 2) ? (lua_Integer)n : (lua_Integer)luaL_checknumber(L, 2);
    if (cnt < 0 || cnt > (lua_Integer)n) cnt = (lua_Integer)n;
    lua_Integer fl = optflags(L, 3);
    int size = (int)((fl >> F_SIZE_SH) & 7); if (size > 5) size = 0;
    lua_pushinteger(L, text_width(t, (size_t)cnt, size, (fl & F_BOLD) ? 1 : 0));
    return 1;
}

static int l_getLastPos(lua_State *L) { lua_pushinteger(L, last_x); return 1; }
static int l_getLastRightPos(lua_State *L) { lua_pushinteger(L, last_x); return 1; }

static int l_drawFilledRectangle(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2), w = iarg(L, 3), h = iarg(L, 4);
    lua_Integer fl = optflags(L, 5);
    if (w > 0 && h > 0) op("F %d %d %d %d %06x", x, y, w, h, colour(fl, COL_PRIMARY1));
    return 0;
}

static int l_drawRectangle(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2), w = iarg(L, 3), h = iarg(L, 4);
    lua_Integer fl = optflags(L, 5);
    int t = lua_isnoneornil(L, 6) ? 1 : iarg(L, 6);
    if (w > 0 && h > 0) op("B %d %d %d %d %d %06x", x, y, w, h, t < 1 ? 1 : t, colour(fl, COL_PRIMARY1));
    return 0;
}

static int l_drawLine(lua_State *L)
{
    int x1 = iarg(L, 1), y1 = iarg(L, 2), x2 = iarg(L, 3), y2 = iarg(L, 4);
    lua_Integer pattern = optflags(L, 5), fl = optflags(L, 6);
    op("L %d %d %d %d %d %06x", x1, y1, x2, y2, (pattern != 0 && (pattern & 0xFF) != 0xFF) ? 1 : 0, colour(fl, COL_PRIMARY1));
    return 0;
}

static int l_drawPoint(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2);
    op("F %d %d 1 1 %06x", x, y, colour(optflags(L, 3), COL_PRIMARY1));
    return 0;
}

static int l_drawFilledTriangle(lua_State *L)
{
    int v[6]; for (int i = 0; i < 6; i++) v[i] = iarg(L, i + 1);
    op("P %d %d %d %d %d %d %06x", v[0], v[1], v[2], v[3], v[4], v[5], colour(optflags(L, 7), COL_PRIMARY1));
    return 0;
}

static int l_drawGauge(lua_State *L)
{
    int x = iarg(L, 1), y = iarg(L, 2), w = iarg(L, 3), h = iarg(L, 4);
    double fill = luaL_checknumber(L, 5), max = luaL_checknumber(L, 6);
    uint32_t c = colour(optflags(L, 7), COL_FOCUS);
    if (w <= 0 || h <= 0) return 0;
    op("B %d %d %d %d 1 %06x", x, y, w, h, c);
    if (max > 0 && fill > 0) {
        int fw = (int)((w - 2) * (fill > max ? 1.0 : fill / max));
        if (fw > 0) op("F %d %d %d %d %06x", x + 1, y + 1, fw, h - 2, c);
    }
    return 0;
}

static int l_RGB(lua_State *L)
{
    uint32_t rgb;
    if (lua_gettop(L) >= 3) rgb = (uint32_t)((iarg(L, 1) & 255) << 16 | (iarg(L, 2) & 255) << 8 | (iarg(L, 3) & 255));
    else {                                           /* RGB(rgb565) */
        uint32_t c = (uint32_t)iarg(L, 1);
        rgb = ((c >> 11 & 31) * 255 / 31) << 16 | ((c >> 5 & 63) * 255 / 63) << 8 | (c & 31) * 255 / 31;
    }
    lua_pushinteger(L, rgbflag(rgb));
    return 1;
}

static int l_setColor(lua_State *L)
{
    lua_Integer idx = optflags(L, 1), c = optflags(L, 2);
    int i = (int)((idx >> COLOR_SH) & 0xFF);
    if (!(idx & F_RGB) && i > 0 && i < COL_N) pal[i] = colour(c, COL_SECONDARY1);
    return 0;
}

static int l_getColor(lua_State *L)
{
    lua_Integer idx = optflags(L, 1);
    lua_pushinteger(L, rgbflag(colour(idx, COL_SECONDARY1)));
    return 1;
}

static int l_noop(lua_State *L) { (void)L; return 0; }

/* ---- popups (drawn on top, every run) ---- */
static int cur_event;
static int popup(lua_State *L, const char *title, const char *msg, int ev, int confirm)
{
    in_overlay = 1;
    int w = 600, h = 150, x = (LCD_W - w) / 2, y = (LCD_H - h) / 2;
    op("F %d %d %d %d %06x", x, y, w, h, pal[COL_SECONDARY2]);
    op("B %d %d %d %d 2 %06x", x, y, w, h, pal[COL_FOCUS]);
    if (title) text_op(title, strlen(title), x + 20, y + 20, F_BOLD | (3 << F_SIZE_SH), 0);
    if (msg) text_op(msg, strlen(msg), x + 20, y + 70, 0, 0);
    if (confirm) {
        const char *hint = "OK = confirm    Back = cancel";
        text_op(hint, strlen(hint), x + w - 20, y + h - 35, F_RIGHT | (2 << F_SIZE_SH), 0);
    }
    in_overlay = 0;
    if (ev == EV_ENTER) { lua_pushstring(L, "OK"); return 1; }
    if (ev == EV_EXIT) { lua_pushstring(L, "CANCEL"); return 1; }
    lua_pushnil(L);
    return 1;
}

static int l_popupConfirmation(lua_State *L)
{
    const char *title = luaL_optstring(L, 1, "");
    const char *msg = NULL; int ev;
    if (lua_gettop(L) >= 3) { msg = lua_isstring(L, 2) ? lua_tostring(L, 2) : NULL; ev = (int)optflags(L, 3); }
    else ev = (int)optflags(L, 2);
    return popup(L, title, msg, ev, 1);
}

static int l_popupWarning(lua_State *L)
{
    const char *msg = luaL_optstring(L, 1, "");
    return popup(L, "Warning", msg, (int)optflags(L, 2), 0);
}

/* ---- time, version, model ---- */
static double t0;
static double now_s(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return ts.tv_sec + ts.tv_nsec / 1e9; }
static int l_getTime(lua_State *L) { lua_pushinteger(L, (lua_Integer)((now_s() - t0) * 100) + 1000); return 1; }

static int l_getVersion(lua_State *L)
{
    lua_pushstring(L, "2.10.5");
    lua_pushstring(L, "h30ng");
    lua_pushinteger(L, 2); lua_pushinteger(L, 10); lua_pushinteger(L, 5);
    lua_pushstring(L, "EdgeTX");
    return 6;
}

static int l_getModule(lua_State *L)
{
    int i = (int)luaL_checknumber(L, 1);
    if (i < 0 || i > 1) { lua_pushnil(L); return 1; }
    lua_newtable(L);
    lua_pushinteger(L, i == 1 ? 5 : 0); lua_setfield(L, -2, "Type");      /* 1 = external = the jack, CRSF */
    lua_pushinteger(L, 0); lua_setfield(L, -2, "subType");
    lua_pushinteger(L, 0); lua_setfield(L, -2, "modelId");
    lua_pushinteger(L, 0); lua_setfield(L, -2, "firstChannel");
    lua_pushinteger(L, i == 1 ? 16 : 0); lua_setfield(L, -2, "channelsCount");
    return 1;
}

static int l_getInfo(lua_State *L)
{
    lua_newtable(L);
    lua_pushstring(L, "H30"); lua_setfield(L, -2, "name");
    lua_pushstring(L, ""); lua_setfield(L, -2, "bitmap");
    return 1;
}

static int l_getGeneralSettings(lua_State *L)
{
    lua_newtable(L);
    lua_pushinteger(L, 0); lua_setfield(L, -2, "imperial");
    lua_pushstring(L, "EN"); lua_setfield(L, -2, "language");
    lua_pushstring(L, "en"); lua_setfield(L, -2, "voice");
    lua_pushnumber(L, 3.5); lua_setfield(L, -2, "battWarn");
    return 1;
}

/* ---- CRSF ---- */
static uint8_t crc8_d5(const uint8_t *p, int n)
{
    uint8_t c = 0;
    while (n--) { c ^= *p++; for (int i = 0; i < 8; i++) c = (c & 0x80) ? (uint8_t)((c << 1) ^ 0xD5) : (uint8_t)(c << 1); }
    return c;
}

#define POPQ 64
static uint8_t popq[POPQ][64]; static int popq_len[POPQ], pq_head, pq_tail;
static int pushed;                                   /* frames pushed during this run */
static uint8_t ls[10]; static double ls_t = -1;       /* last link statistics payload */

static int sensor(int t)
{
    switch (t) {
    case 0x02: case 0x07: case 0x08: case 0x09: case 0x0A: case 0x0B: case 0x0C: case 0x0D: case 0x0E:
    case 0x14: case 0x1C: case 0x1D: case 0x1E: case 0x21: case 0x3A: return 1;
    default: return 0;
    }
}

static void rx_frame(const uint8_t *f, int n)
{
    if (n < 4 || f[1] != n - 2 || crc8_d5(f + 2, n - 3) != f[n - 1]) return;
    int t = f[2];
    if (t == 0x14 && n >= 14) { memcpy(ls, f + 3, 10); ls_t = now_s(); return; }
    if (sensor(t)) return;
    if ((pq_head + 1) % POPQ == pq_tail) pq_tail = (pq_tail + 1) % POPQ;   /* full: drop the oldest */
    memcpy(popq[pq_head], f, (size_t)n); popq_len[pq_head] = n;
    pq_head = (pq_head + 1) % POPQ;
}

static int l_crossfireTelemetryPop(lua_State *L)
{
    if (pq_tail == pq_head) return 0;
    const uint8_t *f = popq[pq_tail]; int n = popq_len[pq_tail];
    pq_tail = (pq_tail + 1) % POPQ;
    lua_pushinteger(L, f[2]);
    lua_newtable(L);
    for (int i = 3; i < n - 1; i++) { lua_pushinteger(L, f[i]); lua_rawseti(L, -2, i - 2); }
    return 2;
}

static int l_crossfireTelemetryPush(lua_State *L)
{
    if (lua_gettop(L) == 0) { lua_pushboolean(L, pushed < 4); return 1; }  /* "can I push?" */
    int cmd = (int)luaL_checknumber(L, 1);
    luaL_checktype(L, 2, LUA_TTABLE);
    int len = (int)luaL_len(L, 2);
    if (pushed >= 4 || len > 58 || cmd < 0 || cmd > 255) { lua_pushboolean(L, 0); return 1; }
    uint8_t f[64]; int n = 0;
    f[n++] = 0xEE; f[n++] = (uint8_t)(len + 2); f[n++] = (uint8_t)cmd;
    for (int i = 1; i <= len; i++) { lua_rawgeti(L, 2, i); f[n++] = (uint8_t)lua_tointeger(L, -1); lua_pop(L, 1); }
    f[n] = crc8_d5(f + 2, n - 2); n++;
    printf("tx ");
    for (int i = 0; i < n; i++) printf("%02x", f[i]);
    printf("\n");
    pushed++;
    lua_pushboolean(L, 1);
    return 1;
}

static int link_up(void) { return ls_t >= 0 && now_s() - ls_t < 1.0; }

static int l_getRSSI(lua_State *L)
{
    lua_pushinteger(L, link_up() ? ls[2] : 0);       /* uplink LQ, as EdgeTX does for CRSF */
    lua_pushinteger(L, 45); lua_pushinteger(L, 42);
    return 3;
}

static int l_getValue(lua_State *L)
{
    const char *n = lua_isstring(L, 1) ? lua_tostring(L, 1) : "";
    int up = link_up();
    static const char *names[] = { "1RSS", "2RSS", "RQly", "RSNR", "ANT", "RFMD", "TPWR", "TRSS", "TQly", "TSNR" };
    for (int i = 0; i < 10; i++)
        if (!strcmp(n, names[i])) {
            int v = ls[i];
            if (i == 0 || i == 1 || i == 7) { v = (int8_t)ls[i]; if (v > 0) v = -v; }   /* dBm: sent signed (mLRS) or as a positive number (CRSF spec) */
            if (i == 3 || i == 9) v = (int8_t)ls[i];
            lua_pushinteger(L, up ? v : 0);
            return 1;
        }
    lua_pushinteger(L, 0);
    return 1;
}

/* ---- script loading ---- */
static char script_dir[8192];

static int l_loadScript(lua_State *L)
{
    const char *p = luaL_checkstring(L, 1);
    if (strstr(p, "..")) { lua_pushnil(L); return 1; }
    char full[8192 + 600];
    while (*p == '/') p++;
    if (strlen(p) > 512) { lua_pushnil(L); return 1; }
    snprintf(full, sizeof full, "%s/%s", script_dir, p);
    if (luaL_loadfilex(L, full, "t") != LUA_OK) { lua_pop(L, 1); lua_pushnil(L); }
    return 1;
}

static int l_print(lua_State *L)
{
    int n = lua_gettop(L);
    printf("log ");
    for (int i = 1; i <= n; i++) {
        size_t len; const char *s = luaL_tolstring(L, i, &len);
        for (size_t k = 0; k < len; k++) putchar(s[k] == '\n' ? ' ' : s[k]);
        if (i < n) putchar('\t');
        lua_pop(L, 1);
    }
    putchar('\n');
    return 0;
}

/* ---- limits ---- */
static size_t mem_used, mem_max = 64u << 20;
static void *l_alloc(void *ud, void *ptr, size_t osize, size_t nsize)
{
    (void)ud;
    if (!ptr) osize = 0;
    if (nsize == 0) { free(ptr); mem_used -= osize; return NULL; }
    if (mem_used - osize + nsize > mem_max) return NULL;
    void *p = realloc(ptr, nsize);
    if (p) mem_used = mem_used - osize + nsize;
    return p;
}

static double call_start;
static void hook(lua_State *L, lua_Debug *ar)
{
    (void)ar;
    if (now_s() - call_start > 2.0) luaL_error(L, "script took longer than 2 s (stopped)");
}

/* ---- setup ---- */
static void setint(lua_State *L, const char *name, lua_Integer v) { lua_pushinteger(L, v); lua_setglobal(L, name); }

static void api(lua_State *L)
{
    static const luaL_Reg lcd[] = {
        { "clear", l_clear }, { "drawText", l_drawText }, { "drawNumber", l_drawNumber }, { "sizeText", l_sizeText },
        { "getTextWidth", l_getTextWidth }, { "getLastPos", l_getLastPos }, { "getLastRightPos", l_getLastRightPos },
        { "drawFilledRectangle", l_drawFilledRectangle }, { "drawRectangle", l_drawRectangle }, { "drawLine", l_drawLine },
        { "drawPoint", l_drawPoint }, { "drawFilledTriangle", l_drawFilledTriangle }, { "drawGauge", l_drawGauge },
        { "RGB", l_RGB }, { "setColor", l_setColor }, { "getColor", l_getColor }, { "refresh", l_noop },
        { NULL, NULL } };
    luaL_newlib(L, lcd); lua_setglobal(L, "lcd");
    static const luaL_Reg model[] = { { "getModule", l_getModule }, { "getInfo", l_getInfo }, { NULL, NULL } };
    luaL_newlib(L, model); lua_setglobal(L, "model");
    static const struct { const char *n; lua_CFunction f; } g[] = {
        { "getTime", l_getTime }, { "getVersion", l_getVersion }, { "getRSSI", l_getRSSI }, { "getValue", l_getValue },
        { "getGeneralSettings", l_getGeneralSettings }, { "crossfireTelemetryPush", l_crossfireTelemetryPush },
        { "crossfireTelemetryPop", l_crossfireTelemetryPop }, { "popupConfirmation", l_popupConfirmation },
        { "popupWarning", l_popupWarning }, { "loadScript", l_loadScript }, { "print", l_print },
        { "playTone", l_noop }, { "playHaptic", l_noop }, { "playFile", l_noop }, { "playNumber", l_noop },
        { "killEvents", l_noop }, { NULL, NULL } };
    for (int i = 0; g[i].n; i++) { lua_pushcfunction(L, g[i].f); lua_setglobal(L, g[i].n); }
    /* no files, no OS */
    lua_pushnil(L); lua_setglobal(L, "dofile");
    lua_pushnil(L); lua_setglobal(L, "loadfile");

    setint(L, "LCD_W", LCD_W); setint(L, "LCD_H", LCD_H);
    setint(L, "INVERS", F_INVERS); setint(L, "BLINK", F_BLINK); setint(L, "RIGHT", F_RIGHT); setint(L, "LEFT", 0);
    setint(L, "CENTER", F_CENTER); setint(L, "VCENTER", F_VCENTER); setint(L, "SHADOWED", F_SHADOWED);
    setint(L, "PREC1", F_PREC1); setint(L, "PREC2", F_PREC2); setint(L, "BOLD", F_BOLD); setint(L, "LEADING0", F_LEADING0);
    setint(L, "TINSIZE", 1 << F_SIZE_SH); setint(L, "SMLSIZE", 2 << F_SIZE_SH); setint(L, "MIDSIZE", 3 << F_SIZE_SH);
    setint(L, "DBLSIZE", 4 << F_SIZE_SH); setint(L, "XXLSIZE", 5 << F_SIZE_SH); setint(L, "STDSIZE", 0);
    setint(L, "SOLID", 0); setint(L, "DOTTED", 0x55); setint(L, "FORCE", 0); setint(L, "ERASE", 0);
    setint(L, "GREY_DEFAULT", 0); setint(L, "FILL_WHITE", 0); setint(L, "TIMEHOUR", 0); setint(L, "XXLSIZE", 5 << F_SIZE_SH);
    static const struct { const char *n; int i; } ci[] = {
        { "CUSTOM_COLOR", COL_CUSTOM }, { "COLOR_THEME_PRIMARY1", COL_PRIMARY1 }, { "COLOR_THEME_PRIMARY2", COL_PRIMARY2 },
        { "COLOR_THEME_PRIMARY3", COL_PRIMARY3 }, { "COLOR_THEME_SECONDARY1", COL_SECONDARY1 },
        { "COLOR_THEME_SECONDARY2", COL_SECONDARY2 }, { "COLOR_THEME_SECONDARY3", COL_SECONDARY3 },
        { "COLOR_THEME_FOCUS", COL_FOCUS }, { "COLOR_THEME_EDIT", COL_EDIT }, { "COLOR_THEME_ACTIVE", COL_ACTIVE },
        { "COLOR_THEME_WARNING", COL_WARNING }, { "COLOR_THEME_DISABLED", COL_DISABLED },
        { "TEXT_COLOR", COL_SECONDARY1 }, { "TEXT_BGCOLOR", COL_SECONDARY3 }, { "TITLE_BGCOLOR", COL_FOCUS },
        { "MENU_TITLE_COLOR", COL_PRIMARY2 }, { "TEXT_DISABLE_COLOR", COL_DISABLED }, { "TEXT_INVERTED_COLOR", COL_PRIMARY2 },
        { "TEXT_INVERTED_BGCOLOR", COL_FOCUS }, { "LINE_COLOR", COL_SECONDARY2 }, { "HEADER_BGCOLOR", COL_FOCUS },
        { "ALARM_COLOR", COL_WARNING }, { "WARNING_COLOR", COL_WARNING } };
    for (size_t i = 0; i < sizeof ci / sizeof ci[0]; i++) setint(L, ci[i].n, (lua_Integer)ci[i].i << COLOR_SH);
    static const struct { const char *n; uint32_t rgb; } cn[] = {
        { "BLACK", 0x000000 }, { "WHITE", 0xFFFFFF }, { "LIGHTWHITE", 0xEEEEEE }, { "YELLOW", 0xF0D000 },
        { "BLUE", 0x2F81F7 }, { "DARKBLUE", 0x1E3A8A }, { "GREY", 0x8A8F98 }, { "DARKGREY", 0x40444C },
        { "LIGHTGREY", 0xC0C4CC }, { "RED", 0xE5484D }, { "DARKRED", 0x8B1E22 }, { "GREEN", 0x46A758 },
        { "DARKGREEN", 0x1E5631 }, { "LIGHTBROWN", 0x9C6B3C }, { "DARKBROWN", 0x5A3A1C }, { "BRIGHTGREEN", 0x5BD66B },
        { "ORANGE", 0xF5A524 } };
    for (size_t i = 0; i < sizeof cn / sizeof cn[0]; i++) setint(L, cn[i].n, rgbflag(cn[i].rgb));
    static const struct { const char *n; int v; } ev[] = {
        { "EVT_VIRTUAL_PREV", EV_PREV }, { "EVT_VIRTUAL_NEXT", EV_NEXT }, { "EVT_VIRTUAL_DEC", EV_PREV },
        { "EVT_VIRTUAL_INC", EV_NEXT }, { "EVT_VIRTUAL_PREV_REPT", EV_PREV }, { "EVT_VIRTUAL_NEXT_REPT", EV_NEXT },
        { "EVT_VIRTUAL_DEC_REPT", EV_PREV }, { "EVT_VIRTUAL_INC_REPT", EV_NEXT },
        { "EVT_VIRTUAL_ENTER", EV_ENTER }, { "EVT_VIRTUAL_ENTER_LONG", EV_ENTER_LONG }, { "EVT_VIRTUAL_EXIT", EV_EXIT },
        { "EVT_VIRTUAL_MENU", EV_MENU }, { "EVT_VIRTUAL_MENU_LONG", EV_MENU_LONG },
        { "EVT_VIRTUAL_PREV_PAGE", EV_PAGE_PREV }, { "EVT_VIRTUAL_NEXT_PAGE", EV_PAGE_NEXT },
        { "EVT_ENTER_BREAK", EV_ENTER }, { "EVT_ENTER_LONG", EV_ENTER_LONG }, { "EVT_EXIT_BREAK", EV_EXIT },
        { "EVT_ROT_RIGHT", EV_NEXT }, { "EVT_ROT_LEFT", EV_PREV }, { "EVT_ROT_BREAK", EV_ENTER }, { "EVT_ROT_LONG", EV_ENTER_LONG },
        { "EVT_PLUS_BREAK", EV_NEXT }, { "EVT_MINUS_BREAK", EV_PREV }, { "EVT_MENU_BREAK", EV_MENU },
        { "EVT_PAGE_BREAK", EV_PAGE_NEXT }, { "EVT_PAGE_LONG", EV_PAGE_PREV },
        { "EVT_TOUCH_FIRST", EV_TOUCH_FIRST }, { "EVT_TOUCH_BREAK", EV_TOUCH_BREAK }, { "EVT_TOUCH_SLIDE", EV_TOUCH_SLIDE },
        { "EVT_TOUCH_TAP", EV_TOUCH_TAP } };
    for (size_t i = 0; i < sizeof ev / sizeof ev[0]; i++) setint(L, ev[i].n, ev[i].v);
}

static int event_of(const char *s)
{
    static const struct { const char *n; int v; } m[] = {
        { "ENTER", EV_ENTER }, { "EXIT", EV_EXIT }, { "NEXT", EV_NEXT }, { "PREV", EV_PREV }, { "ENTER_LONG", EV_ENTER_LONG },
        { "MENU", EV_MENU }, { "PAGE_NEXT", EV_PAGE_NEXT }, { "PAGE_PREV", EV_PAGE_PREV } };
    for (size_t i = 0; i < sizeof m / sizeof m[0]; i++) if (!strcmp(s, m[i].n)) return m[i].v;
    return 0;
}

static int hexval(int c) { return isdigit(c) ? c - '0' : (tolower(c) >= 'a' && tolower(c) <= 'f') ? tolower(c) - 'a' + 10 : -1; }

static int traceback(lua_State *L)
{
    const char *m = lua_tostring(L, 1);
    luaL_traceback(L, L, m ? m : "error", 1);
    return 1;
}

static void err_line(const char *m)
{
    printf("err ");
    for (const char *p = m; p && *p && p - m < 2000; p++) putchar(*p == '\n' ? '|' : *p);
    putchar('\n');
}

int main(void)
{
    t0 = now_s();
    fonts_default();
    lua_State *L = lua_newstate(l_alloc, NULL);
    if (!L) return 1;
    luaL_requiref(L, "_G", luaopen_base, 1); lua_pop(L, 1);
    luaL_requiref(L, "table", luaopen_table, 1); lua_pop(L, 1);
    luaL_requiref(L, "string", luaopen_string, 1); lua_pop(L, 1);
    luaL_requiref(L, "math", luaopen_math, 1); lua_pop(L, 1);
    luaL_requiref(L, "bit32", luaopen_bit32, 1); lua_pop(L, 1);
    luaL_requiref(L, "utf8", luaopen_utf8, 1); lua_pop(L, 1);
    api(L);
    int run_ref = LUA_NOREF, alive = 0;
    char line[8192];
    setvbuf(stdout, NULL, _IOFBF, 1 << 16);
    while (fgets(line, sizeof line, stdin)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "rx ", 3)) {
            uint8_t f[64]; int n = 0;
            for (const char *p = line + 3; p[0] && p[1] && n < 64; p += 2) {
                int a = hexval(p[0]), b = hexval(p[1]);
                if (a < 0 || b < 0) break;
                f[n++] = (uint8_t)(a << 4 | b);
            }
            rx_frame(f, n);
        } else if (!strncmp(line, "run", 3)) {
            if (!alive) { printf("err no script\n"); fflush(stdout); continue; }
            const char *a = line[3] == ' ' ? line + 4 : "0";
            cur_event = event_of(a);
            ov_len = 0; if (ov) ov[0] = 0;
            pushed = 0;
            lua_pushcfunction(L, traceback);
            lua_rawgeti(L, LUA_REGISTRYINDEX, run_ref);
            if (cur_event) lua_pushinteger(L, cur_event); else lua_pushinteger(L, 0);
            lua_newtable(L);                                     /* touchState: none */
            call_start = now_s();
            lua_sethook(L, hook, LUA_MASKCOUNT, 100000);
            int r = lua_pcall(L, 2, 1, -4);
            lua_sethook(L, NULL, 0, 0);
            frame_flush();
            if (r != LUA_OK) { err_line(lua_tostring(L, -1)); lua_pop(L, 2); alive = 0; }
            else {
                lua_Integer ret = lua_isinteger(L, -1) ? lua_tointeger(L, -1) : (lua_isnumber(L, -1) ? (lua_Integer)lua_tonumber(L, -1) : 0);
                lua_pop(L, 2);
                printf("ret %lld\n", (long long)ret);
                if (ret) alive = 0;
            }
            had_overlay = ov_len > 0;
        } else if (!strncmp(line, "load ", 5)) {
            const char *path = line + 5;
            snprintf(script_dir, sizeof script_dir, "%s", path);
            char *sl = strrchr(script_dir, '/');
            if (sl) *sl = 0; else strcpy(script_dir, ".");
            lua_pushcfunction(L, traceback);
            if (luaL_loadfilex(L, path, "t") != LUA_OK) { err_line(lua_tostring(L, -1)); lua_pop(L, 2); fflush(stdout); continue; }
            call_start = now_s();
            lua_sethook(L, hook, LUA_MASKCOUNT, 100000);
            int r = lua_pcall(L, 0, 1, -2);
            if (r == LUA_OK && lua_istable(L, -1)) {
                lua_getfield(L, -1, "run");
                if (!lua_isfunction(L, -1)) { lua_pop(L, 3); lua_sethook(L, NULL, 0, 0); printf("err script has no run()\n"); fflush(stdout); continue; }
                run_ref = luaL_ref(L, LUA_REGISTRYINDEX);
                lua_getfield(L, -1, "init");
                if (lua_isfunction(L, -1)) {
                    lua_pushcfunction(L, traceback); lua_insert(L, -2);
                    in_overlay = 0;
                    r = lua_pcall(L, 0, 0, -2);
                    if (r != LUA_OK) { lua_sethook(L, NULL, 0, 0); err_line(lua_tostring(L, -1)); lua_pop(L, 4); fflush(stdout); continue; }
                    lua_pop(L, 1);                                /* traceback */
                } else lua_pop(L, 1);
                lua_pop(L, 2);
                alive = 1;
                printf("ok\n");
            } else {
                err_line(r != LUA_OK ? lua_tostring(L, -1) : "script did not return a table");
                lua_pop(L, 2);
            }
            lua_sethook(L, NULL, 0, 0);
        } else if (!strncmp(line, "font ", 5)) {
            char *p = line + 5, *e;
            int s = (int)strtol(p, &e, 10), b = (int)strtol(e, &e, 10), h = (int)strtol(e, &e, 10), asc = (int)strtol(e, &e, 10);
            if (s < 0 || s > 5 || b < 0 || b > 1) continue;
            font_t f; f.h = h; f.asc = asc;
            int i;
            for (i = 0; i < 95; i++) { f.w[i] = strtof(e, &p); if (p == e) break; e = p; }
            if (i == 95 && h > 0) fonts[s][b] = f;
        } else if (!strncmp(line, "pal ", 4)) {
            int i; unsigned c;
            if (sscanf(line + 4, "%d %x", &i, &c) == 2 && i >= 0 && i < COL_N) pal[i] = c & 0xFFFFFF;
        } else if (!strcmp(line, "quit")) break;
        fflush(stdout);
    }
    lua_close(L);
    return 0;
}
