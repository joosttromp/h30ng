// Own firmware for the controller of the R30 air unit (AT32F407). One loop; no step in it ever waits for anything.
#include "board.h"
#include "uart.h"
#include "flash.h"
#include "output.h"
#include "bridge.h"
#include "command.h"
#include "radio.h"
#include "armed.h"
#include "eth.h"
#include "at32.h"
#include "lwip/init.h"
#include "lwip/timeouts.h"
#include "netif/ethernet.h"
static settings_t set; static sticks_t sticks; static struct netif net; static health_t health;
uint32_t sys_now(void) { return ms(); }
uint32_t lwip_random(void) { static uint32_t x; if (!x) x = CHIP_UID[0] ^ CHIP_UID[2] ^ 0x9E3779B9u; x ^= TMR6_CVAL; x ^= x << 13; x ^= x >> 17; x ^= x << 5; return x; }
int main(void) {
    health.cause = CRM_CTRLSTS; CRM_CTRLSTS |= 1u << 24;       // read and clear the reason of this start
    board_init(); watchdog_start(); settings_start(&set); output_start(&set);
    lwip_init(); uint32_t ip = own_ip(); ip4_addr_t a = { ip }, m, g = { (ip & 0xFFFFFF) | 1u << 24 }; IP4_ADDR(&m, 255, 255, 255, 0);
    netif_add(&net, &a, &m, &g, 0, eth_init, ethernet_input); netif_set_default(&net); netif_set_up(&net);
    bridge_start(); radio_start(&set); command_start(&set, &sticks, &health);
    for (uint32_t tail = uart_head(P_STICKS), before = ms();;) {
        watchdog_feed(); uint32_t now = ms(); if (now - before > health.pass) { health.pass = now - before; health.pass_at = now; } before = now;
        for (uint32_t h = uart_head(P_STICKS); tail != h; tail++) sticks_byte(&sticks, uart_at(P_STICKS, tail), now);
        link_t l = radio_link(now); output_poll(&set, &sticks, &l, now); radio_poll(now, bridge_armed() == A_ARMED);
        eth_poll(&net, now); sys_check_timeouts(); bridge_poll(&set, now); command_poll(now);
        led(radio_pairing() ? now % 300 < 150 : !sticks_lost(&sticks, now) || now % 1000 < 500);      // steady: sticks come in; slow: none; fast: pairing
    }
}
