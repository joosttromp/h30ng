/* H30NG SKY MCU firmware - step 1 (SoC link):
 * 48 MHz clock, 1 kHz tick, watchdog, SoC link (RX USART2 57600 on PA8, replies bit-banged on PB15),
 * commands a1 (version), a5 "BOOT" (back to the Skydroid bootloader), b1, b4, b8; step 5: d0..d4 settings record
 * d5 raw ADC, d6 stock calibration page (read only); (A/B pages + CRC-32, 1 us channel ranges, multi-position buttons, key click option).
 * Step 4: CRSF out on the jack (PB7): 400000 baud, 16 ch, 100 Hz, non-inverted, sync 0xEE.
 * fw 0.8: output setting (record format 2): jack CRSF on PB7, or the built-in Skydroid radio frame on PA9
 * (115200, 27 bytes, every 10 ms). One at a time: both use USART1.
 * Step 2+3: sticks/knobs (ADC, stock calibration from 0x0800EC00), 3-pos switches, buttons + LEDs, channels.
 * fw 0.9: two-way CRSF on the jack. After each frame PB7 becomes USART1 RX (no swap, receiver only): the module's
 * replies (link stats, parameter frames, mLRS 0x82) are parsed in the main loop. Frames for the Lua host go into a
 * queue that the SoC reads with c1; c0 queues a frame for the module (sent in place of one RC frame, never two in a
 * row); c2 = link status. Sensor telemetry other than link stats is dropped for now.
 * fw 0.10: mLRS statistics frames (0x82 not carrying an mBridge command, ~50/s) are not queued: c2 returns the latest.
 * fw 0.11: telemetry store (telem.h), read with c3; the 0x80 passthrough frames no longer use the Lua queue. Sticks,
 * jack frames and module bytes are also served between the bytes of a reply: a long reply no longer holds the sticks.
 * fw 0.12: 250 frames/s while no module answers, 100 once one does. mLRS 1.5 looks for the signal only in the 2 s after its
 * power-up and wants more than 5 frames in 50 ms: at 100 Hz it was found or missed by chance (4 of 8 starts).
 * fw 0.13: d7 = all physical controls, whatever the channels are set to (for "move a control" in the app).
 * fw 0.14: a first install starts with mode 2 and AETR (calibration kept), no longer with the Skydroid channel map.
 * fw 0.15: jack CRSF as an EdgeTX module bay: inverted, 400000 / 921600 / 1870000 baud (setting), 250 or 500 frames/s, and when
 * the module asks for a timing (ELRS), that interval and offset. Frames start from TIM3 (1 us); sticks are read per frame (max. 500/s).
 * An answer split over several pauses is put together. c4 = diagnostics.
 * fw 0.16: learns how far the own clock is off from the module's (ppm), so the timing offset goes to about 0. The built-in radio is unchanged (100 frames/s).
 * No beeps for host commands. */
#include <stdint.h>
#include "hw.h"
#include "proto.h"
#include "map.h"
#include "flash.h"
#include "inputs.h"
#include "crsf.h"
#include "config.h"
#include "telem.h"

#define FW_MAJOR 0
#define FW_MINOR 16

/* a0 reply: [major, minor, "H30B", 0, "H30NG"]. fyflash reads the model as a C string ("H30B"),
 * H30NG sees the tag after the NUL. */
static const uint8_t version_reply[] = { FW_MAJOR, FW_MINOR, 'H', '3', '0', 'B', 0, 'H', '3', '0', 'N', 'G' };

volatile uint32_t ticks;            /* ms since start */

/* ---- RX ring (filled by the USART2 IRQ) ---- */
#define RXRING 256
volatile uint8_t rx_ring[RXRING];
volatile uint8_t rx_head;           /* written by IRQ */
uint8_t rx_tail;                    /* read by the main loop */
static proto_rx_t prx;

/* ---- CRSF on the jack: frames built in the main loop (double buffer), sent from interrupts ----
 * TIM3 starts the frames; the USART1 TX interrupt feeds one byte at a time (each IRQ ~1 us, so the
 * PB15 bit-banged replies keep their timing). PB7 is driven only during a frame, then released (half-duplex line). */
static uint8_t crsf_buf[2][CRSF_MAXF];      /* big enough for all frame types */
static volatile uint8_t buf_len[2];         /* bytes in each buffer */
static volatile uint8_t buf_lua[2];         /* 1: a frame from the Lua queue (sent once) */
static volatile uint8_t buf_sent[2];        /* 1: picked up by crsf_start */
static volatile uint8_t crsf_ready;     /* buffer with the newest frame */
static volatile uint8_t crsf_busy, crsf_tx_idx, crsf_pos;
static const uint8_t  jack_brr[3] = { 120, 52, 26 };        /* 48 MHz / 400000, 923077 (+0.2 %), 1846154 (-1.3 %) */
static const uint16_t jack_us[3] = { 4000, 2000, 2000 };    /* frame interval without timing requests, as EdgeTX */
#define SKY_US 10000
#define JACK_CTL1 (USART_CTL1_TINV | USART_CTL1_RINV)       /* inverted, as the S.Port pin of a module bay */
static uint8_t out_speed;                   /* speed USART1 is set up for */
static uint16_t us_now = SKY_US;            /* last interval used (diagnostics) */
static uint16_t us_owed;                    /* waited longer for the module: taken off the next interval */
static volatile uint32_t sync_us;           /* interval asked by the module; valid for 2 s after sync_ms */
static volatile int32_t sync_lag;           /* offset still to correct */
static volatile uint32_t sync_ms;
static volatile int32_t sync_ppm;           /* own clock against the module's, kept while powered */
static int32_t sync_rest;
static int16_t sync_last;                   /* last offset reported by the module */
static uint16_t sync_n, frame_skip;
static volatile uint8_t sample_req;         /* a frame has started: read the sticks for the next one */
static uint16_t sample_us;                  /* time since the last request */
volatile uint32_t crsf_frames;          /* frames sent (diagnostics) */
static volatile uint8_t out_mode = 0xFF;   /* USART1 set up for: OUT_JACK_CRSF / OUT_SKY_RADIO (0xFF = not yet) */
static volatile uint8_t out_hold;          /* 1 while switching: SysTick starts no frame */

