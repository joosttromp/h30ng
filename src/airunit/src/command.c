#include "command.h"
#include "flash.h"
#include "board.h"
#include "output.h"
#include "radio.h"
#include "bridge.h"
#include "armed.h"
#include "eth.h"
#include "lwip/udp.h"
#include <string.h>
#include <stdio.h>
static const char HEAD[] = "fengyingdianzi:"; enum { H = 15, MAX = 200 };
static settings_t *set; static sticks_t *stk; static health_t *health; static uint32_t when; static bool again;
static const char *const OUTS[OUT_COUNT] = { [OUT_SBUS] = "SBUS,3", [OUT_CRSF_NC] = "CRSFNC,3", [OUT_CRSF_S1] = "CRSF1,3" };      // 3: what H30NG knows from the test firmware

static struct udp_pcb *pcb; static ip_addr_t who; static u16_t who_port;      // of the last question for the radio
static bool is(const uint8_t *d, unsigned n, const char *t) { return n == strlen(t) && !memcmp(d, t, n); }
static bool store(const settings_t *n) { if (!settings_save(&FLASH, n)) return false; *set = *n; return true; }
static bool address(const uint8_t *d, unsigned n, uint32_t *ip) {       // "0,192.168.144.101"
    uint32_t v = 0, part = 0; int parts = 0, digits = 0;
    for (unsigned i = 2; i <= n; i++) {
        if (i < n && d[i] >= '0' && d[i] <= '9' && digits < 3) { part = part * 10 + d[i] - '0'; digits++; continue; }
        if (!digits || part > 255 || parts > 3 || (i < n && d[i] != '.')) return false;
        v |= part << 8 * parts++; part = 0; digits = 0;
    }
    uint32_t a = v & 255, z = v >> 24; if (parts != 4 || a == 0 || a == 127 || a >= 224 || z == 0 || z == 255) return false;
    *ip = v; return true;
}
/** Answer in [o], its length, or -1 = none, -2 = comes later from the radio. */
static int run(uint8_t cmd, const uint8_t *d, unsigned n, uint8_t *o) {
    settings_t w = *set; const char *a = "NO";
    if (bridge_armed() == A_ARMED && (cmd == 0xA2 || cmd == 0xB2 || cmd == 0xC2 || cmd == 0xD1 || cmd == 0xE1 || (cmd == 0xC1 && n > 7 && !memcmp(d, "H30OUT=", 7)))) { strcpy((char *)o, a); return 2; }      // nothing changes in flight
    switch (cmd) {
    case 0xF1: if (is(d, n, "VERSION")) a = VERSION; break;
    case 0xA1: if (n >= 4 && d[3] == '0') { uint32_t i = own_ip(); return snprintf((char *)o, MAX, "0,%u,%u,%u,%u", (unsigned)(i & 255), (unsigned)(i >> 8 & 255), (unsigned)(i >> 16 & 255), (unsigned)(i >> 24)); }
               if (n >= 4 && d[3] == '1' && radio_ask(Q_ADDRESS, 0)) return -2;
               break;
    case 0xA2: { uint32_t ip; if (n > 2 && d[0] == '0' && d[1] == ',' && address(d, n, &ip) && sky_set(SKY_IP, ip)) a = "OK";
                 char t[16]; if (n > 2 && n < 18 && d[0] == '1' && d[1] == ',' && address(d, n, &ip)) { memcpy(t, d + 2, n - 2); t[n - 2] = 0; if (radio_ask(Q_SET_ADDRESS, t)) return -2; }
                 break; }      // counts from the next start, as with Skydroid's
    case 0xB1: o[0] = set->speed[0]; o[1] = set->speed[1]; return 2;
    case 0xB2:
        if (n < 2 || d[0] >= SPEEDS || d[1] >= SPEEDS) break;
        { bool c0 = d[0] != w.speed[0], c1 = d[1] != w.speed[1]; w.speed[0] = d[0]; w.speed[1] = d[1]; if (!store(&w)) break; if (c0) serial_open(set, 0); if (c1) serial_open(set, 1); } a = "OK"; break;
    case 0xC1:
        if (is(d, n, "H30LINK?")) {
            link_t l = radio_link(ms()); return snprintf((char *)o, MAX, "lq=%u rssi=-%u,-%u snr=%d known=%d armed=%s pairing=%d", sticks_quality(stk, ms()), l.rssi[0], l.rssi[1], l.snr, l.known, bridge_armed() == A_ARMED ? "yes" : bridge_armed() == A_DISARMED ? "no" : "?", radio_pairing());
        }
        if (is(d, n, "H30STAT=0")) { stk->good = stk->bad = stk->gap = stk->gap_at = stk->gaps = 0; health->pass = health->pass_at = 0; health->from = ms(); a = "OK"; break; }
        if (is(d, n, "H30STAT?"))
            return snprintf((char *)o, MAX, "up=%lu good=%lu bad=%lu gap=%lu@%lu gaps=%lu pass=%lu@%lu cause=%lx net=%lu from=%lu", (unsigned long)ms(), (unsigned long)stk->good, (unsigned long)stk->bad, (unsigned long)stk->gap, (unsigned long)stk->gap_at,
                            (unsigned long)stk->gaps, (unsigned long)health->pass, (unsigned long)health->pass_at, (unsigned long)health->cause >> 24, (unsigned long)eth_count.restarts, (unsigned long)health->from);
        if (!is(d, n, "H30OUT?")) {
            int k = 0; while (k < OUT_COUNT && !(n == 7 + strlen(OUTS[k]) - 2 && !memcmp(d, "H30OUT=", 7) && !memcmp(d + 7, OUTS[k], n - 7))) k++;
            if (k == OUT_COUNT) return -1;
            w.output = (uint8_t)k; if (!store(&w)) break;
        }
        a = OUTS[set->output]; break;
    case 0xD1:
        if (n && d[0] == '0') { again = true; when = ms(); return -1; }
        if (n && d[0] == '1' && radio_ask(Q_RESTART, 0)) return -2;
        break;
    case 0xE1: if (is(d, n, "UPGRADE") && sky_set(SKY_UPDATE, 2)) { again = true; when = ms(); return -1; } break;      // the "OK" comes from the bootloader, when the tool asks again
    case 0xC2: if (radio_new_key(d, n)) a = "OK"; break;     // pairing key, only while pairing
    default: return -1;
    }
    strcpy((char *)o, a); return (int)strlen(a);
}
static void answer(uint8_t cmd, uint8_t *o, int k, const ip_addr_t *a, u16_t port) {      // text already in its place
    memcpy(o, HEAD, H); o[H] = cmd; o[H + 1] = (uint8_t)k; uint8_t x = 0; for (int i = 0; i < H + 2 + k; i++) x ^= o[i];
    o[H + 2 + k] = x; struct pbuf *q = pbuf_alloc(PBUF_TRANSPORT, (u16_t)(H + 3 + k), PBUF_RAM); if (!q) return;
    pbuf_take(q, o, q->tot_len); udp_sendto(pcb, q, a, port); pbuf_free(q);
}
void command_answer(uint8_t cmd, const char *text) { uint8_t o[H + 2 + MAX + 1]; int k = snprintf((char *)o + H + 2, MAX, "%s", text); answer(cmd, o, k < MAX ? k : MAX - 1, &who, who_port); }
static void in(void *arg, struct udp_pcb *u, struct pbuf *p, const ip_addr_t *a, u16_t port) {
    uint8_t f[H + 2 + MAX + 1]; unsigned n = pbuf_copy_partial(p, f, sizeof f, 0); bool whole = p->tot_len <= sizeof f; (void)arg; (void)u; pbuf_free(p);
    if (!whole || n < H + 3 || memcmp(f, HEAD, H) || f[H + 1] + H + 3u != n) return;
    uint8_t x = 0; for (unsigned i = 0; i < n; i++) x ^= f[i];
    if (x) return;
    uint8_t o[H + 2 + MAX + 1]; int k = run(f[H], f + H + 2, f[H + 1], o + H + 2); if (k == -2) { who = *a; who_port = port; } if (k >= 0 && k < MAX) answer(f[H], o, k, a, port);
}
void command_start(settings_t *s, sticks_t *st, health_t *h) { set = s; stk = st; health = h; pcb = udp_new(); udp_bind(pcb, IP_ADDR_ANY, 1901); udp_recv(pcb, in, 0); }
void command_poll(uint32_t now) { if (again && now - when >= 50) restart(); }
