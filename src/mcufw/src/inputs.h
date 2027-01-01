/* Inputs -> input values (0..1000) -> 16 channels in us. Pure C, host-tested (test/test_inputs.c).
 * Behaviour as the stock H30B 1.3 firmware (facts in docs/SKYMCU_STOCK_INVENTORY.md), own code. */
#ifndef INPUTS_H
#define INPUTS_H
#include <stdint.h>

#define N_ADC 10          /* analog inputs, in stock order k: ADC channels 6,7,0,1,4,5,8,9,2,3 */
#define N_BTN 5           /* L1, L2, R1, R2, RTH */
#define N_IN  23          /* input ids 0..22 (0 = unassigned) */

extern const uint8_t adc_channel[N_ADC];

typedef struct {
    uint16_t hi[N_ADC], mid[N_ADC], lo[N_ADC];   /* ADC counts: one end, centre, other end */
} cal_t;

/* stock calibration page 0x0800EC00: hi[10], mid[10], lo[10] halfwords, magic 0xABCD/0x0202 at +0x100 */
int cal_from_page(const volatile uint16_t *page, cal_t *c);
void cal_default(cal_t *c);

/* raw ADC count -> 0..1000 with centre deadband (stock formula) */
int16_t scale_axis(uint16_t raw, uint16_t hi, uint16_t mid, uint16_t lo, uint16_t db);

typedef struct {
    uint8_t latching;     /* 1: toggles on press, 0: on while held */
    uint8_t on;           /* current state */
    uint8_t press, release;   /* consecutive 10 ms ticks pressed / released */
    uint8_t was_pressed;
    uint8_t toggled;      /* set by button_tick when a latching button changed state (for the key click) */
    uint8_t down;         /* set by button_tick on the tick a press is confirmed (30 ms held) */
} button_t;

/* one 10 ms tick with the debounced-raw level (1 = pressed) */
void button_tick(button_t *b, int pressed);

/* 3-position switch from its two pins (stock decode): returns 0 / 500 / 1000 */
uint16_t switch_value(int a, int b);

/* input values (index = input id) from calibrated axes, switches, buttons */
void inputs_compute(const uint16_t raw[N_ADC], const cal_t *c, uint16_t sw1, uint16_t sw2,
                    const button_t btn[N_BTN], uint16_t val[N_IN]);

/* multi-position buttons: members (bit i = btn[i]) act as a radio group; *sel = selected button index (or -1).
 * Sets btn[i].on for members; returns the output in us (ArduPilot band centre of the position) or 0 without members. */
uint16_t multipos_tick(button_t btn[N_BTN], uint8_t members, int8_t *sel);

#endif