/* receive side (jack mode): bytes from the USART1 IRQ */
#define CRX_RING 256
static volatile uint8_t crx_ring[CRX_RING];
static volatile uint8_t crx_head;
static uint8_t crx_tail;
static crsf_rx_t crx;
static uint32_t crx_last;               /* when the last byte from the module was handled */
static crsf_q_t lua_rxq;                /* module -> Android (main loop only) */
static crsf_q_t lua_txq;                /* Android -> module (main loop only) */
static telem_t telem;                   /* latest telemetry frames */
static uint16_t crx_ok, crx_bad, crx_lost, lua_sent;

static inline void crx_push(uint8_t v)  /* IRQ context */
{
    uint8_t h = crx_head;
    if ((uint8_t)(h + 1) != crx_tail) { crx_ring[h] = v; crx_head = (uint8_t)(h + 1); }
    else crx_lost++;
}

static void crsf_init(void)
{
    RCU_APB2EN |= RCU_APB2_USART1;
    USART_CTL0(USART1_BASE) = 0;
    NVIC_ISER0 = 1u << IRQ_USART1;
}

/* main loop: put the next frame into the free buffer. A Lua frame waiting to be sent is never overwritten,
 * and a Lua frame is never followed by another one (the module keeps getting channels at >= 50 Hz). */
static void crsf_update(const uint16_t us[16])
{
    static uint8_t tmp[CRSF_MAXF];
    uint8_t r = crsf_ready;
    if (buf_lua[r] && !buf_sent[r]) return;
    if (crsf_busy && crsf_tx_idx == (uint8_t)(r ^ 1)) return;   /* being sent: try next time */
    uint8_t n, lua = 0;
    if (out_mode == OUT_SKY_RADIO) { sky_build(us, tmp); n = SKY_FRAME_LEN; }
    else if (!buf_lua[r] && crsf_q_count(&lua_txq)) { n = (uint8_t)crsf_q_get(&lua_txq, tmp); lua = 1; }
    else { crsf_build(us, tmp); n = CRSF_FRAME_LEN; }
    irq_off();
    uint8_t idx = (uint8_t)(crsf_ready ^ 1);
    if (crsf_busy && crsf_tx_idx == idx) {          /* being sent: try next time (a Lua frame goes back first) */
        irq_on();
        if (lua) {                                   /* rare: put it back at the head */
            static crsf_q_t keep;
            keep.head = keep.tail = 0;
            crsf_q_put(&keep, tmp, n);
            uint8_t o[CRSF_MAXF];
            int m;
            while ((m = crsf_q_get(&lua_txq, o)) > 0) crsf_q_put(&keep, o, m);
            while ((m = crsf_q_get(&keep, o)) > 0) crsf_q_put(&lua_txq, o, m);
        }
        return;
    }
    for (int i = 0; i < n; i++) crsf_buf[idx][i] = tmp[i];
    buf_len[idx] = n;
    buf_lua[idx] = lua;
    buf_sent[idx] = 0;
    crsf_ready = idx;
    irq_on();
    if (lua) lua_sent++;
}

/* main loop: frames from the module */
static void crx_task(void)
{
    while (crx_tail != crx_head) {
        uint8_t v = crx_ring[crx_tail];
        crx_tail = (uint8_t)(crx_tail + 1);
        if (ticks - crx_last > 30) crsf_rx_reset(&crx);      /* the rest of a frame never came */
        crx_last = ticks;                                    /* (ELRS may split one frame over several pauses) */
        int n = crsf_rx_byte(&crx, v);
        if (n < 0) { crx_bad++; continue; }
        if (n == 0) continue;
        crx_ok++;
        uint32_t iv; int32_t of;
        if (crsf_timing(crx.f, n, &iv, &of)) {
            if (iv == sync_us && !sync_lag) sync_ppm = crsf_learn(sync_ppm, iv, of, ticks - sync_ms);
            irq_off(); sync_us = iv; sync_lag = of; sync_ms = ticks; irq_on();
            sync_last = (int16_t)of; sync_n++;
        }
        int c = telem_class(crx.f, n);
        if (c > 0) telem_put(&telem, crx.f, n, ticks);
        else if (c == 0) crsf_q_put(&lua_rxq, crx.f, n);
    }
}

static void usart1_rx_mode(void)                 /* jack: PB7 = USART1 RX (no swap), receiver only */
{
    USART_CTL0(USART1_BASE) = 0;
    USART_CTL1(USART1_BASE) = JACK_CTL1;
    USART_INTC(USART1_BASE) = USART_INTC_CLRALL;
    USART_CTL0(USART1_BASE) = USART_CTL0_REN | USART_CTL0_RBNEIE | USART_CTL0_UEN;
}

/* Main loop: set USART1 up for the jack (CRSF, inverted, TX swapped onto PB7, PB7 driven only during a frame)
 * or for the built-in Skydroid radio (115200 on PA9, AF1, always driven, idle high). The other pin is released. */
