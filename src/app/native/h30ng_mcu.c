/*
 * h30ng_mcu: SKY MCU serial helper for h30ngd (static aarch64, run as root).
 *   h30ng_mcu serve      read requests from stdin, one per line: "<cmd hex> [timeout ms]"   e.g. "b1", "a2 500"
 *                        or the one write: "e3 <timeout ms> <160 hex chars>" (channel map, 16 x 5 bytes)
 *                        reply on stdout, one per line: "OK <payload hex>" | "NOREPLY" | "DENIED"
 * Port: /dev/ttyMSM1, 57600 8N1, raw (cfmakeraw). The port stays open while serving; stdin EOF -> close + exit.
 * READ-ONLY allow-list (project rule): b1 channels, a9 stick mode, b4 serial no., a1 version (reply a0),
 * a2 channel map (reply e2), b8 trainer mode read; payload is always 52 01 ("R").
 * One write: e3 channel map (reply e3 "OK"/"NO"), only after map_ok() validated every row:
 *   input id 0..22 (0 = unassigned), 90 <= min < centre < max <= 210 (900..2100 us in 10 us steps), flag 0 (reversed) or 1.
 * H30NG MCU firmware (settings record, step 5): reads d0 (info), d1 (settings body); d4 (back to the saved settings,
 * RAM only); "d2 <timeout> <384 or 400 hex>" = live settings body, only after body_ok() (same limits as the firmware);
 * d3 = save the live settings to flash; d5 raw ADC, d6 stock calibration page (reads). Stock firmware ignores d0..d6.
 * fw 0.9 two-way CRSF: c1 (frames from the module), c2 (link status) are reads; "c0 <timeout> <hex>" queues one CRSF
 *   frame for the module, only after crsf_ok(): to the module (EE) or sync (C8), type >= 0x28 (parameters, commands,
 *   mLRS 0x81), good CRC, <= 64 bytes; never RC channels. Send c0..c2 only to H30NG firmware >= 0.9.
 * fw 0.13: d7 = all physical controls (a read).
 * fw 0.11: "c3 <timeout> [8 hex]" = telemetry newer than this sequence number (u32 LE); a read.
 * Why C: the JVM daemon could not get the tty into raw mode via toybox stty (flags kept reverting), and XON/XOFF
 * then swallowed 0x11/0x13 in replies. Same termios code as h30_gamepadd / fyflash.
 * Build (Pi): gcc -O2 -static -Wall -Werror -o h30ng_mcu h30ng_mcu.c
 */
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define DEV "/dev/ttyMSM1"
static const char HDR[] = "fengyingdianzi:";
#define HDRLEN 15

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }

