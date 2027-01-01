/* SoC link framing: "fengyingdianzi:" cmd len payload xor(all previous bytes).
 * Pure C, no hardware: also built and tested on the host (test/test_proto.c). */
#ifndef PROTO_H
#define PROTO_H
#include <stdint.h>

#define PROTO_HDR     "fengyingdianzi:"
#define PROTO_HDRLEN  15
#define PROTO_MAXPL   200
#define PROTO_MAXFRAME (PROTO_HDRLEN + 3 + PROTO_MAXPL)

typedef struct {
    uint8_t state;      /* 0..14 header, 15 cmd, 16 len, 17 payload, 18 xor */
    uint8_t cmd, len, n, x;
    uint8_t pl[PROTO_MAXPL];
} proto_rx_t;

void proto_rx_init(proto_rx_t *p);
/* feed one byte; returns 1 when a complete frame with a good checksum is in p->cmd/len/pl */
int proto_rx_byte(proto_rx_t *p, uint8_t b);
/* build a frame into out (size >= PROTO_HDRLEN + 3 + len); returns its length */
int proto_build(uint8_t *out, uint8_t cmd, const uint8_t *pl, uint8_t len);

#endif
