/* host tests for inputs / buttons / switches / channels (expected values from the stock behaviour) */
#include <stdio.h>
#include <string.h>
#include "inputs.h"
#include "map.h"
#include "config.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

int main(void)
{
    /* scale: centre band, ends, clamping, beyond the calibrated range */
    CHECK(scale_axis(2000, 3800, 2000, 200, 100) == 500);
    CHECK(scale_axis(2099, 3800, 2000, 200, 100) == 500);
    CHECK(scale_axis(3800, 3800, 2000, 200, 100) == 1000);
    CHECK(scale_axis(4095, 3800, 2000, 200, 100) == 1000);
    CHECK(scale_axis(200, 3800, 2000, 200, 100) == 0);
    CHECK(scale_axis(0, 3800, 2000, 200, 100) == 0);
    CHECK(scale_axis(2950, 3800, 2000, 200, 100) == 500 + (2950 - 2100) * 500 / 1700);
    CHECK(scale_axis(1000, 3800, 2000, 200, 100) == 500 + (1000 - 1900) * 500 / 1700);
    CHECK(scale_axis(3000, 2000, 2000, 200, 100) == 1000);   /* broken calibration: no division by 0 */
    CHECK(scale_axis(0, 3800, 150, 100, 100) == 0);       /* low span <= 0 */

    /* switches (stock decode): pin a low -> 1000; a high: b high -> 500, b low -> 0 */
    CHECK(switch_value(0, 0) == 1000 && switch_value(0, 1) == 1000);
    CHECK(switch_value(1, 1) == 500 && switch_value(1, 0) == 0);

    /* latching button: 1 tick press = bounce (ignored); 5 ticks = toggle on release; long press toggles at 1.5 s */
    button_t b = { .latching = 1 };
    button_tick(&b, 1); button_tick(&b, 0);                       CHECK(!b.on);
    { for (int i = 0; i < 5; i++) button_tick(&b, 1); }               CHECK(!b.on);
    button_tick(&b, 0);                                           CHECK(b.on);
    for (int i = 0; i < 5; i++) button_tick(&b, 1);
    button_tick(&b, 0);                                           CHECK(!b.on);
    { for (int i = 0; i < 150; i++) button_tick(&b, 1); }             CHECK(!b.on);
    button_tick(&b, 1);                                           CHECK(b.on);       /* 151st tick */
    { for (int i = 0; i < 300; i++) button_tick(&b, 1); }             CHECK(b.on);
    button_tick(&b, 0);                                           CHECK(b.on);       /* no second toggle on release */

    /* momentary: on after 2 ticks held, off after 2 ticks released */
    button_t m = { .latching = 0 };
    button_tick(&m, 1);                                           CHECK(!m.on);
    button_tick(&m, 1);                                           CHECK(m.on);
    button_tick(&m, 0);                                           CHECK(m.on);
    button_tick(&m, 0);                                           CHECK(!m.on);

    /* inputs + channels with the Factory settings, sticks centred, switches up, buttons off */
    config_t cf; cfg_factory(&cf);
    uint16_t raw[N_ADC], val[N_IN], us[16];
    for (int k = 0; k < N_ADC; k++) raw[k] = cf.cal.mid[k];
    button_t btn[N_BTN]; memset(btn, 0, sizeof btn);
    inputs_compute(raw, &cf.cal, 1000, 1000, btn, val);
    CHECK(val[1] == 500 && val[2] == 500 && val[3] == 500 && val[4] == 500 && val[13] == 500);
    cfg_channels(&cf, val, 0, us);
    for (int i = 0; i < 4; i++) CHECK(us[i] == 1500);
    CHECK(us[4] == 1000);     /* SW1 value 1000 -> min (as before) */
    CHECK(us[6] == 1000);     /* L1 off -> min */

    /* L1 on -> max; right stick Y at its high ADC end -> CH2 max (up = high) */
    btn[0].on = 1;
    raw[0] = cf.cal.hi[0];
    inputs_compute(raw, &cf.cal, 1000, 1000, btn, val);
    cfg_channels(&cf, val, 0, us);
    CHECK(us[6] == 2000 && us[1] == 2000);
    cf.ch[1].flags = 1;       /* reverse */
    cfg_channels(&cf, val, 0, us);
    CHECK(us[1] == 1000);

    /* 1 us ranges: 988-2012, 885-2115; linear, rounded */
    uint16_t v2[N_IN]; memset(v2, 0, sizeof v2);
    cf.ch[0].input = 1; cf.ch[0].flags = 0; cf.ch[0].min = 988; cf.ch[0].max = 2012;
    v2[1] = 500; cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 1500);
    v2[1] = 0;   cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 2012);
    v2[1] = 1000; cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 988);
    v2[1] = 250; cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 988 + 768);     /* 1024 * 750 / 1000 = 768 */
    cf.ch[0].min = 885; cf.ch[0].max = 2115;
    v2[1] = 0; cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 2115);
    v2[1] = 1000; cfg_channels(&cf, v2, 0, us); CHECK(us[0] == 885);

    /* unassigned and dead ids -> unassigned value; multi-position id 23 */
    cf.ch[5].input = 0; cf.ch[5].unassigned = 1500;
    cf.ch[6].input = 19; cf.ch[6].unassigned = 1234;
    cf.ch[7].input = IN_MULTIPOS; cf.ch[7].unassigned = 1500;
    cfg_channels(&cf, v2, 1425, us);
    CHECK(us[5] == 1500 && us[6] == 1234 && us[7] == 1425);
    cfg_channels(&cf, v2, 0, us);
    CHECK(us[7] == 1500);     /* no members: unassigned value */

    /* multi-position: members L1, R1, RTH -> positions 1, 2, 3 */
    button_t mb[N_BTN]; memset(mb, 0, sizeof mb);
    int8_t sel = -1;
    uint8_t members = (1 << 0) | (1 << 2) | (1 << 4);
    CHECK(multipos_tick(mb, members, &sel) == 1165 && sel == 0 && mb[0].on && !mb[2].on && !mb[4].on);
    mb[2].down = 1;
    CHECK(multipos_tick(mb, members, &sel) == 1295 && sel == 2 && !mb[0].on && mb[2].on);
    mb[2].down = 0; mb[4].down = 1;
    CHECK(multipos_tick(mb, members, &sel) == 1425 && sel == 4 && mb[4].on && !mb[2].on);
    mb[4].down = 0; mb[1].down = 1; mb[1].on = 1;     /* L2 is not a member: ignored, keeps its own state */
    CHECK(multipos_tick(mb, members, &sel) == 1425 && sel == 4 && mb[1].on);
    CHECK(multipos_tick(mb, 0, &sel) == 0 && sel == -1);
    members = 0x1F; sel = -1; memset(mb, 0, sizeof mb);
    multipos_tick(mb, members, &sel);
    mb[4].down = 1;
    CHECK(multipos_tick(mb, members, &sel) == 1685);   /* 5th of 5 */

    /* button events for the click */
    button_t e = { .latching = 1 };
    for (int i = 0; i < 3; i++) button_tick(&e, 1);
    CHECK(e.down);
    button_tick(&e, 1); CHECK(!e.down);
    button_tick(&e, 0); CHECK(e.toggled && e.on);
    button_tick(&e, 0); CHECK(!e.toggled);

    printf("test_inputs: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    return fails != 0;
}
