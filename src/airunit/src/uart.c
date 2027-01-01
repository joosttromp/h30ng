#include "uart.h"
#include "at32.h"
#include <string.h>
// DMA request numbers of the chip: receive of USART1 = 0x19, send = 0x1A, then two for each next port
typedef struct { uint32_t uart, dma; uint8_t rx, rx_req, tx, tx_req; } hw_t;    // channels, 0 = not used
static const hw_t HW[P_COUNT] = {
    [P_SERIAL0] = { UART7,  DMA1, 2, 0x25, 3, 0x26 }, [P_SERIAL1] = { USART1, DMA1, 4, 0x19, 5, 0x1A }, [P_FC] = { UART4, DMA1, 7, 0x1F, 1, 0x20 },
    [P_STICKS]  = { USART6, DMA1, 6, 0x23, 0, 0 },    [P_RADIO]   = { UART5,  DMA2, 1, 0x21, 2, 0x22 } };
static uint8_t big[3][RING], small[2][RING_SMALL], out[P_COUNT][PIECE]; static uint32_t head[P_COUNT];
// with the large memory option the two serial ports and the NC plug get long rings above the first 96 KB: 89 ms at 921600 baud
#define HIGH 0x20018000u
static uint8_t *ring(int p) { return p > 2 ? small[p - 3] : CHIP_RAM_224K ? (uint8_t *)(uintptr_t)(HIGH + (uint32_t)p * RING_HIGH) : big[p]; }
uint32_t uart_ring(int p) { return p > 2 ? RING_SMALL : CHIP_RAM_224K ? RING_HIGH : RING; }
static void channel(uint32_t dma, int c, int req, uint32_t uart, void *mem, unsigned n, uint32_t ctrl) {
    DMA_CTRL(dma, c) = 0; DMA_CLR(dma) = 15u << 4 * (c - 1);
    int s = (c - 1) % 4 * 8; DMA_SRC(dma, c) = (DMA_SRC(dma, c) & ~(0xFFu << s)) | (uint32_t)req << s; R32(dma + 0xA4) |= 1u << 24;    // free choice of requests
    DMA_CNT(dma, c) = n; DMA_PADR(dma, c) = U_DT(uart); DMA_MADR(dma, c) = (uint32_t)(uintptr_t)mem; DMA_CTRL(dma, c) = ctrl;
}
uint32_t uart_head(int p) {
    const hw_t *h = &HW[p]; if (!(DMA_CTRL(h->dma, h->rx) & 1)) return head[p];
    uint32_t n = uart_ring(p), at = (n - DMA_CNT(h->dma, h->rx)) % n; head[p] += (at - head[p]) % n; return head[p];
}
uint8_t uart_at(int p, uint32_t pos) { return ((volatile uint8_t *)ring(p))[pos % uart_ring(p)]; }
void uart_open(int p, uint32_t baud, format_t f) {
    const hw_t *h = &HW[p]; uint32_t u = h->uart, n = uart_ring(p);
    head[p] = (uart_head(p) + n - 1) / n * n;       // the DMA starts again at the beginning of the ring
    DMA_CTRL(h->dma, h->rx) = 0; if (h->tx) DMA_CTRL(h->dma, h->tx) = 0;
    U_CTRL1(u) = 0; U_CTRL2(u) = f == F_SBUS ? 2u << 12 : 0; U_CTRL3(u) = 0xC0; U_BAUD(u) = (100000000 + baud / 2) / baud;
    U_CTRL1(u) = f == F_SBUS ? 0x3408 : h->tx ? 0x200C : 0x2004;
    (void)U_STS(u); (void)R32(U_DT(u));                      // drop what was left
    if (f == F_8N1) channel(h->dma, h->rx, h->rx_req, u, ring(p), n, 0xA1);
}
bool uart_idle(int p) { const hw_t *h = &HW[p]; return !((DMA_CTRL(h->dma, h->tx) & 1) && DMA_CNT(h->dma, h->tx)) && (U_STS(h->uart) & 0x40); }
bool uart_send(int p, const uint8_t *b, unsigned n) {
    const hw_t *h = &HW[p]; if (!n || n > PIECE || ((DMA_CTRL(h->dma, h->tx) & 1) && DMA_CNT(h->dma, h->tx))) return false;
    memcpy(out[p], b, n); U_STS(h->uart) = ~0x40u;            // "all sent" counts from here
    __asm volatile("dsb"); channel(h->dma, h->tx, h->tx_req, h->uart, out[p], n, 0x91); return true;
}