static void out_apply(uint8_t mode, uint8_t speed, const uint16_t us[16])
{
    if (mode == out_mode && (mode != OUT_JACK_CRSF || speed == out_speed)) return;
    out_hold = 1;
    while (crsf_busy) { }                           /* the frame being sent ends (< 2.5 ms) */
    USART_CTL0(USART1_BASE) = 0;
    GPIO_CTL(GPIOB_BASE) &= ~(3u << 14);           /* PB7 released (input) */
    if (mode == OUT_SKY_RADIO) {
        USART_CTL1(USART1_BASE) = 0;
        USART_BAUD(USART1_BASE) = (SYSCLK_HZ + 115200 / 2) / 115200;   /* 417 */
        GPIO_AFSEL1(GPIOA_BASE) = (GPIO_AFSEL1(GPIOA_BASE) & ~(0xFu << 4)) | (1u << 4);   /* PA9 AF1 = USART1_TX */
        GPIO_OMODE(GPIOA_BASE) &= ~(1u << 9);
        GPIO_OSPD(GPIOA_BASE) |= 3u << 18;
        GPIO_PUD(GPIOA_BASE) = (GPIO_PUD(GPIOA_BASE) & ~(3u << 18)) | (1u << 18);
        GPIO_CTL(GPIOA_BASE) = (GPIO_CTL(GPIOA_BASE) & ~(3u << 18)) | (2u << 18);
        USART_CTL0(USART1_BASE) = USART_CTL0_TEN | USART_CTL0_UEN;
    } else {
        GPIO_CTL(GPIOA_BASE) &= ~(3u << 18);       /* PA9 released (input) */
        USART_CTL1(USART1_BASE) = USART_CTL1_STRP | JACK_CTL1;     /* TX on the RX pin = PB7 */
        USART_BAUD(USART1_BASE) = jack_brr[speed];
        out_speed = speed;
        /* PB7: AF0, push-pull, fast, pull-down (inverted: idle low); input (released) between frames */
        GPIO_AFSEL0(GPIOB_BASE) &= ~(0xFu << 28);
        GPIO_OMODE(GPIOB_BASE) &= ~(1u << 7);
        GPIO_OSPD(GPIOB_BASE) |= 3u << 14;
        GPIO_PUD(GPIOB_BASE) = (GPIO_PUD(GPIOB_BASE) & ~(3u << 14)) | (2u << 14);
        GPIO_CTL(GPIOB_BASE) = (GPIO_CTL(GPIOB_BASE) & ~(3u << 14)) | (2u << 14);   /* PB7 AF: USART1 RX/TX */
        usart1_rx_mode();
    }
    sync_us = 0; sync_lag = 0; us_owed = 0;
    crsf_rx_reset(&crx);
    out_mode = mode;
    buf_lua[0] = buf_lua[1] = 0;
    buf_sent[0] = buf_sent[1] = 1;
    crsf_update(us);
    crsf_update(us);
    out_hold = 0;
}

static void crsf_start(void)                     /* TIM3 */
{
    uint8_t i = crsf_ready;
    if (buf_lua[i] && buf_sent[i]) i ^= 1;         /* never send a Lua frame twice: the other buffer has channels */
    if (buf_lua[i] && buf_sent[i]) return;
    buf_sent[i] = 1;
    crsf_tx_idx = i;
    crsf_busy = 1;
    if (out_mode == OUT_JACK_CRSF) {                /* PB7 becomes TX (swap), receiver off */
        USART_CTL0(USART1_BASE) = 0;
        USART_CTL1(USART1_BASE) = USART_CTL1_STRP | JACK_CTL1;
        USART_CTL0(USART1_BASE) = USART_CTL0_TEN | USART_CTL0_UEN;
    }
    USART_TDATA(USART1_BASE) = crsf_buf[crsf_tx_idx][0];
    crsf_pos = 1;
    USART_CTL0(USART1_BASE) |= USART_CTL0_TBEIE;
}

void usart1_irq(void)
{
    uint32_t ctl = USART_CTL0(USART1_BASE), st = USART_STAT(USART1_BASE);
    if (ctl & USART_CTL0_REN) {                    /* jack, between our frames: bytes from the module */
        if (st & (USART_STAT_ORERR | USART_STAT_FERR | USART_STAT_NERR)) USART_INTC(USART1_BASE) = USART_INTC_CLRALL;
        if (st & USART_STAT_RBNE) crx_push((uint8_t)USART_RDATA(USART1_BASE));
        return;
    }
    if ((ctl & USART_CTL0_TBEIE) && (st & USART_STAT_TBE)) {
        if (crsf_pos < buf_len[crsf_tx_idx]) {
            USART_TDATA(USART1_BASE) = crsf_buf[crsf_tx_idx][crsf_pos++];
        } else {
            USART_CTL0(USART1_BASE) = (ctl & ~USART_CTL0_TBEIE) | USART_CTL0_TCIE;
        }
    } else if ((ctl & USART_CTL0_TCIE) && (st & USART_STAT_TC)) {
        USART_CTL0(USART1_BASE) = ctl & ~USART_CTL0_TCIE;
        if (out_mode == OUT_JACK_CRSF) usart1_rx_mode();   /* release PB7: listen for the module */
        crsf_frames++;
        crsf_busy = 0;
    }
}

void systick_irq(void)
{
    ticks++;
}

/* TIM3 update: one frame, and set the time of the next. The counter restarts at 0 by itself, so the new interval counts from
 * this frame (no drift from the interrupt's delay). */
void frame_irq(void)
{
    TIM_INTF(TIM3_BASE) = 0;
    uint32_t us = SKY_US;
    if (out_mode == OUT_JACK_CRSF) {
        if (us_owed < 500 && (USART_STAT(USART1_BASE) & USART_STAT_BSY)) {      /* module still talking: a little later */
            us_owed = (uint16_t)(us_owed + 100);
            TIM_CAR(TIM3_BASE) = 100 - 1;
            return;
        }
        us = jack_us[out_speed];
        if (sync_us && ticks - sync_ms < 2000) {
            int32_t lag = sync_lag;
            us = crsf_next_interval(sync_us, &lag);
            sync_lag = lag;
            us = (uint32_t)((int32_t)us + crsf_drift(sync_us, sync_ppm, &sync_rest));
        }
    }
    us_now = (uint16_t)us;
    if (us > us_owed + (uint32_t)CRSF_MIN_US / 2) us -= us_owed;
    us_owed = 0;
    TIM_CAR(TIM3_BASE) = us - 1;
    if (out_hold || out_mode > OUT_SKY_RADIO) return;
    if (crsf_busy) { frame_skip++; return; }
    crsf_start();
    sample_us = (uint16_t)(sample_us + us);
    if (sample_us >= 1700) { sample_us = 0; sample_req = 1; }
}

void usart2_irq(void)
{
    uint32_t st = USART_STAT(USART2_BASE);
    if (st & USART_STAT_ORERR) USART_INTC(USART2_BASE) = USART_STAT_ORERR;
    if (st & USART_STAT_RBNE) {
        uint8_t b = (uint8_t)USART_RDATA(USART2_BASE);
        uint8_t h = rx_head;
        if ((uint8_t)(h + 1) != rx_tail) { rx_ring[h] = b; rx_head = (uint8_t)(h + 1); }
    }
}

