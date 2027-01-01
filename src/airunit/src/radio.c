#include "radio.h"
#include "board.h"
#include "command.h"
#include "flash.h"
#include "uart.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
// Pairing. "goal" in the settings = the key the radio must end up with. It is in flash before the general pairing key goes into the radio, and is
// only emptied when the radio has the right key and is on again. So after a power cut in between, the next start finishes the job by itself.
static const char GENERAL[] = "8888888888888888";            // everybody's pairing key, as Skydroid uses it
enum { HOLD_MS = 2000, PAIR_MS = 120000, TRY_MS = 4000, TRIES = 3 };
typedef enum { IDLE, READ, OFF, BANDS, ROLE, OPEN, ON, WAIT, CLOSE, KEY, BACK_ON, ASKED, REPORT } step_t;
static settings_t *set; static step_t step; static uint32_t at, since, tail, pressed, new_at; static int tries; static bool sent, held, is_new; static char last[17];
static int question; static char line[200], argument[16], got[40]; static unsigned len; static link_t lnk; static uint32_t tried;

static bool key_ok(const char *k, unsigned n) { if (n != 16) return false; for (int i = 0; i < 16; i++) if (!((k[i] >= '0' && k[i] <= '9') || (k[i] >= 'A' && k[i] <= 'F') || (k[i] >= 'a' && k[i] <= 'f'))) return false; return true; }
static bool goal_set(void) { return key_ok(set->goal, 16); }
static bool goal(const char *k) { settings_t w = *set; if (k) memcpy(w.goal, k, 16); else memset(w.goal, 0, 16); if (!settings_save(&FLASH, &w)) return false; *set = w; return true; }
static void go(step_t s, uint32_t now) { step = s; at = since = now; tries = 0; sent = false; got[0] = 0; }
bool radio_pairing(void) { return step >= READ && step <= BACK_ON; }
void radio_start(settings_t *s) { set = s; tail = uart_head(P_RADIO); if (goal_set()) { memcpy(last, s->goal, 16); go(CLOSE, ms()); } }
bool radio_ask(int what, const char *arg) {
    if (step != IDLE && step != REPORT) return false;
    question = what; snprintf(argument, sizeof argument, "%s", arg ? arg : ""); go(ASKED, ms()); return true;
}
bool radio_new_key(const uint8_t *k, unsigned n) {
    if (!key_ok((const char *)k, n)) return false;
    if (!memcmp(k, last, 16) && is_new) return true;        // our answer was lost
    if (step != WAIT || !goal((const char *)k)) return false;
    memcpy(last, k, 16); is_new = true; new_at = ms(); return true;
}
link_t radio_link(uint32_t now) { link_t l = lnk; if (now - l.at > 3000) l.known = false; return l; }

