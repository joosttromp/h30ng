/* host tests for the SoC link framing */
#include <stdio.h>
#include <string.h>
#include "proto.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

/* feed a buffer, return number of frames seen; last frame left in p */
static int feed(proto_rx_t *p, const uint8_t *b, int n)
{
    int k = 0;
    for (int i = 0; i < n; i++) k += proto_rx_byte(p, b[i]);
    return k;
}

int main(void)
{
    proto_rx_t p;
    uint8_t f[PROTO_MAXFRAME], g[2 * PROTO_MAXFRAME];

    /* the a1 request H30NG/fyflash send */
    static const uint8_t a1[] = { 'f','e','n','g','y','i','n','g','d','i','a','n','z','i',':', 0xa1, 0x02, 0x52, 0x01, 0 };
    uint8_t ref[sizeof a1];
    memcpy(ref, a1, sizeof a1);
    for (int i = 0; i < (int)sizeof a1 - 1; i++) ref[sizeof a1 - 1] ^= ref[i];
    int n = proto_build(f, 0xa1, (const uint8_t[]){ 0x52, 0x01 }, 2);
    CHECK(n == (int)sizeof a1 && !memcmp(f, ref, n));

    proto_rx_init(&p);
    CHECK(feed(&p, f, n) == 1 && p.cmd == 0xa1 && p.len == 2 && p.pl[0] == 0x52 && p.pl[1] == 0x01);

    /* bad checksum: dropped, next good frame still seen */
    memcpy(g, f, n); g[n - 1] ^= 1; memcpy(g + n, f, n);
    proto_rx_init(&p);
    CHECK(feed(&p, g, 2 * n) == 1);

    /* garbage, partial header and a stray 'f' before the frame */
    static const uint8_t junk[] = { 0x00, 'f', 'e', 'n', 'f', 0xff, 'f', 'e', 'n', 'g', 'y' };
    memcpy(g, junk, sizeof junk); memcpy(g + sizeof junk, f, n);
    proto_rx_init(&p);
    CHECK(feed(&p, g, (int)sizeof junk + n) == 1 && p.cmd == 0xa1);

    /* empty payload */
    n = proto_build(f, 0xb4, NULL, 0);
    proto_rx_init(&p);
    CHECK(feed(&p, f, n) == 1 && p.cmd == 0xb4 && p.len == 0);

    /* max payload, payload contains the header text */
    uint8_t big[PROTO_MAXPL];
    for (int i = 0; i < PROTO_MAXPL; i++) big[i] = (uint8_t)PROTO_HDR[i % PROTO_HDRLEN];
    n = proto_build(f, 0xe3, big, PROTO_MAXPL);
    proto_rx_init(&p);
    CHECK(feed(&p, f, n) == 1 && p.cmd == 0xe3 && p.len == PROTO_MAXPL && !memcmp(p.pl, big, PROTO_MAXPL));

    /* too long: rejected without overrunning pl[] */
    memcpy(g, PROTO_HDR, PROTO_HDRLEN); g[15] = 0xe3; g[16] = PROTO_MAXPL + 1;
    memset(g + 17, 0x55, 250);
    proto_rx_init(&p);
    CHECK(feed(&p, g, 17 + 250) == 0);

    /* back-to-back frames */
    n = proto_build(f, 0xa5, (const uint8_t *)"BOOT", 4);
    memcpy(g, f, n); memcpy(g + n, f, n);
    proto_rx_init(&p);
    CHECK(feed(&p, g, 2 * n) == 2 && p.cmd == 0xa5 && p.len == 4 && !memcmp(p.pl, "BOOT", 4));

    printf("test_proto: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    return fails != 0;
}