static void clock_init(void)
{
    FMC_WS = 0x31;                                   /* 1 wait state + prefetch, needed above 24 MHz */
    if (RCU_CFG0 & RCU_CFG0_SCSS_MASK) {             /* bootloader may have left the PLL selected */
        RCU_CFG0 &= ~RCU_CFG0_SCS_MASK;
        while (RCU_CFG0 & RCU_CFG0_SCSS_MASK) { }
    }
    RCU_CTL &= ~RCU_CTL_PLLEN;
    while (RCU_CTL & RCU_CTL_PLLSTB) { }
    /* PLL source IRC8M/2 = 4 MHz, x12 = 48 MHz; AHB/APB1/APB2 /1 */
    RCU_CFG0 = (RCU_CFG0 & ~(RCU_CFG0_PLLMF_MASK | RCU_CFG0_PLLSEL | 0x3FF0u)) | (0xAu << 18);
    RCU_CTL |= RCU_CTL_PLLEN;
    while (!(RCU_CTL & RCU_CTL_PLLSTB)) { }
    RCU_CFG0 = (RCU_CFG0 & ~RCU_CFG0_SCS_MASK) | 2u;
    while ((RCU_CFG0 & RCU_CFG0_SCSS_MASK) != (2u << 2)) { }
}

static void gpio_mode(uint32_t port, int pin, uint32_t mode)
{
    GPIO_CTL(port) = (GPIO_CTL(port) & ~(3u << (2 * pin))) | (mode << (2 * pin));
}

static void periph_init(void)
{
    RCU_AHBEN |= RCU_AHBEN_PA | RCU_AHBEN_PB | RCU_AHBEN_PC | RCU_AHBEN_PF;

    /* reset what the bootloader may have used */
    RCU_APB1RST |= RCU_APB1_USART2;  RCU_APB1RST &= ~RCU_APB1_USART2;
    RCU_APB2RST |= RCU_APB2_TIM15 | RCU_APB2_USART1;
    RCU_APB2RST &= ~(RCU_APB2_TIM15 | RCU_APB2_USART1);

    /* PB15 = reply line to the SoC, idle high */
    GPIO_BOP(GPIOB_BASE) = 1u << 15;
    gpio_mode(GPIOB_BASE, 15, 1);

    /* buzzer amp enable PA10 and buzzer PA11: quiet */
    GPIO_BC(GPIOA_BASE) = (1u << 10) | (1u << 11);
    gpio_mode(GPIOA_BASE, 10, 1);
    gpio_mode(GPIOA_BASE, 11, 1);

    /* PA8 = SoC link RX: USART2 with TX/RX swapped, AF4, pull-up */
    GPIO_AFSEL1(GPIOA_BASE) = (GPIO_AFSEL1(GPIOA_BASE) & ~0xFu) | 4u;
    GPIO_PUD(GPIOA_BASE) = (GPIO_PUD(GPIOA_BASE) & ~(3u << 16)) | (1u << 16);
    gpio_mode(GPIOA_BASE, 8, 2);

    RCU_APB1EN |= RCU_APB1_USART2;
    USART_CTL0(USART2_BASE) = 0;
    USART_CTL1(USART2_BASE) = USART_CTL1_STRP;
    USART_BAUD(USART2_BASE) = (SYSCLK_HZ + 57600 / 2) / 57600;
    USART_CTL0(USART2_BASE) = USART_CTL0_REN | USART_CTL0_RBNEIE | USART_CTL0_UEN;
    NVIC_ISER0 = 1u << IRQ_USART2;

    /* TIM15 free-running at 48 MHz: bit timing for the replies */
    RCU_APB2EN |= RCU_APB2_TIM15;
    TIM_PSC(TIM15_BASE) = 0;
    TIM_CAR(TIM15_BASE) = 0xFFFF;
    TIM_SWEVG(TIM15_BASE) = 1;
    TIM_CTL0(TIM15_BASE) = 1;

    /* TIM3 at 1 MHz: starts the frames (frame_irq) */
    RCU_APB1EN |= RCU_APB1_TIM3;
    RCU_APB1RST |= RCU_APB1_TIM3; RCU_APB1RST &= ~RCU_APB1_TIM3;
    TIM_PSC(TIM3_BASE) = SYSCLK_HZ / 1000000 - 1;
    TIM_CAR(TIM3_BASE) = SKY_US - 1;
    TIM_SWEVG(TIM3_BASE) = 1;
    TIM_INTF(TIM3_BASE) = 0;
    TIM_INTEN(TIM3_BASE) = 1;
    TIM_CTL0(TIM3_BASE) = 1;
    NVIC_ISER0 = 1u << IRQ_TIM3;

    /* 1 kHz tick */
    SYST_RVR = SYSCLK_HZ / 1000 - 1;
    SYST_CVR = 0;
    SYST_CSR = 7;
}

/* ---- settings: live (RAM, may be unsaved) and the saved copy ---- */
#define STOCK_MAP_PAGE 0x0800E800u     /* stock pages, read only (first start: settings built from them) */
#define STOCK_BTN_PAGE 0x0800E000u
#define STOCK_CAL_PAGE 0x0800EC00u

static config_t cfg, cfg_saved;
static uint32_t cfg_seq;               /* seq of the saved record (0 = none) */
static uint8_t cfg_page;               /* 0 none, 1 A, 2 B: where the saved record is */
static uint8_t cfg_src;                /* CFG_SRC_* */

static void cfg_load(void)
{
    cfg_page = (uint8_t)cfg_pick((const uint8_t *)CFG_PAGE_A, (const uint8_t *)CFG_PAGE_B, &cfg, &cfg_seq);
    if (cfg_page) cfg_src = CFG_SRC_OWN;
    else {
        cfg_seq = 0;
        cfg_src = CFG_SRC_FACTORY;
        cfg_first(&cfg, (const volatile uint16_t *)STOCK_CAL_PAGE);
    }
    cfg_saved = cfg;
}

