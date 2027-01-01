#include "eth.h"
#include "board.h"
#include "at32.h"
#include "lwip/etharp.h"
#include <string.h>
enum { RXN = 8, TXN = 6, BUF = 1536 };
typedef struct { volatile uint32_t st, len; uint32_t buf, next; } desc_t;        // chained descriptors
#define PHY_RESET (1u << 8)                                  // PC8
#define OWN (1u << 31)                                       // belongs to the DMA
static desc_t rd[RXN], td[TXN]; static uint8_t rb[RXN][BUF] __attribute__((aligned(4))), tb[TXN][BUF] __attribute__((aligned(4)));
static int ri, ti; static enum { OFF, PHY_LOW, PHY_HIGH, RESETTING, PHY_WAIT, LINK_WAIT, UP } state; static uint32_t at, asked; static int reg; static uint16_t mine;
eth_count_t eth_count;

static void rings(void) {
    for (int i = 0; i < RXN; i++) rd[i] = (desc_t){ OWN, 1u << 14 | BUF, (uint32_t)(uintptr_t)rb[i], (uint32_t)(uintptr_t)&rd[(i + 1) % RXN] };
    for (int i = 0; i < TXN; i++) td[i] = (desc_t){ 1u << 20, 0, (uint32_t)(uintptr_t)tb[i], (uint32_t)(uintptr_t)&td[(i + 1) % TXN] };
    ri = ti = 0; __asm volatile("dsb"); EDMA_RDL = (uint32_t)(uintptr_t)rd; EDMA_TDL = (uint32_t)(uintptr_t)td;
}
static void mii(int r, bool write, uint16_t v) { if (write) EMAC_MIIDT = v; EMAC_MIIADDR = (uint32_t)r << 6 | 4u << 2 | (write ? 2 : 0) | 1; }      // network chip has address 0; clock 200 MHz / 102
static bool mii_busy(void) { return EMAC_MIIADDR & 1; }
static void mac(struct netif *n, uint16_t partner) {
    uint32_t c = 3u << 2; partner &= 0x1E0;                  // send and receive on. 0x1E0: what both sides of the cable can do
    bool fast = partner & 0x180, full = partner & 0x100 || (!fast && partner & 0x40);
    EMAC_A0H = 1u << 31 | (uint32_t)n->hwaddr[5] << 8 | n->hwaddr[4]; EMAC_A0L = (uint32_t)n->hwaddr[3] << 24 | (uint32_t)n->hwaddr[2] << 16 | (uint32_t)n->hwaddr[1] << 8 | n->hwaddr[0];
    EMAC_FRMF = 0;                                           // own address and broadcast
    rings(); EDMA_STS = 0x1FFFF; EDMA_OPM = 1u << 25 | 1u << 21 | 1u << 2 | 1u << 13 | 1u << 1;      // whole frames in the buffer, both directions on
    EMAC_CTRL = c | (fast ? 1u << 14 : 0) | (full ? 1u << 11 : 0); EDMA_RPD = 0;
}
static err_t send(struct netif *n, struct pbuf *p) {
    (void)n; desc_t *d = &td[ti]; if (state != UP || (d->st & OWN) || p->tot_len > BUF) { eth_count.full++; return ERR_IF; }
    pbuf_copy_partial(p, tb[ti], p->tot_len, 0); d->len = p->tot_len; __asm volatile("dmb");
    d->st = OWN | 3u << 28 | 1u << 20; __asm volatile("dsb"); EDMA_STS = 1u << 2; EDMA_TPD = 0;      // one frame, first and last piece
    ti = (ti + 1) % TXN; eth_count.out++; return ERR_OK;
}
static void receive(struct netif *n) {
    for (int k = 0; k < RXN; k++) {
        desc_t *d = &rd[ri]; uint32_t st = d->st; if (st & OWN) break;
        __asm volatile("dmb"); unsigned len = st >> 16 & 0x3FFF; struct pbuf *p = 0;
        if ((st & (1u << 15 | 3u << 8)) == 3u << 8 && len > 18 && len <= BUF) { p = pbuf_alloc(PBUF_RAW, (u16_t)(len - 4), PBUF_POOL); if (p) pbuf_take(p, rb[ri], (u16_t)(len - 4)); } else eth_count.bad++;
        d->st = OWN; __asm volatile("dsb"); ri = (ri + 1) % RXN;
        if (p) { eth_count.in++; if (n->input(p, n) != ERR_OK) pbuf_free(p); }
    }
    if (EDMA_STS & 1u << 7) { EDMA_STS = 1u << 7; EDMA_RPD = 0; }      // ran out of buffers: go on
}
static void go(int to, uint32_t now) { state = to; at = now; }
void eth_poll(struct netif *n, uint32_t now) {
    if (state == UP) receive(n);
    if (state != OFF && state != UP && now - at > 5000) { go(OFF, now); eth_count.restarts++; }      // nothing for 5 s: everything again from the start
    switch (state) {
    case OFF: GPIO_CLR(GPIOC) = PHY_RESET; pin(GPIOC, 8, PIN_OUT); go(PHY_LOW, now); break;      // reset line of the network chip: after power-on it does nothing without this
    case PHY_LOW: if (now - at < 5) break; GPIO_SET(GPIOC) = PHY_RESET; go(PHY_HIGH, now); break;
    case PHY_HIGH: if (now - at < 20) break;
        CRM_AHBRST = 1u << 14; __asm volatile("dsb"); CRM_AHBRST = 0; EDMA_BM = 1; go(RESETTING, now); break;      // needs the clock, which also goes to the network chip
    case RESETTING:
        if ((EDMA_BM & 1) || now - at < 20 || mii_busy()) break;
        EDMA_BM = 1u << 25 | 1u << 23 | 1u << 16 | 32u << 17 | 32u << 8; mii(0, true, 0x8000); go(PHY_WAIT, now); break;
    case PHY_WAIT: if (now - at < 50 || mii_busy()) break; mii(0, true, 0x1200); reg = -1; go(LINK_WAIT, now); break;      // agree on a speed with the switch
    default:                                                 // ask for the link five times a second
        if (mii_busy()) break;
        if (reg < 0) { if (now - asked >= 200) { asked = now; reg = 1; mii(1, false, 0); } break; }
        { uint16_t v = (uint16_t)EMAC_MIIDT; int r = reg; reg = -1;
          if (r == 1) {
              if (state == UP && !(v & 4)) { EMAC_CTRL = 0; EDMA_OPM = 0; go(LINK_WAIT, now); netif_set_link_down(n); }
              else if (state == LINK_WAIT && (v & 0x24) == 0x24) { reg = 4; mii(4, false, 0); }
          } else if (r == 4) { mine = v; reg = 5; mii(5, false, 0); }
          else if (r == 5) { mac(n, v & mine); go(UP, now); netif_set_link_up(n); } }
    }
}
err_t eth_init(struct netif *n) {
    uint32_t u = CHIP_UID[0] ^ CHIP_UID[1] * 31 ^ CHIP_UID[2] * 1009; n->name[0] = 'e'; n->name[1] = '0'; n->mtu = 1500; n->hwaddr_len = 6;
    const uint8_t m[6] = { 2, 0x48, 0x33, (uint8_t)(u >> 16), (uint8_t)(u >> 8), (uint8_t)u }; memcpy(n->hwaddr, m, 6);      // own address per chip, "locally given" kind
    n->flags = NETIF_FLAG_BROADCAST | NETIF_FLAG_ETHARP; n->output = etharp_output; n->linkoutput = send;
    pin(GPIOA, 1, PIN_FLOAT); pin(GPIOA, 2, PIN_AF); pin(GPIOA, 7, PIN_FLOAT); pin(GPIOA, 8, PIN_AF); pin(GPIOC, 1, PIN_AF); pin(GPIOC, 4, PIN_FLOAT); pin(GPIOC, 5, PIN_FLOAT);
    pin(GPIOB, 11, PIN_AF); pin(GPIOB, 12, PIN_AF); pin(GPIOB, 13, PIN_AF); return ERR_OK;
}
