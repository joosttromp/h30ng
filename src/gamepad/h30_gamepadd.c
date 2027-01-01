/* h30_gamepadd: H30 sticks -> Android/Linux joystick via uinput. H30NG N1, C port of h30_gamepad.py.
 *
 * Polls the SKY MCU on /dev/ttyMSM1 (57600 8N1) with the read-only "b1" request and mirrors the 16 channels
 * (µs, 1000..2000) on a virtual joystick "H30 Sticks" (USB 1209:4830): 16 axes + 12 buttons (CH5..CH16 > 1750 µs).
 * Axis layout = Android gamepad convention for a Mode-2 radio (AETR): X=CH4 yaw, Y=CH3 throttle, Z=CH1 roll, RZ=CH2 pitch.
 * Same device layout as the Python prototype, so Android classifies it as a joystick (buttons in BTN_JOYSTICK range).
 *
 * usage: h30_gamepadd [-d /dev/ttyMSM1] [-r 40] [-v] [-n] [-s 60] [-l lockfile]
 *   -r Hz   poll rate (0 = as fast as the MCU answers, ~42 Hz at 57600)   -v print changed frames
 *   -n      dry run: no uinput, print frames                                -s N  stats line every N s (0 = off)
 * Single instance (lock file). SIGTERM/SIGINT: destroys the joystick and exits.
 * Do NOT run while h30tool's channel monitoring is open (two pollers on one UART). Build: gcc -O2 -static -Wall -Werror */
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define HDR "fengyingdianzi:"
#define HDRLEN 15
#define LO 1000
#define HI 2000
#define PRESS 1750
#define LOCKFILE "/data/local/tmp/h30_gamepadd.lock"   /* default; -l <file> overrides (the H30NG app uses its own files dir) */

static volatile sig_atomic_t stop;
static void on_sig(int s) { (void)s; stop = 1; }

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }

/* channel (1-based) -> axis, same order as the Python prototype */
static const struct { int ch; int abs; } AXES[16] = {
    {4, ABS_X}, {3, ABS_Y}, {1, ABS_Z}, {2, ABS_RZ}, {5, ABS_RX}, {6, ABS_RY}, {7, ABS_THROTTLE}, {8, ABS_RUDDER},
    {9, ABS_WHEEL}, {10, ABS_GAS}, {11, ABS_BRAKE}, {12, ABS_HAT0X}, {13, ABS_HAT0Y}, {14, ABS_HAT1X}, {15, ABS_HAT1Y},
    {16, ABS_HAT2X}};

static int uart_open(const char *dev) {
    int fd = open(dev, O_RDWR | O_NOCTTY | O_NONBLOCK);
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

/* request b1 (payload 52 01), wait up to tmo s for a valid b1 reply with >= 32 payload bytes */
static int read_channels(int fd, int ch[16], double tmo) {
    static uint8_t req[HDRLEN + 5];
    static int req_ok;
    if (!req_ok) {
        memcpy(req, HDR, HDRLEN); req[15] = 0xb1; req[16] = 2; req[17] = 0x52; req[18] = 0x01;
        uint8_t x = 0; for (int i = 0; i < 19; i++) x ^= req[i];
        req[19] = x; req_ok = 1;
    }
    uint8_t buf[512]; int n = 0;
    if (write(fd, req, sizeof req) != (ssize_t)sizeof req) return -1;
    double end = now() + tmo;
    while (now() < end) {
        struct pollfd p = {fd, POLLIN, 0};
        int ms = (int)((end - now()) * 1000) + 1;
        if (poll(&p, 1, ms) <= 0) continue;          /* sleep in the kernel until bytes arrive */
        ssize_t r = read(fd, buf + n, sizeof buf - n);
        if (r > 0) n += r;
        for (int i = 0; i + HDRLEN + 2 <= n; i++) {
            if (memcmp(buf + i, HDR, HDRLEN)) continue;
            int cmd = buf[i + 15], len = buf[i + 16], tot = HDRLEN + 2 + len + 1;
            if (i + tot > n) break;                      /* incomplete, read more */
            uint8_t x = 0; for (int k = 0; k < tot - 1; k++) x ^= buf[i + k];
            if (x == buf[i + tot - 1] && cmd == 0xb1 && len >= 32) {
                for (int c = 0; c < 16; c++) ch[c] = (buf[i + 17 + 2 * c] << 8) | buf[i + 18 + 2 * c];
                return 0;
            }
        }
        if (n == (int)sizeof buf) n = 0;
    }
    return -1;
}

static int ui_create(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) return -1;
    ioctl(fd, UI_SET_EVBIT, EV_KEY); ioctl(fd, UI_SET_EVBIT, EV_ABS);
    for (int i = 0; i < 12; i++) ioctl(fd, UI_SET_KEYBIT, BTN_TRIGGER + i);
    struct uinput_user_dev u; memset(&u, 0, sizeof u);
    snprintf(u.name, sizeof u.name, "H30 Sticks");
    u.id.bustype = BUS_USB; u.id.vendor = 0x1209; u.id.product = 0x4830; u.id.version = 1;
    for (int i = 0; i < 16; i++) {
        ioctl(fd, UI_SET_ABSBIT, AXES[i].abs);
        u.absmin[AXES[i].abs] = LO; u.absmax[AXES[i].abs] = HI;
    }
    u.absflat[ABS_X] = u.absflat[ABS_Z] = u.absflat[ABS_RZ] = 8;  /* small centre band, not on throttle */
    if (write(fd, &u, sizeof u) != (ssize_t)sizeof u || ioctl(fd, UI_DEV_CREATE) < 0) { close(fd); return -1; }
    return fd;
}