static int cfg_save(void)              /* write the live settings to the other page */
{
    static uint8_t rec[CFG_REC_LEN];
    static uint16_t ofs[CFG_REC_LEN / 2], val[CFG_REC_LEN / 2];
    uint32_t page = cfg_page == 1 ? CFG_PAGE_B : CFG_PAGE_A;
    cfg_to_record(&cfg, cfg_seq + 1, rec);
    for (int i = 0; i < CFG_REC_LEN / 2; i++) { ofs[i] = (uint16_t)(2 * i); val[i] = (uint16_t)(rec[2 * i] | rec[2 * i + 1] << 8); }
    irq_off();
    int r = flash_write_page(page, ofs, val, CFG_REC_LEN / 2);
    irq_on();
    if (!r) return 0;
    cfg_seq++;
    cfg_page = page == CFG_PAGE_A ? 1 : 2;
    cfg_src = CFG_SRC_OWN;
    cfg_saved = cfg;
    return 1;
}

static int cfg_dirty(void)
{
    uint8_t a[CFG_BODY_LEN], b[CFG_BODY_LEN];
    cfg_to_body(&cfg, a); cfg_to_body(&cfg_saved, b);
    for (int i = 0; i < CFG_BODY_LEN; i++) if (a[i] != b[i]) return 1;
    return 0;
}

/* ---- key click: TIM1 CH4 PWM on PA11 (2 kHz), amp enable PA10 (as stock) ---- */
static uint8_t click_left;             /* 10 ms ticks */

static void buzzer_init(void)
{
    RCU_APB2EN |= RCU_APB2_TIM1;
    TIM_CTL0(TIM1_BASE) = 0x80;        /* auto-reload preload */
    TIM_PSC(TIM1_BASE) = 47;           /* 1 MHz */
    TIM_CAR(TIM1_BASE) = 499;          /* 2 kHz */
    TIM_CHCTL1(TIM1_BASE) = 0x6800;    /* CH4: PWM mode 1 + compare preload (as stock 0x800 | 0x6000) */
    TIM_CHCTL2(TIM1_BASE) = 0x1000;    /* CH4 output enable */
    TIM_CH3CV_CH4(TIM1_BASE) = 0;      /* silent */
    TIM_CCHP(TIM1_BASE) = 0x8000;      /* main output enable */
    TIM_CTL0(TIM1_BASE) |= 1;
    GPIO_AFSEL1(GPIOA_BASE) = (GPIO_AFSEL1(GPIOA_BASE) & ~(0xFu << 12)) | (2u << 12);   /* PA11 AF2 */
    gpio_mode(GPIOA_BASE, 11, 2);
}

static void click(void)
{
    static const uint16_t duty[4] = { 0, 40, 100, 250 };   /* volume 1..3 as stock's three levels */
    GPIO_BOP(GPIOA_BASE) = 1u << 10;   /* amp on */
    TIM_CH3CV_CH4(TIM1_BASE) = duty[cfg.volume & 3];
    click_left = 4;                    /* 40 ms */
}

static void click_tick(void)
{
    if (click_left && --click_left == 0) TIM_CH3CV_CH4(TIM1_BASE) = 0;
}

static button_t btn[N_BTN];
static int8_t mpos_sel = -1;
static uint16_t mpos_us;
static uint16_t sw_last[2] = { 0xFFFF, 0xFFFF };
static uint16_t adc_raw[N_ADC];
static uint16_t in_val[N_IN];
uint16_t ch_us[16];

static void gpio_pull_up_input(uint32_t port, int pin)
{
    GPIO_PUD(port) = (GPIO_PUD(port) & ~(3u << (2 * pin))) | (1u << (2 * pin));
    GPIO_CTL(port) &= ~(3u << (2 * pin));
}

static void inputs_init(void)
{
    /* buttons L1 PB11, L2 PB4, R1 PC13, R2 PB8, RTH PF7; switches PF0/PF1, PB13/PB14;
     * unknown extra inputs stock also pulls up: PF6, PB2, PB12, PC14, PC15 */
    static const struct { uint32_t port; uint8_t pin; } in[] = {
        { GPIOB_BASE, 11 }, { GPIOB_BASE, 4 }, { GPIOC_BASE, 13 }, { GPIOB_BASE, 8 }, { GPIOF_BASE, 7 },
        { GPIOF_BASE, 0 }, { GPIOF_BASE, 1 }, { GPIOB_BASE, 13 }, { GPIOB_BASE, 14 },
        { GPIOF_BASE, 6 }, { GPIOB_BASE, 2 }, { GPIOB_BASE, 12 }, { GPIOC_BASE, 14 }, { GPIOC_BASE, 15 },
    };
    for (unsigned i = 0; i < sizeof in / sizeof in[0]; i++) gpio_pull_up_input(in[i].port, in[i].pin);

    /* LEDs L1 PA15, L2 PB3, R1 PB9, R2 PB10, RTH PB6 (high = on); PB5, PA12 low as stock */
    GPIO_BC(GPIOA_BASE) = (1u << 15) | (1u << 12);
    GPIO_BC(GPIOB_BASE) = (1u << 3) | (1u << 9) | (1u << 10) | (1u << 6) | (1u << 5);
    gpio_mode(GPIOA_BASE, 15, 1); gpio_mode(GPIOA_BASE, 12, 1);
    gpio_mode(GPIOB_BASE, 3, 1); gpio_mode(GPIOB_BASE, 9, 1); gpio_mode(GPIOB_BASE, 10, 1);
    gpio_mode(GPIOB_BASE, 6, 1); gpio_mode(GPIOB_BASE, 5, 1);

    /* analog PA0..PA7, PB0, PB1 */
    for (int p = 0; p < 8; p++) gpio_mode(GPIOA_BASE, p, 3);
    gpio_mode(GPIOB_BASE, 0, 3); gpio_mode(GPIOB_BASE, 1, 3);

    /* ADC: clock from the 28 MHz internal oscillator, 13.5-cycle sampling, calibrate */
    RCU_CTL1 |= 1u;
    for (uint32_t t = 0; t < 100000 && !(RCU_CTL1 & 2u); t++) { }
    RCU_APB2EN |= RCU_APB2_ADC;
    RCU_APB2RST |= RCU_APB2_ADC; RCU_APB2RST &= ~RCU_APB2_ADC;
    ADC_CTL0 = 0;
    ADC_SAMPT1 = 0x12492492u;          /* channels 0..9: code 2 */
    ADC_RSQ0 = 0;                      /* one conversion */
    ADC_CTL1 = ADC_CTL1_ADCON | ADC_CTL1_ETERC;
    for (volatile int t = 0; t < 1000; t++) { }
    ADC_CTL1 |= ADC_CTL1_RSTCLB;
    for (uint32_t t = 0; t < 100000 && (ADC_CTL1 & ADC_CTL1_RSTCLB); t++) { }
    ADC_CTL1 |= ADC_CTL1_CLB;
    for (uint32_t t = 0; t < 100000 && (ADC_CTL1 & ADC_CTL1_CLB); t++) { }

}

