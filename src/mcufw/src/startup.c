/* Vector table + reset handler. The Skydroid bootloader sets MSP from word 0 and jumps to word 1;
 * it does not set VTOR and may leave its own peripherals/IRQs enabled, so reset() cleans up first. */
#include <stdint.h>
#include "hw.h"

extern uint32_t _sidata, _sdata, _edata, _sbss, _ebss, _estack;
extern int main(void);
void usart2_irq(void);
void systick_irq(void);
void usart1_irq(void);
void frame_irq(void);

static void default_handler(void) { for (;;) { } }   /* watchdog (once started) resets us */

void reset_handler(void);

__attribute__((section(".vectors"), used))
void (*const vectors[48])(void) = {
    (void (*)(void))&_estack,
    reset_handler,
    default_handler,            /* NMI */
    default_handler,            /* HardFault */
    default_handler, default_handler, default_handler, 0, 0, 0, 0,
    default_handler,            /* SVC */
    default_handler, 0,
    default_handler,            /* PendSV */
    systick_irq,
    /* IRQ 0..31 */
    default_handler, default_handler, default_handler, default_handler,
    default_handler, default_handler, default_handler, default_handler,
    default_handler, default_handler, default_handler, default_handler,
    default_handler, default_handler, default_handler, default_handler,
    frame_irq,                  /* IRQ 16: TIM3 */
    default_handler, default_handler, default_handler,
    default_handler, default_handler, default_handler, default_handler,
    default_handler, default_handler, default_handler,
    usart1_irq,                 /* IRQ 27 */
    usart2_irq,                 /* IRQ 28 */
    default_handler, default_handler, default_handler,
};

void reset_handler(void)
{
    irq_off();
    SCB_VTOR = (uint32_t)vectors;
    SYST_CSR = 0;
    NVIC_ICER0 = 0xFFFFFFFFu;
    NVIC_ICPR0 = 0xFFFFFFFFu;

    uint32_t *s = &_sidata, *d = &_sdata;
    while (d < &_edata) *d++ = *s++;
    for (d = &_sbss; d < &_ebss; ) *d++ = 0;

    main();
    for (;;) { }
}

/* the compiler may emit calls to these */
void *memset(void *p, int c, unsigned n) { uint8_t *q = p; while (n--) *q++ = (uint8_t)c; return p; }
void *memcpy(void *d, const void *s, unsigned n) { uint8_t *q = d; const uint8_t *r = s; while (n--) *q++ = *r++; return d; }
