#include "proto.h"

static const char hdr[PROTO_HDRLEN + 1] = PROTO_HDR;

void proto_rx_init(proto_rx_t *p) { p->state = 0; }

int proto_rx_byte(proto_rx_t *p, uint8_t b)
{
    if (p->state < PROTO_HDRLEN) {
        /* 'f' occurs only once in the header, so a mismatch can only restart at 'f' */
        if (b == (uint8_t)hdr[p->state]) {
            if (p->state == 0) p->x = 0;
            p->x ^= b;
            p->state++;
        } else if (b == (uint8_t)hdr[0]) {
            p->x = b;
            p->state = 1;
        } else {
            p->state = 0;
        }
        return 0;
    }
    switch (p->state) {
    case PROTO_HDRLEN:          /* cmd */
        p->cmd = b; p->x ^= b; p->state++;
        return 0;
    case PROTO_HDRLEN + 1:      /* len */
        if (b > PROTO_MAXPL) { p->state = 0; return 0; }
        p->len = b; p->x ^= b; p->n = 0;
        p->state = b ? PROTO_HDRLEN + 2 : PROTO_HDRLEN + 3;
        return 0;
    case PROTO_HDRLEN + 2:      /* payload */
        p->pl[p->n++] = b; p->x ^= b;
        if (p->n == p->len) p->state++;
        return 0;
    default:                    /* xor */
        p->state = 0;
        return b == p->x;
    }
}

int proto_build(uint8_t *out, uint8_t cmd, const uint8_t *pl, uint8_t len)
{
    int n = 0;
    uint8_t x = 0;
    for (int i = 0; i < PROTO_HDRLEN; i++) out[n++] = (uint8_t)hdr[i];
    out[n++] = cmd;
    out[n++] = len;
    for (int i = 0; i < len; i++) out[n++] = pl[i];
    for (int i = 0; i < n; i++) x ^= out[i];
    out[n++] = x;
    return n;
}