static uint16_t adc_read(uint8_t ch, int n)
{
    uint32_t sum = 0;
    for (int i = 0; i < n; i++) {
        ADC_RSQ2 = ch;
        ADC_CTL1 |= ADC_CTL1_ADCON;    /* start */
        for (uint32_t t = 0; t < 2000 && !(ADC_STAT & ADC_STAT_EOC); t++) { }
        sum += ADC_RDATA & 0xFFFu;
    }
    return (uint16_t)(sum / (uint32_t)n);
}

static void set_led(uint32_t port, int pin, int on)
{
    GPIO_BOP(port) = on ? (1u << pin) : (1u << (pin + 16));
}

static uint8_t btn_seen;               /* buttons held at any moment since the last d7 */

static void sample_task(void)          /* sticks, knobs and switch positions -> input values (about 0.7 ms) */
{
    for (int k = 0; k < N_ADC; k++) adc_raw[k] = adc_read(adc_channel[k], k < 4 ? 64 : 32);
    uint32_t pb = GPIO_ISTAT(GPIOB_BASE), pf = GPIO_ISTAT(GPIOF_BASE);
    inputs_compute(adc_raw, &cfg.cal, switch_value((pf >> 0) & 1, (pf >> 1) & 1), switch_value((pb >> 13) & 1, (pb >> 14) & 1), btn, in_val);
}

static void inputs_task(void)          /* every 10 ms: buttons (debounce counts these), LEDs, clicks */
{
    uint32_t pb = GPIO_ISTAT(GPIOB_BASE), pc = GPIO_ISTAT(GPIOC_BASE), pf = GPIO_ISTAT(GPIOF_BASE);
    for (int i = 0; i < N_BTN; i++) btn[i].latching = (cfg.latching >> i) & 1u;
    button_tick(&btn[0], !(pb & (1u << 11)));
    button_tick(&btn[1], !(pb & (1u << 4)));
    button_tick(&btn[2], !(pc & (1u << 13)));
    button_tick(&btn[3], !(pb & (1u << 8)));
    button_tick(&btn[4], !(pf & (1u << 7)));
    btn_seen |= (uint8_t)((!(pb & (1u << 11)) ? 1u : 0u) | (!(pb & (1u << 4)) ? 2u : 0u) | (!(pc & (1u << 13)) ? 4u : 0u) |
                          (!(pb & (1u << 8)) ? 8u : 0u) | (!(pf & (1u << 7)) ? 16u : 0u));
    int8_t sel_before = mpos_sel;
    mpos_us = multipos_tick(btn, cfg.multipos, &mpos_sel);
    int btn_click = sel_before >= 0 && mpos_sel != sel_before;
    for (int i = 0; i < N_BTN; i++) if (btn[i].toggled) btn_click = 1;
    set_led(GPIOA_BASE, 15, btn[0].on);
    set_led(GPIOB_BASE, 3, btn[1].on);
    set_led(GPIOB_BASE, 9, btn[2].on);
    set_led(GPIOB_BASE, 10, btn[3].on);
    set_led(GPIOB_BASE, 6, btn[4].on);

    uint16_t sw1 = switch_value((pf >> 0) & 1, (pf >> 1) & 1);
    uint16_t sw2 = switch_value((pb >> 13) & 1, (pb >> 14) & 1);
    int sw_click = (sw_last[0] != 0xFFFF && (sw1 != sw_last[0] || sw2 != sw_last[1]));
    sw_last[0] = sw1; sw_last[1] = sw2;

    click_tick();
    if ((btn_click && (cfg.beep & BEEP_BUTTONS)) || (sw_click && (cfg.beep & BEEP_SWITCHES))) click();
}

/* ---- watchdog: ~1 s (IRC40K / 64, reload 625) ---- */
static void wdg_set(uint32_t psc, uint32_t rld)
{
    FWDGT_CTL = 0x5555;
    FWDGT_PSC = psc;
    FWDGT_RLD = rld;
    while (FWDGT_STAT & 3u) { }
    FWDGT_CTL = 0xAAAA;
}
static void wdg_start(void) { FWDGT_CTL = 0xCCCC; wdg_set(4, 625); }
static inline void wdg_kick(void) { FWDGT_CTL = 0xAAAA; }

/* ---- replies: 57600 8N1 bit-banged on PB15 against TIM15 ---- */
static void tx_byte(uint8_t b)
{
    uint32_t bits = (1u << 9) | ((uint32_t)b << 1);   /* start 0, 8 data LSB first, stop 1 */
    uint16_t t0 = (uint16_t)TIM_CNT(TIM15_BASE);
    for (uint32_t k = 0; k <= 10; k++) {
        uint16_t edge = (uint16_t)((k * 2500u) / 3u);  /* 48 MHz / 57600 = 833.33 ticks per bit */
        while ((uint16_t)((uint16_t)TIM_CNT(TIM15_BASE) - t0) < edge) { }
        if (k == 10) break;                            /* end of the stop bit */
        GPIO_BOP(GPIOB_BASE) = ((bits >> k) & 1u) ? (1u << 15) : (1u << 31);   /* set or reset PB15 */
    }
}

static void service(void);

static void reply(uint8_t cmd, const uint8_t *pl, uint8_t len)
{
    uint8_t f[PROTO_HDRLEN + 3 + CFG_BODY_LEN];
    if (len > CFG_BODY_LEN) return;
    int n = proto_build(f, cmd, pl, len);
    for (int i = 0; i < n; i++) {
        tx_byte(f[i]);
        service();                     /* the line idles high meanwhile: only a longer stop bit for the receiver */
    }
}

