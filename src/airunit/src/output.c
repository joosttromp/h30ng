#include "output.h"
#include "uart.h"
#include "board.h"
#include "at32.h"
#include "bridge.h"
enum { CRSF_BAUD = 420000, SBUS_BAUD = 100000 };
const uint32_t SPEED[SPEEDS] = { 4800, 9600, 38400, 57600, 115200, 128000, 230400, 256000, 460800, 921600 };     // numbering of Skydroid's commands
static uint8_t now_out;
bool nc_in_use(void) { return now_out == OUT_CRSF_NC; }
bool serial1_taken(const settings_t *s) { return now_out == OUT_CRSF_S1 || s->output == OUT_CRSF_S1; }
void serial_open(const settings_t *s, int n) {
    if (n == 1 && now_out == OUT_CRSF_S1) return;            // the speed counts again when CRSF leaves the port
    uart_open(n ? P_SERIAL1 : P_SERIAL0, SPEED[s->speed[n] < SPEEDS ? s->speed[n] : 4], F_8N1); bridge_flush(n);
}
static void fc_port(bool crsf) {                             // UART4: SBUS plug (through the inverter) or NC plug
    if (crsf) GPIO_SET(GPIOC) = 1u << 11;
    pin(GPIOC, 11, crsf ? PIN_PULL : PIN_FLOAT);             // receive, pulled up: an open plug gives no noise
    uart_open(P_FC, crsf ? CRSF_BAUD : SBUS_BAUD, crsf ? F_8N1 : F_SBUS); bridge_flush(2); pin(GPIOC, 10, PIN_AF);
}
static void change(const settings_t *s, uint8_t to) {
    uint8_t old = now_out; now_out = to; if ((old == OUT_CRSF_NC) != (to == OUT_CRSF_NC)) fc_port(to == OUT_CRSF_NC);
    if (to == OUT_CRSF_S1) { uart_open(P_SERIAL1, CRSF_BAUD, F_8N1); bridge_flush(1); } else if (old == OUT_CRSF_S1) serial_open(s, 1);
}
void output_start(const settings_t *s) {
    GPIO_SET(GPIOA) = 1u << 10; GPIO_SET(GPIOB) = 1u << 3; GPIO_SET(GPIOC) = 1u << 7;      // receive lines pulled up
    GPIO_SET(GPIOA) = 1u << 9; GPIO_SET(GPIOB) = 1u << 4; GPIO_SET(GPIOC) = 3u << 10;
    now_out = OUT_SBUS; fc_port(false); serial_open(s, 0); serial_open(s, 1); uart_open(P_STICKS, 115200, F_8N1); uart_open(P_RADIO, 115200, F_8N1);
    if (s->output != OUT_SBUS) change(s, s->output);
    pin(GPIOB, 3, PIN_PULL); pin(GPIOB, 4, PIN_AF); pin(GPIOA, 10, PIN_PULL); pin(GPIOA, 9, PIN_AF);      // serial 0: UART7, serial 1: USART1
    pin(GPIOC, 7, PIN_PULL);  // sticks: USART6, receive only (never drive that line)
    pin(GPIOC, 12, PIN_AF);                                  // radio commands: UART5
}
void output_poll(const settings_t *s, sticks_t *st, const link_t *l, uint32_t now) {
    if (s->output != now_out) { if (uart_idle(P_FC) && (uart_idle(P_SERIAL1) || !(serial1_taken(s)))) change(s, s->output); return; }
    int p = now_out == OUT_CRSF_S1 ? P_SERIAL1 : P_FC; if (!uart_idle(p)) return;
    uint8_t f[CRSF_LEN]; unsigned n = sticks_send(st, now_out, now, f); if (n) { uart_send(p, f, n); return; }
    static uint32_t told; if (now_out == OUT_SBUS || !st->have || now - told < 30) return;       // link quality between the stick frames. So often because ArduPilot only sends its fast telemetry above 120 frames a second
    if (now - st->at >= FRAME_LOST_MS) return;               // no sticks: silence at once, so that nothing looks like a living link
    unsigned q = sticks_quality(st, now);
    told = now; n = l->known ? crsf_link(l->rssi[0], l->rssi[1], q, l->snr, l->best, f) : crsf_link(0, 0, q, 0, 0, f); uart_send(p, f, n);
}
