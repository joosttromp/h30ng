#include "inputs.h"

const uint8_t adc_channel[N_ADC] = { 6, 7, 0, 1, 4, 5, 8, 9, 2, 3 };
static const uint8_t deadband[N_ADC] = { 100, 100, 100, 100, 60, 60, 200, 200, 200, 200 };

int cal_from_page(const volatile uint16_t *page, cal_t *c)
{
    if (page[0x80] != 0xABCD || page[0x81] != 0x0202) return 0;
    for (int k = 0; k < N_ADC; k++) {
        c->hi[k] = page[k];
        c->mid[k] = page[N_ADC + k];
        c->lo[k] = page[2 * N_ADC + k];
    }
    return 1;
}

void cal_default(cal_t *c)
{
    for (int k = 0; k < N_ADC; k++) { c->hi[k] = 3900; c->mid[k] = 2048; c->lo[k] = 200; }
}

static int16_t clamp1000(int32_t v) { return (int16_t)(v < 0 ? 0 : v > 1000 ? 1000 : v); }

int16_t scale_axis(uint16_t raw, uint16_t hi, uint16_t mid, uint16_t lo, uint16_t db)
{
    int32_t r = raw, h = hi, m = mid, l = lo, d = db;
    if (r > m + d) {
        int32_t span = h - m - d;
        if (span <= 0) return 1000;
        return clamp1000(500 + (r - m - d) * 500 / span);
    }
    if (r < m - d) {
        int32_t span = m - d - l;
        if (span <= 0) return 0;
        return clamp1000(500 + (r - m + d) * 500 / span);
    }
    return 500;
}

void button_tick(button_t *b, int pressed)
{
    int event = 0;
    b->toggled = 0;
    b->down = 0;
    if (pressed) {
        b->release = 0;
        if (b->press < 200) b->press++;
        if (b->press == 3) b->down = 1;
        if (b->press == 151) event = 1;                /* long press (1.5 s): acts once, like a press */
        b->was_pressed = 1;
    } else {
        if (b->was_pressed && b->press >= 3 && b->press <= 149) event = 1;   /* short press, on release */
        b->was_pressed = 0;
        b->press = 0;
        if (b->release < 10) b->release++;
    }
    if (b->latching) {
        if (event) { b->on = !b->on; b->toggled = 1; }
    } else {
        if (b->release >= 2) b->on = 0;
        else if (b->press >= 2) b->on = 1;
    }
}

uint16_t switch_value(int a, int b)
{
    if (!a) return 1000;
    return b ? 500 : 0;
}

void inputs_compute(const uint16_t raw[N_ADC], const cal_t *c, uint16_t sw1, uint16_t sw2,
                    const button_t btn[N_BTN], uint16_t val[N_IN])
{
    int16_t a[N_ADC];
    for (int k = 0; k < N_ADC; k++) a[k] = scale_axis(raw[k], c->hi[k], c->mid[k], c->lo[k], deadband[k]);
    for (int i = 0; i < N_IN; i++) val[i] = 0;          /* 0, 7, 11, 12, 19, 22: no control */
    val[1] = (uint16_t)a[2];                            /* left stick X */
    val[2] = (uint16_t)(1000 - a[3]);                   /* left stick Y */
    val[3] = (uint16_t)a[1];                            /* right stick X */
    val[4] = (uint16_t)(1000 - a[0]);                   /* right stick Y: up = high (stock had it the other way) */
    val[5] = (uint16_t)(1000 - a[9]);                   /* small stick X3 */
    val[6] = (uint16_t)(1000 - a[8]);                   /* small stick Y3 */
    val[13] = (uint16_t)(1000 - a[4]);                  /* knob AUX1 */
    val[14] = (uint16_t)(1000 - a[5]);                  /* knob AUX2 */
    val[15] = (uint16_t)(1000 - a[7]);                  /* small stick X4 */
    val[16] = (uint16_t)(1000 - a[6]);                  /* small stick Y4 */
    val[9] = sw1;
    val[10] = sw2;
    static const uint8_t btn_id[N_BTN] = { 17, 18, 20, 21, 8 };   /* L1, L2, R1, R2, RTH */
    for (int i = 0; i < N_BTN; i++) val[btn_id[i]] = btn[i].on ? 0 : 1000;
}

uint16_t multipos_tick(button_t btn[N_BTN], uint8_t members, int8_t *sel)
{
    members &= (1u << N_BTN) - 1;
    if (!members) { *sel = -1; return 0; }
    if (*sel < 0 || !(members & (1u << *sel))) {           /* power-up or members changed: first member */
        for (int i = 0; i < N_BTN; i++) if (members & (1u << i)) { *sel = (int8_t)i; break; }
    }
    for (int i = 0; i < N_BTN; i++) if ((members & (1u << i)) && btn[i].down) *sel = (int8_t)i;
    int pos = 0;
    for (int i = 0; i < N_BTN; i++) {
        if (!(members & (1u << i))) continue;
        btn[i].on = (i == *sel);
        btn[i].toggled = 0;                                    /* members never toggle by themselves */
        if (i < *sel) pos++;
    }
    return (uint16_t)(1165 + 130 * pos);                       /* ArduPilot band centres 1165 .. 1815 */
}