static const uint8_t ok[2] = { 'O', 'K' }, no[2] = { 'N', 'O' };

/* ---- a5 "BOOT": set the bootloader flag and reset ---- */
static void enter_bootloader(void)
{
    static const uint16_t ofs[2] = { 0, 4 }, val[2] = { 0x0103, 0xABCD };
    irq_off();
    wdg_set(6, 0xFFF);                 /* longest period (>= 17 s) in case the watchdog survives the reset */
    flash_write_page(BOOTFLAG_PAGE, ofs, val, 2);
    __asm volatile ("dsb" ::: "memory");
    SCB_AIRCR = 0x05FA0004u;           /* system reset (the bootloader stays when the flag is set) */
    for (;;) { }
}

static void channels_update(void) { cfg_channels(&cfg, in_val, mpos_us, ch_us); }

/* stock read requests carry "R" 01 (or nothing) */
static int is_read(const proto_rx_t *p)
{
    return p->len == 0 || (p->len == 2 && p->pl[0] == 'R' && p->pl[1] == 0x01);
}

static void handle(const proto_rx_t *p)
{
    uint8_t buf[32];
    switch (p->cmd) {
    case 0xa1:                         /* version */
        reply(0xa0, version_reply, sizeof version_reply);
        break;
    case 0xa5:                         /* back to the bootloader (fyflash) */
        if (p->len == 4 && p->pl[0] == 'B' && p->pl[1] == 'O' && p->pl[2] == 'O' && p->pl[3] == 'T') {
            reply(0xa5, ok, 2);
            enter_bootloader();
        }
        break;
    case 0xb1:                         /* 16 channels in us, big-endian */
        for (int c = 0; c < 16; c++) { buf[2 * c] = (uint8_t)(ch_us[c] >> 8); buf[2 * c + 1] = (uint8_t)ch_us[c]; }
        reply(0xb1, buf, 32);
        break;
    case 0xd0: {                       /* settings info */
        uint8_t inf[10] = { 1, CFG_FORMAT, cfg_src, (uint8_t)cfg_dirty(), cfg_page,
                            (uint8_t)cfg_seq, (uint8_t)(cfg_seq >> 8), (uint8_t)(cfg_seq >> 16), (uint8_t)(cfg_seq >> 24),
                            CFG_BODY_LEN };
        reply(0xd0, inf, sizeof inf);
        break;
    }
    case 0xd1: {                       /* read the live settings body */
        static uint8_t body[CFG_BODY_LEN];
        cfg_to_body(&cfg, body);
        reply(0xd1, body, CFG_BODY_LEN);
        break;
    }
    case 0xd2:                         /* set the live settings (checked as a whole, applied at once, not saved) */
        if (p->len == CFG_BODY_LEN && cfg_from_body(&cfg, p->pl)) {
            channels_update();
            reply(0xd2, ok, 2);
        } else reply(0xd2, no, 2);
        break;
    case 0xd3:                         /* save the live settings to flash */
        reply(0xd3, cfg_save() ? ok : no, 2);
        break;
    case 0xd4:                         /* back to the saved settings */
        cfg = cfg_saved;
        channels_update();
        reply(0xd4, ok, 2);
        break;
    case 0xd5: {                       /* raw ADC (averaged, as used for the sticks), 10 x u16 LE in calibration order */
        uint8_t r[2 * N_ADC];
        for (int k = 0; k < N_ADC; k++) { r[2 * k] = (uint8_t)adc_raw[k]; r[2 * k + 1] = (uint8_t)(adc_raw[k] >> 8); }
        reply(0xd5, r, sizeof r);
        break;
    }
    case 0xd7: {                       /* physical controls: [1, raw ADC as d5, left and right switch (0, 1 middle, 2), buttons held since
                                        * the last d7 (bit 0..4 = L1, L2, R1, R2, RTH)] */
        uint8_t r[24];
        r[0] = 1;
        for (int k = 0; k < N_ADC; k++) { r[1 + 2 * k] = (uint8_t)adc_raw[k]; r[2 + 2 * k] = (uint8_t)(adc_raw[k] >> 8); }
        r[21] = (uint8_t)(in_val[9] / 500); r[22] = (uint8_t)(in_val[10] / 500); r[23] = btn_seen;
        btn_seen = 0;
        reply(0xd7, r, sizeof r);
        break;
    }
    case 0xd6: {                       /* stock (factory) calibration page, read only: valid, hi[10], mid[10], lo[10] LE */
        static uint8_t r[1 + 6 * N_ADC];
        cal_t sc;
        r[0] = (uint8_t)cal_from_page((const volatile uint16_t *)STOCK_CAL_PAGE, &sc);
        if (!r[0]) cal_default(&sc);
        for (int k = 0; k < N_ADC; k++) {
            r[1 + 2 * k] = (uint8_t)sc.hi[k];  r[2 + 2 * k] = (uint8_t)(sc.hi[k] >> 8);
            r[21 + 2 * k] = (uint8_t)sc.mid[k]; r[22 + 2 * k] = (uint8_t)(sc.mid[k] >> 8);
            r[41 + 2 * k] = (uint8_t)sc.lo[k];  r[42 + 2 * k] = (uint8_t)(sc.lo[k] >> 8);
        }
        reply(0xd6, r, sizeof r);
        break;
    }
    case 0xb4: {                       /* serial: the chip's 96-bit unique ID, 3 words big-endian (as stock) */
        const volatile uint32_t *uid = (const volatile uint32_t *)UID_BASE;
        for (int w = 0; w < 3; w++) {
            uint32_t v = uid[w];
            buf[4 * w] = (uint8_t)(v >> 24); buf[4 * w + 1] = (uint8_t)(v >> 16);
            buf[4 * w + 2] = (uint8_t)(v >> 8); buf[4 * w + 3] = (uint8_t)v;
        }
        reply(0xb4, buf, 12);
        break;
    }
    case 0xc0:                         /* queue one CRSF frame for the module (jack mode only) */
        reply(0xc0, (out_mode == OUT_JACK_CRSF && crsf_tx_allowed(p->pl, p->len) && crsf_q_put(&lua_txq, p->pl, p->len)) ? ok : no, 2);
        break;
    case 0xc1: {                       /* frames from the module: [frames left after this, drops, {frame}...] */
        static uint8_t r[CFG_BODY_LEN];
        int n = 2, m;
        while ((m = crsf_q_peek_len(&lua_rxq)) > 0 && n + m <= (int)sizeof r) n += crsf_q_get(&lua_rxq, r + n);
        r[0] = (uint8_t)crsf_q_count(&lua_rxq);
        r[1] = lua_rxq.drops;
        reply(0xc1, r, (uint8_t)n);
        break;
    }
    case 0xc2: {                       /* link: [1, output, age of the link stats (10 ms, 255 = none), ok, bad, lost, lua sent (u16 BE),
                                        * tx drops, len, link stats frame, len, latest mLRS statistics frame] */
        static uint8_t r[13 + CRSF_MAXF + 1 + CRSF_MAXF];
        const telem_slot_t *ls = telem_find(&telem, CRSF_LINK_STATS), *ms = telem_find(&telem, 0x82);
        uint8_t link_len = ls ? ls->len : 0, mlrs_len = ms ? ms->len : 0;
        uint32_t age = ls ? (ticks - ls->ms) / 10 : 255;
        r[0] = 1; r[1] = out_mode;
        r[2] = (uint8_t)(age > 255 ? 255 : age);
        r[3] = (uint8_t)(crx_ok >> 8); r[4] = (uint8_t)crx_ok; r[5] = (uint8_t)(crx_bad >> 8); r[6] = (uint8_t)crx_bad;
        r[7] = (uint8_t)(crx_lost >> 8); r[8] = (uint8_t)crx_lost; r[9] = (uint8_t)(lua_sent >> 8); r[10] = (uint8_t)lua_sent;
        r[11] = lua_txq.drops; r[12] = link_len;
        for (int i = 0; i < link_len; i++) r[13 + i] = ls->f[i];
        int k = 13 + link_len;
        r[k++] = mlrs_len;
        for (int i = 0; i < mlrs_len; i++) r[k++] = ms->f[i];
        reply(0xc2, r, (uint8_t)k);
        break;
    }
    case 0xc3: {                       /* telemetry newer than <seq u32 LE> (none = all): [1, output, seq u32 LE, more, 0,
                                        * {age 20 ms, count, frame}...]; ask again with the returned seq */
        static uint8_t r[CFG_BODY_LEN];
        if (p->len != 4 && !is_read(p)) break;
        uint32_t since = p->len == 4 ? p->pl[0] | (uint32_t)p->pl[1] << 8 | (uint32_t)p->pl[2] << 16 | (uint32_t)p->pl[3] << 24 : 0, last;
        uint8_t more;
        int n = telem_read(&telem, since, ticks, r + 8, (int)sizeof r - 8, &last, &more);
        r[0] = 1; r[1] = out_mode;
        r[2] = (uint8_t)last; r[3] = (uint8_t)(last >> 8); r[4] = (uint8_t)(last >> 16); r[5] = (uint8_t)(last >> 24);
        r[6] = more; r[7] = 0;
        reply(0xc3, r, (uint8_t)(8 + n));
        break;
    }
    case 0xc4: {                       /* diagnostics, all u16/u32 BE: [1, output, speed, sync valid, frames sent u32, interval used,
                                        * interval asked, last offset (signed), timing frames, ok, bad, lost, frames skipped, clock ppm (signed)] in us */
        uint8_t r[26];
        uint32_t n = crsf_frames;
        int sv = sync_us && ticks - sync_ms < 2000;
        uint16_t v[9] = { us_now, (uint16_t)sync_us, (uint16_t)sync_last, sync_n, crx_ok, crx_bad, crx_lost, frame_skip, (uint16_t)sync_ppm };
        r[0] = 1; r[1] = out_mode; r[2] = out_speed; r[3] = (uint8_t)sv;
        r[4] = (uint8_t)(n >> 24); r[5] = (uint8_t)(n >> 16); r[6] = (uint8_t)(n >> 8); r[7] = (uint8_t)n;
        for (int i = 0; i < 9; i++) { r[8 + 2 * i] = (uint8_t)(v[i] >> 8); r[9 + 2 * i] = (uint8_t)v[i]; }
        reply(0xc4, r, sizeof r);
        break;
    }
    case 0xb8:                         /* jack mode read: 'C' = CRSF out (stock: 'P'/'M'/'S'); writes ignored */
        if (is_read(p)) { buf[0] = 'C'; buf[1] = 0; reply(0xb8, buf, 2); }
        break;
    default:
        break;                         /* not implemented: no reply */
    }
}

