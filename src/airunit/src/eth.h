// The chip's network port with the DM9161 (RMII, 50 MHz from our own clock output). Never waits: sticks go on whatever the network does.
#ifndef ETH_H
#define ETH_H
#include <stdbool.h>
#include "lwip/netif.h"
err_t eth_init(struct netif *n);
void eth_poll(struct netif *n, uint32_t now);
typedef struct { uint32_t in, out, bad, full, restarts; } eth_count_t;
extern eth_count_t eth_count;
#endif
