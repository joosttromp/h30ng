// Serial ports. Receiving: DMA into a ring, always on. Sending: one piece at a time by DMA.
#ifndef UART_H
#define UART_H
#include <stdint.h>
#include <stdbool.h>
enum { P_SERIAL0, P_SERIAL1, P_FC, P_STICKS, P_RADIO, P_COUNT };    // FC = UART4: SBUS plug and NC plug
enum { RING = 2048, RING_SMALL = 512, RING_HIGH = 8192, PIECE = 512 };              // powers of two. Small: sticks and radio
typedef enum { F_8N1, F_SBUS } format_t;                             // SBUS: 8 data bits, even parity, 2 stop bits; only sends
/** Sets a port up again. What was received before is gone: readers go on at uart_head. */
void uart_open(int p, uint32_t baud, format_t f);
/** Bytes received since the start (wraps). The last uart_ring(p) of them can be read. */
uint32_t uart_head(int p);
uint32_t uart_ring(int p);
uint8_t uart_at(int p, uint32_t pos);
/** Everything sent, also the last bit. */
bool uart_idle(int p);
/** false = still busy with the piece before. At most PIECE bytes, copied. */
bool uart_send(int p, const uint8_t *b, unsigned n);
#endif