/* everything that must not wait: called by the main loop and between the bytes of a reply */
static uint32_t next_input;
static void service(void)
{
    wdg_kick();
    if ((int32_t)(ticks - next_input) >= 0) {
        next_input += 10;
        if ((int32_t)(ticks - next_input) > 50) next_input = ticks;   /* after a flash write: no catch-up burst */
        inputs_task();
        if (out_mode != OUT_JACK_CRSF) { sample_task(); channels_update(); crsf_update(ch_us); }
        out_apply(cfg.output, cfg.speed, ch_us);
    }
    if (sample_req) {
        sample_req = 0;
        if (out_mode == OUT_JACK_CRSF) { sample_task(); channels_update(); crsf_update(ch_us); }
    }
    crx_task();
}

int main(void)
{
    clock_init();
    periph_init();
    cfg_load();
    inputs_init();
    buzzer_init();
    inputs_task();
    sample_task();
    channels_update();
    crsf_init();
    out_apply(cfg.output, cfg.speed, ch_us);
    proto_rx_init(&prx);
    wdg_start();
    irq_on();

    next_input = ticks;
    for (;;) {
        service();
        while (rx_tail != rx_head) {
            uint8_t b = rx_ring[rx_tail];
            rx_tail = (uint8_t)(rx_tail + 1);
            if (proto_rx_byte(&prx, b)) handle(&prx);
        }
    }
}
