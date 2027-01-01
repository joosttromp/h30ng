#include "bridge.h"
#include "uart.h"
#include "output.h"
#include "armed.h"
#include "lwip/tcp.h"
#include "lwip/udp.h"
#include <string.h>
enum { CLIENTS = 4, WAITING = 4096, UDP_MAX = 512, UDP_AFTER_MS = 10 };
static const uint8_t PORT[3] = { P_SERIAL0, P_SERIAL1, P_FC };
typedef struct { struct tcp_pcb *pcb; uint32_t tail, since; uint8_t port; } client_t;
typedef struct { struct udp_pcb *udp; ip_addr_t to; uint16_t to_port; uint32_t tail, first; bool waiting; uint32_t in, sent; } port_t;
static client_t cl[2][CLIENTS]; static port_t po[3]; static uint8_t out[2][WAITING]; static uint32_t order; static bool closed1; bridge_count_t bridge_count[3];
static mav_t mav[2]; static int armed; int bridge_armed(void) { return armed; }

void bridge_flush(int n) {
    uint32_t h = uart_head(PORT[n]); po[n].tail = h; po[n].waiting = false; po[n].sent = po[n].in;
    if (n < 2) for (int i = 0; i < CLIENTS; i++) cl[n][i].tail = h;
}
// network -> serial
static bool room(int n, unsigned len) { return WAITING - (po[n].in - po[n].sent) >= len; }
static void put(int n, const struct pbuf *p) { for (; p; p = p->next) for (unsigned i = 0; i < p->len; i++) out[n][po[n].in++ % WAITING] = ((const uint8_t *)p->payload)[i]; }
static void udp_in(void *arg, struct udp_pcb *u, struct pbuf *p, const ip_addr_t *a, u16_t port) {
    int n = (int)(intptr_t)arg; (void)u; po[n].to = *a; po[n].to_port = port;      // answers go to whoever sent last
    if (n == 1 && closed1) {} else if (room(n, p->tot_len)) put(n, p); else bridge_count[n].lost_full += p->tot_len;
    pbuf_free(p);
}
static void gone(void *arg, err_t e) { client_t *c = arg; (void)e; if (c) c->pcb = 0; }
static void drop(client_t *c) { struct tcp_pcb *t = c->pcb; c->pcb = 0; tcp_arg(t, 0); tcp_recv(t, 0); tcp_err(t, 0); if (tcp_close(t) != ERR_OK) tcp_abort(t); }
static err_t tcp_in(void *arg, struct tcp_pcb *t, struct pbuf *p, err_t e) {
    client_t *c = arg; (void)e;
    if (!p) { c->pcb = 0; tcp_arg(t, 0); tcp_recv(t, 0); tcp_err(t, 0); if (tcp_close(t) == ERR_OK) return ERR_OK; tcp_abort(t); return ERR_ABRT; }
    if (c->port == 1 && closed1) {} else if (!room(c->port, p->tot_len)) return ERR_MEM;      // lwIP offers it again: the sender waits, nothing is lost
    else put(c->port, p);
    tcp_recved(t, p->tot_len); pbuf_free(p); return ERR_OK;
}
static err_t join(void *arg, struct tcp_pcb *t, err_t e) {
    int n = (int)(intptr_t)arg; if (e != ERR_OK || !t) return ERR_VAL;
    client_t *c = 0; for (int i = 0; i < CLIENTS; i++) if (!cl[n][i].pcb) c = &cl[n][i];
    if (!c) { c = &cl[n][0]; for (int i = 1; i < CLIENTS; i++) if ((int32_t)(cl[n][i].since - c->since) < 0) c = &cl[n][i]; drop(c); }      // full: the oldest leaves
    *c = (client_t){ t, uart_head(PORT[n]), order++, (uint8_t)n };
    tcp_arg(t, c); tcp_recv(t, tcp_in); tcp_err(t, gone); tcp_nagle_disable(t);
    ip_set_option(t, SOF_KEEPALIVE); t->keep_idle = 5000; t->keep_intvl = 2000; t->keep_cnt = 5; return ERR_OK;      // a vanished computer is gone after 15 s
}
void bridge_start(void) {
    for (int n = 0; n < 3; n++) {
        IP4_ADDR(&po[n].to, 192, 168, 144, 100); po[n].to_port = (uint16_t)(14550 + n); po[n].udp = udp_new();      // the H30, without being asked
        udp_bind(po[n].udp, IP_ADDR_ANY, (uint16_t)(14550 + n)); if (n == 2) break;
        udp_recv(po[n].udp, udp_in, (void *)(intptr_t)n);
        struct tcp_pcb *t = tcp_new(); tcp_bind(t, IP_ADDR_ANY, (uint16_t)(14550 + n)); t = tcp_listen_with_backlog(t, 4); tcp_arg(t, (void *)(intptr_t)n); tcp_accept(t, join);
    }
}
/** Bytes from [tail], in one piece, at most [max]. */
static unsigned take(int n, uint32_t *tail, uint32_t head, uint8_t *b, unsigned max) {
    uint32_t w = head - *tail; if (w > uart_ring(PORT[n]) - 256) { bridge_count[n].lost_slow += w; *tail = head; return 0; }      // overtaken by the DMA, or nearly
    if (w > max) w = max;
    for (uint32_t i = 0; i < w; i++) b[i] = uart_at(PORT[n], *tail + i);
    return w;
}
void bridge_poll(const settings_t *s, uint32_t now) {
    static uint8_t b[TCP_MSS]; static uint32_t seen[3]; closed1 = serial1_taken(s);
    for (int n = 0; n < 3; n++) {
        port_t *q = &po[n]; uint32_t h = uart_head(PORT[n]); bridge_count[n].rx += h - seen[n];
        if (n < 2 && !(n == 1 && closed1)) { if (h - seen[n] > uart_ring(PORT[n])) seen[n] = h; for (; seen[n] != h; seen[n]++) armed = armed_byte(&mav[n], uart_at(PORT[n], seen[n]), armed); }
        seen[n] = h;
        if (n == 2 && !nc_in_use()) { q->tail = h; q->waiting = false; continue; }
        // serial -> UDP, a packet every 10 ms or when it is full
        uint32_t w = h - q->tail; if (w && !q->waiting) { q->waiting = true; q->first = now; }
        if (w >= UDP_MAX || (q->waiting && now - q->first >= UDP_AFTER_MS)) {
            unsigned k = take(n, &q->tail, h, b, UDP_MAX); struct pbuf *p = k ? pbuf_alloc(PBUF_TRANSPORT, (u16_t)k, PBUF_RAM) : 0;
            if (p) { pbuf_take(p, b, (u16_t)k); udp_sendto(q->udp, p, &q->to, q->to_port); pbuf_free(p); q->tail += k; }
            q->waiting = false;
        }
        if (n == 2) continue;
        // serial -> TCP
        for (int i = 0; i < CLIENTS; i++) {
            client_t *c = &cl[n][i]; if (!c->pcb || h == c->tail) continue;
            unsigned m = tcp_sndbuf(c->pcb), k = take(n, &c->tail, h, b, m < sizeof b ? m : sizeof b); if (!k) continue;
            if (k < 256 && c->pcb->snd_queuelen > 2) continue;                  // packets still under way: collect, small ones cost the radio most
            if (tcp_write(c->pcb, b, (u16_t)k, TCP_WRITE_FLAG_COPY) == ERR_OK) { c->tail += k; tcp_output(c->pcb); }
        }
        // network -> serial
        if (n == 1 && closed1) { q->sent = q->in; continue; }
        uint32_t k = q->in - q->sent; if (!k) continue;
        if (k > PIECE) k = PIECE;
        for (uint32_t i = 0; i < k; i++) b[i] = out[n][(q->sent + i) % WAITING];
        if (uart_send(PORT[n], b, k)) { q->sent += k; bridge_count[n].tx += k; }
    }
}