static void ev(int fd, int type, int code, int val) {
    struct input_event e; memset(&e, 0, sizeof e);
    e.type = type; e.code = code; e.value = val;
    if (write(fd, &e, sizeof e) < 0) { /* uinput full: drop */ }
}

static int clampv(int v) { return v < LO ? LO : v > HI ? HI : v; }

int main(int argc, char **argv) {
    const char *dev = "/dev/ttyMSM1"; double rate = 40; int verbose = 0, dry = 0, stats_s = 60, o;
    const char *lockfile = LOCKFILE;
    while ((o = getopt(argc, argv, "d:r:vns:l:")) != -1) switch (o) {
        case 'd': dev = optarg; break;
        case 'r': rate = atof(optarg); break;
        case 'v': verbose = 1; break;
        case 'n': dry = 1; break;
        case 's': stats_s = atoi(optarg); break;
        case 'l': lockfile = optarg; break;
        default: fprintf(stderr, "usage: %s [-d dev] [-r Hz] [-v] [-n] [-s stats_s] [-l lockfile]\n", argv[0]); return 2;
    }
    setvbuf(stdout, NULL, _IOLBF, 0);
    int lk = open(lockfile, O_CREAT | O_RDWR, 0644);
    if (lk < 0 || flock(lk, LOCK_EX | LOCK_NB) < 0) { fprintf(stderr, "another h30_gamepadd is running\n"); return 1; }
    struct sigaction sa; memset(&sa, 0, sizeof sa); sa.sa_handler = on_sig;
    sigaction(SIGTERM, &sa, NULL); sigaction(SIGINT, &sa, NULL);

    int u = -1, fd = uart_open(dev);
    if (fd < 0) { perror(dev); return 1; }
    if (!dry && (u = ui_create()) < 0) { perror("uinput"); return 1; }
    printf("H30 Sticks: %s, polling %s at %s\n", dry ? "dry run" : "uinput joystick created", dev,
           rate > 0 ? "fixed rate" : "max rate");

    int ch[16], last[16], have = 0; long frames = 0, miss = 0, miss_run = 0, win_frames = 0, win_miss = 0;
    double period = rate > 0 ? 1.0 / rate : 0, t0 = now(), tstat = t0;
    while (!stop) {
        double t = now();
        if (read_channels(fd, ch, 0.06) < 0) {
            miss++; win_miss++; miss_run++;
            if (miss_run == 10 || miss_run == 100 || miss_run % 1000 == 0) printf("MCU: %ld missed replies in a row\n", miss_run);
            if (miss_run % 50 == 0) { close(fd); fd = uart_open(dev); if (fd < 0) { sleep(1); fd = uart_open(dev); } }
            usleep(20000);
        } else {
            if (miss_run >= 10) printf("MCU: back after %ld missed replies\n", miss_run);
            miss_run = 0; frames++; win_frames++;
            int changed = !have;
            for (int i = 0; i < 16 && !changed; i++) changed = ch[i] != last[i];
            if (!dry && changed) {
                for (int i = 0; i < 16; i++) {
                    int c = AXES[i].ch - 1, v = clampv(ch[c]);
                    if (!have || v != clampv(last[c])) ev(u, EV_ABS, AXES[i].abs, v);
                }
                for (int b = 0; b < 12; b++) {
                    int c = 4 + b, p = ch[c] > PRESS;
                    if (!have || p != (last[c] > PRESS)) ev(u, EV_KEY, BTN_TRIGGER + b, p);
                }
                ev(u, EV_SYN, SYN_REPORT, 0);
            }
            if ((verbose || dry) && changed) {
                for (int i = 0; i < 16; i++) printf("%d%c", ch[i], i == 15 ? '\n' : ' ');
            }
            memcpy(last, ch, sizeof ch); have = 1;
        }
        if (stats_s > 0 && now() - tstat >= stats_s) {
            double dt = now() - tstat;
            printf("stats: %.1f Hz, %ld missed in last %.0f s\n", win_frames / dt, win_miss, dt);
            win_frames = win_miss = 0; tstat = now();
        }
        if (period > 0) { double rest = period - (now() - t); if (rest > 0) usleep((useconds_t)(rest * 1e6)); }
    }
    double dt = now() - t0;
    printf("stopped after %ld frames in %.1f s (%.1f Hz), %ld missed\n", frames, dt, dt > 0 ? frames / dt : 0, miss);
    if (u >= 0) { ioctl(u, UI_DEV_DESTROY); close(u); }
    close(fd); unlink(lockfile);
    return 0;
}
