/*
 * h30mcuflash: put a firmware image into the H30's stick controller (SKY MCU) through Skydroid's own bootloader.
 *   h30mcuflash check IMAGE                  look at the file only
 *   h30mcuflash query [-w SEC]               what runs now
 *   h30mcuflash flash [-w SEC] IMAGE         write it
 *   -p PORT  other port (tests)   -w SEC  keep asking this long for an answer (after the controller was switched off and on)
 * Output: key=value lines; the last one is ok=1 or error=CODE (text=... explains). progress=N/M per written block.
 * Codes: file, model, port, busy (another program talks to the controller), noanswer, noboot (nothing written yet),
 *        broken (interrupted while writing: switch the controller off and on, then flash again from the start).
 *
 * The bootloader (0x08000000, 8 KB) and the settings pages (from 0x0800E800) are never written: the bootloader only takes
 * whole images for 0x08002000 and the size is limited here. Once "BOOT" was accepted, a flag in flash keeps the controller in
 * its bootloader until a complete image was written, so an interrupted write never starts a half program. While it waits for
 * data the bootloader has no time limit and answers nothing; only power off/on brings it back to the start. So: never resume.
 * Protocol: see tools/fyflash (proven first). Build: gcc -O2 -static -Wall -Werror -o h30mcuflash h30mcuflash.c
 */
#define _GNU_SOURCE
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define APP_BASE  0x08002000u
#define MAX_IMAGE 43008                 /* real room up to the settings pages: 51200 */
#define BLK       2048
#define HDRLEN    15
static const char HDR[] = "fengyingdianzi:";
static const char *port = "/dev/ttyMSM1";
static int fd = -1;

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
static int fail(const char *code, const char *text) {
    printf("text=%s\nerror=%s\n", text, code);
    if (fd >= 0) close(fd);
    return 1;
}