static int uart_open(void) {
    int fd = open(DEV, O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (fd < 0) return -1;
    struct termios t;
    if (tcgetattr(fd, &t) < 0) { close(fd); return -1; }
    cfmakeraw(&t);
    t.c_cflag &= ~(CSTOPB | PARENB | CRTSCTS);
    t.c_cflag |= CS8 | CREAD | CLOCAL;
    cfsetispeed(&t, B57600); cfsetospeed(&t, B57600);
    t.c_cc[VMIN] = 0; t.c_cc[VTIME] = 0;
    if (tcsetattr(fd, TCSANOW, &t) < 0) { close(fd); return -1; }
    tcflush(fd, TCIOFLUSH);
    return fd;
}

/* e3 payload check: 16 rows [input, min/10, centre/10, max/10, flag] */
static int map_ok(const uint8_t *p, int n) {
    if (n != 80) return 0;
    for (int i = 0; i < 16; i++) {
        const uint8_t *r = p + 5 * i;
        if (r[0] > 22) return 0;                                  /* 0 = unassigned (stock: fixed value 0) */
        if (r[1] < 90 || r[3] > 210 || !(r[1] < r[2] && r[2] < r[3])) return 0;
        if (r[4] > 1) return 0;
    }
    return 1;
}

/* d2 payload check: H30NG settings body (192 bytes fw 0.7, 200 bytes fw 0.8+), limits as the firmware's cfg_valid() */
static int body_ok(const uint8_t *p, int n) {
    if (n != 192 && n != 200) return 0;
    if (n == 200) {
        if (p[192] > 1) return 0;                   /* output: 0 jack CRSF, 1 Skydroid radio */
        if (p[193] > 2) return 0;                   /* jack baud rate: 0 400k, 1 921k, 2 1.87M (fw 0.15) */
        for (int i = 194; i < 200; i++) if (p[i]) return 0;
    }
    for (int i = 0; i < 16; i++) {
        const uint8_t *r = p + 8 * i;
        int mn = r[2] | r[3] << 8, mx = r[4] | r[5] << 8, un = r[6] | r[7] << 8;
        if (r[0] > 23 || r[1] > 1 || mn < 885 || mx > 2115 || mn >= mx || un < 885 || un > 2115) return 0;
    }
    if (p[128] > 0x1F || p[129] > 0x1F || p[130] > 3 || p[131] < 1 || p[131] > 3) return 0;
    for (int k = 0; k < 10; k++) {
        int hi = p[132 + 2 * k] | p[133 + 2 * k] << 8, mid = p[152 + 2 * k] | p[153 + 2 * k] << 8, lo = p[172 + 2 * k] | p[173 + 2 * k] << 8;
        if (!(lo < mid && mid < hi && hi <= 4095)) return 0;
    }
    return 1;
}

static uint8_t crc8_d5(const uint8_t *p, int n) {
    uint8_t c = 0;
    while (n--) { c ^= *p++; for (int i = 0; i < 8; i++) c = (c & 0x80) ? (uint8_t)((c << 1) ^ 0xD5) : (uint8_t)(c << 1); }
    return c;
}
static int crsf_ok(const uint8_t *f, int n) {
    if (n < 4 || n > 64 || f[1] != n - 2) return 0;
    if (f[0] != 0xEE && f[0] != 0xC8) return 0;
    if (f[2] < 0x28) return 0;
    return crc8_d5(f + 2, n - 3) == f[n - 1];
}

static int allowed(int cmd) {
    return cmd == 0xb1 || cmd == 0xa9 || cmd == 0xb4 || cmd == 0xa1 || cmd == 0xa2 || cmd == 0xb8 ||
           cmd == 0xd0 || cmd == 0xd1 || cmd == 0xd3 || cmd == 0xd4 || cmd == 0xd5 || cmd == 0xd6 || cmd == 0xd7 ||
           cmd == 0xc1 || cmd == 0xc2 || cmd == 0xc4;
}
static int reply_code(int cmd) { return cmd == 0xa2 ? 0xe2 : cmd == 0xa1 ? 0xa0 : cmd; }

/* send cmd + payload (default 52 01), wait for the matching reply; returns payload length or -1 */
static int request(int fd, int cmd, const uint8_t *pl, int plen, int tmo_ms, uint8_t *out, int outmax) {
    static const uint8_t R[2] = {0x52, 0x01};
    if (!pl) { pl = R; plen = 2; }
    uint8_t req[HDRLEN + 3 + 255];
    memcpy(req, HDR, HDRLEN); req[15] = (uint8_t)cmd; req[16] = (uint8_t)plen;
    memcpy(req + 17, pl, plen);
    int len = 17 + plen;
    uint8_t x = 0; for (int i = 0; i < len; i++) x ^= req[i];
    req[len++] = x;
    tcflush(fd, TCIFLUSH);
    if (write(fd, req, len) != (ssize_t)len) return -1;
    static uint8_t buf[2048]; int n = 0;
    int want = reply_code(cmd);
    double end = now() + tmo_ms / 1000.0;
    while (now() < end) {
        struct pollfd p = {fd, POLLIN, 0};
        int ms = (int)((end - now()) * 1000) + 1;
        if (poll(&p, 1, ms) <= 0) continue;
        ssize_t r = read(fd, buf + n, sizeof buf - n);
        if (r <= 0) continue;
        n += r;
        for (;;) {                                   /* parse frames in buf */
            int i = -1;
            for (int k = 0; k + HDRLEN <= n; k++) if (!memcmp(buf + k, HDR, HDRLEN)) { i = k; break; }
            if (i < 0) { if (n > HDRLEN) { memmove(buf, buf + n - (HDRLEN - 1), HDRLEN - 1); n = HDRLEN - 1; } break; }
            if (i > 0) { memmove(buf, buf + i, n - i); n -= i; }
            if (n < HDRLEN + 2) break;
            int len = buf[HDRLEN + 1], total = HDRLEN + 2 + len + 1;
            if (n < total) break;
            uint8_t c = 0; for (int k = 0; k < total - 1; k++) c ^= buf[k];
            int code = buf[HDRLEN];
            if (c == buf[total - 1] && code == want) {
                int m = len < outmax ? len : outmax;
                memcpy(out, buf + HDRLEN + 2, m);
                return m;
            }
            memmove(buf, buf + total, n - total); n -= total;   /* other/bad frame: drop it */
        }
        if (n >= (int)sizeof buf) n = 0;
    }
    return -1;
}

int main(int argc, char **argv) {
    if (argc < 2 || strcmp(argv[1], "serve")) { fprintf(stderr, "usage: h30ng_mcu serve\n"); return 2; }
    int fd = uart_open();
    if (fd < 0) { printf("ERROR open %s\n", DEV); fflush(stdout); return 1; }
    setvbuf(stdout, NULL, _IOLBF, 0);
    char line[1024];
    while (fgets(line, sizeof line, stdin)) {
        unsigned cmd = 0; int tmo = 250; char hex[600] = "";
        if (sscanf(line, "%x %d %599s", &cmd, &tmo, hex) < 1) { printf("ERROR parse\n"); continue; }
        uint8_t pl[200]; int plen = 0;
        if (cmd == 0xd2) {
            int hl = (int)strlen(hex);
            if (hl % 2 || hl / 2 > (int)sizeof pl) { printf("DENIED\n"); continue; }
            for (plen = 0; plen < hl / 2; plen++) { unsigned b; if (sscanf(hex + 2 * plen, "%2x", &b) != 1) break; pl[plen] = (uint8_t)b; }
            if (plen != hl / 2 || !body_ok(pl, plen)) { printf("DENIED\n"); continue; }
        } else if (cmd == 0xe3) {
            int hl = (int)strlen(hex);
            if (hl % 2 || hl / 2 > (int)sizeof pl) { printf("DENIED\n"); continue; }
            for (plen = 0; plen < hl / 2; plen++) { unsigned b; if (sscanf(hex + 2 * plen, "%2x", &b) != 1) break; pl[plen] = (uint8_t)b; }
            if (plen != hl / 2 || !map_ok(pl, plen)) { printf("DENIED\n"); continue; }
        } else if (cmd == 0xc0) {
            int hl = (int)strlen(hex);
            if (hl % 2 || hl / 2 > (int)sizeof pl) { printf("DENIED\n"); continue; }
            for (plen = 0; plen < hl / 2; plen++) { unsigned b; if (sscanf(hex + 2 * plen, "%2x", &b) != 1) break; pl[plen] = (uint8_t)b; }
            if (plen != hl / 2 || !crsf_ok(pl, plen)) { printf("DENIED\n"); continue; }
        } else if (cmd == 0xc3) {
            int hl = (int)strlen(hex);
            if (hl != 0 && hl != 8) { printf("DENIED\n"); continue; }
            for (plen = 0; plen < hl / 2; plen++) { unsigned b; if (sscanf(hex + 2 * plen, "%2x", &b) != 1) break; pl[plen] = (uint8_t)b; }
            if (plen != hl / 2) { printf("DENIED\n"); continue; }
        } else if (!allowed((int)cmd) || hex[0]) { printf("DENIED\n"); continue; }
        if (tmo < 20) tmo = 20;
        if (tmo > 3000) tmo = 3000;
        uint8_t p[256];
        int m = request(fd, (int)cmd, (cmd == 0xe3 || cmd == 0xd2 || cmd == 0xc0 || (cmd == 0xc3 && plen)) ? pl : NULL, plen, tmo, p, sizeof p);
        if (m < 0) { printf("NOREPLY\n"); continue; }
        printf("OK ");
        for (int k = 0; k < m; k++) printf("%02x", p[k]);
        printf("\n");
    }
    close(fd);
    return 0;
}