static void report(const char *p, uint32_t now) {            // antenna,frequency,?,rssi,loss,rsrp,rsrq,snr,...   one line per antenna, every second
    int v[8] = {0}; for (int i = 0; i < 8; i++) { while (*p == '"' || *p == ' ' || *p == '+') p++; v[i] = atoi(p); p = strchr(p, ','); if (!p) { if (i < 7) return; break; } p++; }
    if (v[0] < 1 || v[0] > 2 || v[5] > -10 || v[5] < -141) return;
    int a = v[0] - 1; lnk.rssi[a] = (uint8_t)-v[5]; if (!lnk.known) lnk.rssi[!a] = lnk.rssi[a];
    if (!lnk.known || a == lnk.best || lnk.rssi[a] < lnk.rssi[lnk.best]) { lnk.best = (uint8_t)a; lnk.snr = (int8_t)(v[7] < -60 ? -60 : v[7] > 60 ? 60 : v[7]); }
    lnk.known = true; lnk.at = now;
}
static void quoted(const char *l) { const char *a = strchr(l, '"'), *b = a ? strchr(a + 1, '"') : 0; if (b && b - a - 1 < (int)sizeof got) { memcpy(got, a + 1, (size_t)(b - a - 1)); got[b - a - 1] = 0; } }
static void send(const char *t) { sent = uart_send(P_RADIO, (const uint8_t *)t, (unsigned)strlen(t)); }
static void done(bool ok, uint32_t now) {
    switch (step) {
    case READ:                                               // first the way back in flash, then the general key in the radio
        if (ok && !goal_set()) ok = key_ok(got, strlen(got)) && goal(got);
        if (!ok) go(goal_set() ? CLOSE : IDLE, now); else go(OFF, now); break;
    case OFF: case BANDS: case ROLE: case OPEN: case ON: go(ok ? step + 1 : CLOSE, now); break;
    case CLOSE: case KEY: if (ok) go(step + 1, now); else go(CLOSE, now); break;      // no giving up: the radio may still be starting
    case BACK_ON: if (!ok) go(CLOSE, now); else { goal(0); go(IDLE, now); } break;
    case ASKED:
        if (question == Q_ADDRESS) command_answer(0xA1, ok && got[0] ? got : "NO"); else command_answer(question == Q_RESTART ? 0xD1 : 0xA2, ok ? "OK" : "NO");
        go(IDLE, now); break;
    default: go(IDLE, now);
    }
}
static void take_line(uint32_t now) {
    if (!strncmp(line, "^DRPR:", 6) || !strncmp(line, "^DRPRI:", 7)) { if (strchr(line, ',')) report(strchr(line, ':') + 1, now); return; }
    if (!strncmp(line, "^UARTSEND", 9)) {                    // the other way of Skydroid's tool: the key through the radio's own text channel
        const char *k = line + strlen(line); while (k > line && k[-1] == '"') k--;
        if (k - line >= 25 && radio_new_key((const uint8_t *)k - 16, 16)) { const char a[] = "AT^UARTSEND=\"192.168.144.66:OK\"\r\n"; uart_send(P_RADIO, (const uint8_t *)a, sizeof a - 1); }
        return;
    }
    if (!sent) return;
    if (!strncmp(line, "^NETIFCFG:", 10) || !strncmp(line, "^DAPI:", 6)) quoted(line);
    else if (!strcmp(line, "OK")) done(true, now);
    else if (!strncmp(line, "ERROR", 5) || !strncmp(line, "+CME ERROR", 10)) { if (++tries >= TRIES) done(false, now); else { sent = false; at = now + 1000; } }
}
void radio_poll(uint32_t now, bool armed) {
    for (uint32_t h = uart_head(P_RADIO); tail != h; tail++) {
        char c = (char)uart_at(P_RADIO, tail);
        if (c == '\r' || c == '\n') { line[len] = 0; if (len) take_line(now); len = 0; } else if (len < sizeof line - 1) line[len++] = c;
    }
    if (!button()) { pressed = now; held = false; }
    else if (!held && now - pressed >= HOLD_MS) { held = true; if (!armed && (step == IDLE || step >= CLOSE)) { is_new = false; go(READ, now); } }
    if (step == IDLE) { if (!radio_link(now).known && now - tried >= 5000) { tried = now; go(REPORT, now); } else return; }
    if (step == WAIT) { if (is_new ? now - new_at >= 1500 : now - since >= PAIR_MS) go(CLOSE, now); return; }      // 1.5 s: the "OK" still has to get through the radio
    if (sent) { if (now - at < TRY_MS) return; if (++tries >= TRIES) { done(false, now); return; } sent = false; at = now; }
    if ((int32_t)(now - at) < 0 || !uart_idle(P_RADIO)) return;
    char b[64]; const char *t = b; at = now;
    switch (step) {
    case READ: t = "AT^DAPI?\r\n"; break;
    case OFF: case CLOSE: t = "AT+CFUN=0\r\n"; break;
    case BANDS: t = "AT^DAOCNDI=0D\r\n"; break;              // all three
    case ROLE: t = "AT^DDTC=2\r\n"; break;                   // air unit
    case OPEN: snprintf(b, sizeof b, "AT^DAPI=\"%s\"\r\n", GENERAL); break;
    case KEY: if (!goal_set()) { go(IDLE, now); return; } snprintf(b, sizeof b, "AT^DAPI=\"%.16s\"\r\n", set->goal); break;
    case ON: case BACK_ON: t = "AT+CFUN=1\r\n"; break;
    case REPORT: t = "AT^DRPR=1\r\n"; break;
    case ASKED:
        if (question == Q_ADDRESS) t = "AT^NETIFCFG?\r\n"; else if (question == Q_RESTART) t = "AT^POWERCTL=1\r\n"; else snprintf(b, sizeof b, "AT^NETIFCFG=2,\"%s\"\r\n", argument);
        break;
    default: return;
    }
    send(t);
}