static int uart_open(void) {
    fd = open(port, O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (fd < 0) return -1;
    struct termios t;
    if (tcgetattr(fd, &t) < 0) return -1;
    cfmakeraw(&t);
    t.c_cflag &= ~(CSTOPB | PARENB | CRTSCTS);
    t.c_cflag |= CS8 | CREAD | CLOCAL;
    cfsetispeed(&t, B57600); cfsetospeed(&t, B57600);
    t.c_cc[VMIN] = 0; t.c_cc[VTIME] = 0;
    if (tcsetattr(fd, TCSANOW, &t) < 0) return -1;
    usleep(300000);                                         /* the line glitches when the port opens */
    tcflush(fd, TCIOFLUSH);
    return 0;
}
static int tx(const uint8_t *b, int n) {
    double end = now() + 5;
    for (int off = 0; off < n; ) {
        int w = write(fd, b + off, n - off);
        if (w > 0) { off += w; continue; }
        if (now() > end) return -1;
        struct pollfd p = { fd, POLLOUT, 0 }; poll(&p, 1, 100);
    }
    tcdrain(fd);
    return 0;
}
static int rx(uint8_t *b, int want, double timeout) {
    int got = 0; double end = now() + timeout;
    while (got < want) {
        double left = end - now(); if (left <= 0) break;
        struct pollfd p = { fd, POLLIN, 0 };
        if (poll(&p, 1, (int)(left * 1000) + 1) <= 0) break;
        int r = read(fd, b + got, want - got); if (r <= 0) break;
        got += r;
    }
    return got;
}
static int frame(uint8_t *o, uint8_t cmd, const void *pl, int len) {
    memcpy(o, HDR, HDRLEN); o[15] = cmd; o[16] = (uint8_t)len; memcpy(o + 17, pl, len);
    uint8_t x = 0; for (int i = 0; i < 17 + len; i++) x ^= o[i];
    o[17 + len] = x; return 18 + len;
}

typedef struct { int boot, major, minor, ng; char model[16]; } who_t;
/* one version question; 0 = answered */
static int ask(who_t *w) {
    uint8_t f[32], r[80];
    int n = frame(f, 0xa1, "\x52\x01", 2);
    tcflush(fd, TCIFLUSH);
    if (tx(f, n)) return -1;
    int g = rx(r, 17, 0.6);
    if (g < 17 || memcmp(r, HDR, HDRLEN) || (r[15] != 0xa0 && r[15] != 0xa1) || r[16] < 3 || r[16] > 60) return -1;
    int len = r[16];
    if (rx(r + 17, len + 1, 0.3) != len + 1) return -1;
    uint8_t x = 0; for (int i = 0; i < 17 + len; i++) x ^= r[i];
    if (x != r[17 + len]) return -1;
    memset(w, 0, sizeof *w);
    w->boot = r[15] == 0xa1; w->major = r[17]; w->minor = r[18];
    int m = 0; while (m < len - 2 && m < 15 && r[19 + m] >= 32 && r[19 + m] < 127) { w->model[m] = r[19 + m]; m++; }
    w->ng = !w->boot && len >= 12 && !memcmp(r + 19, "H30B\0H30NG", 10);
    return 0;
}
static int ask_for(who_t *w, double secs) {
    double end = now() + secs; int k = 0;
    do { if (!ask(w)) return 0; k++; } while (k < 4 || now() < end);
    return -1;
}
static void tell(const char *pre, const who_t *w) {
    printf("%s_mode=%s\n%s_model=%s\n%s_version=%d.%d\n%s_h30ng=%d\n", pre, w->boot ? "bootloader" : "app", pre, w->model, pre, w->major, w->minor, pre, w->ng);
}

static uint8_t img[MAX_IMAGE + BLK];
static int size;
static const char *load(const char *path) {
    FILE *f = fopen(path, "rb"); if (!f) return "The file can't be opened";
    size = (int)fread(img, 1, sizeof img, f); fclose(f);
    if (size < 1024 || size > MAX_IMAGE) return "Not a stick firmware: wrong size";
    uint32_t sp = img[0] | img[1] << 8 | img[2] << 16 | (uint32_t)img[3] << 24, rv = img[4] | img[5] << 8 | img[6] << 16 | (uint32_t)img[7] << 24;
    if (sp < 0x20000400u || sp > 0x20004000u || (sp & 3) || !(rv & 1) || rv < APP_BASE || rv >= APP_BASE + (uint32_t)size)
        return "Not a stick firmware: it has no valid start";
    if (!memmem(img, size, HDR, HDRLEN)) return "Not a stick firmware for this controller";
    if (!memmem(img, size, "H30B", 4)) return "This firmware is for another controller model";
    const uint8_t *v = memmem(img, size, "H30B\0H30NG", 10);
    if (v && v - img < 2) return "Not a stick firmware: no version";
    printf("size=%d\nimage_h30ng=%d\n", size, v != NULL);
    if (v) printf("image_version=%d.%d\n", v[-2], v[-1]);
    return NULL;
}

int main(int argc, char **argv) {
    double wait = 0; int c;
    setvbuf(stdout, NULL, _IOLBF, 0);
    if (argc < 2) { fprintf(stderr, "usage: h30mcuflash check|query|flash [-p port] [-w sec] [image]\n"); return 2; }
    const char *cmd = argv[1];
    optind = 2;
    while ((c = getopt(argc, argv, "p:w:")) != -1) { if (c == 'p') port = optarg; else if (c == 'w') wait = atof(optarg); else return 2; }
    int flash = !strcmp(cmd, "flash");
    if (flash || !strcmp(cmd, "check")) {
        const char *e = optind < argc ? load(argv[optind]) : "No file";
        if (e) return fail("file", e);
        if (!flash) { printf("ok=1\n"); return 0; }
    } else if (strcmp(cmd, "query")) return 2;

    if (uart_open()) return fail("port", "The connection to the stick controller can't be opened");
    uint8_t r[64];
    /* nobody asked anything yet: an answer now means another program is using the line */
    if (flash) { int g = rx(r, sizeof r, 1.5); if (g >= 18 && !(!memcmp(r, HDR, HDRLEN) && r[15] == 0xa1)) return fail("busy", "Another app is talking to the stick controller"); }
    who_t w;
    if (ask_for(&w, wait)) return fail("noanswer", "The stick controller doesn't answer");
    tell("found", &w);
    if (!flash) { printf("ok=1\n"); close(fd); return 0; }
    if (strcmp(w.model, "H30B")) return fail("model", "This stick controller is another model");
    if (!w.boot) {
        uint8_t f[32]; int n = frame(f, 0xa5, "BOOT", 4);
        if (tx(f, n)) return fail("noboot", "The stick controller doesn't take data");
        rx(r, sizeof r, 1.0);                               /* "OK" frame and/or 00, then it restarts */
        usleep(500000);
        if (ask_for(&w, 2) || !w.boot) return fail("noboot", "The stick controller didn't go into update mode");
        printf("stage=bootloader\n");
    }
    int n = (size + BLK - 1) / BLK;
    const uint8_t start[4] = { 0x5f, 0, 0, 0xf5 }, sz[5] = { 0x5e, (uint8_t)(size >> 8), (uint8_t)size, (uint8_t)(n - 1), 0xe5 };
    tcflush(fd, TCIFLUSH);
    printf("stage=writing\n");
    if (tx(start, 4) || rx(r, 1, 2) != 1 || r[0] != 0xe5) return fail("broken", "The stick controller didn't accept the start of the update");
    if (tx(sz, 5) || rx(r, 1, 10) != 1 || r[0] != 0xc5) return fail("broken", "The stick controller didn't accept the size of the update");
    for (int i = 0, tries = 0; i < n; ) {
        uint8_t b[BLK + 1]; int len = size - i * BLK; if (len > BLK) len = BLK;
        memset(b, 0, sizeof b); memcpy(b, img + i * BLK, len);
        for (int k = 0; k < BLK; k++) b[BLK] ^= b[k];
        if (tx(b, BLK + 1) || rx(r, 1, 5) != 1) return fail("broken", "The stick controller stopped answering during the update");
        if (r[0] == 0x55 && ++tries <= 3) { printf("resend=%d\n", i + 1); continue; }   /* checksum refused: the same block again */
        if (r[0] == 0xc5 && i == n - 1 && rx(r, 1, 5) != 1) r[0] = 0;
        if (r[0] != (i == n - 1 ? 0xaa : 0xc5)) return fail("broken", "The stick controller refused a part of the update");
        tries = 0; i++;
        printf("progress=%d/%d\n", i, n);
    }
    printf("stage=starting\n");
    sleep(2);
    if (ask_for(&w, 5)) return fail("noanswer", "Everything was written, but the new firmware doesn't answer");
    tell("after", &w);
    if (w.boot) return fail("broken", "Everything was written, but the controller is still in update mode");
    printf("ok=1\n");
    close(fd);
    return 0;
}
