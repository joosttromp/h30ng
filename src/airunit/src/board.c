#include "board.h"
#include "at32.h"
#include "command.h"
// Skydroid's bootloader starts us from 0x08010000 with its clock, interrupts and peripherals as they were. So everything is set up again here.
// This firmware uses no interrupts at all: one loop, the DMA does the transport. Any fault = restart.
int main(void);
extern uint32_t _sidata, _sdata, _edata, _sbss, _ebss, _stack;
void __attribute__((noreturn)) restart(void) { __asm volatile("dsb"); R32(0xE000ED0C) = 0x05FA0004; __asm volatile("dsb"); for (;;) ; }
static void __attribute__((noreturn)) fault(void) { restart(); }
void __attribute__((noreturn, used)) start(void) {
    __asm volatile("cpsid i");
    R32(0xE000E010) = 0;                                     // SysTick off
    for (int i = 0; i < 4; i++) { R32(0xE000E180 + 4 * i) = ~0u; R32(0xE000E280 + 4 * i) = ~0u; }   // all interrupts off, nothing pending
    R32(0xE000ED08) = 0x08010000;                            // our own vectors
    R32(0xE000ED88) |= 0xF00000;                             // FPU on, the compiler may use it
    __asm volatile("dsb\n isb");
    for (uint32_t *s = &_sidata, *d = &_sdata; d < &_edata; ) *d++ = *s++;
    for (uint32_t *d = &_sbss; d < &_ebss; ) *d++ = 0;
    main(); restart();
}
__attribute__((section(".vectors"), used)) const void *const vectors[16] = { &_stack, start, fault, fault, fault, fault, fault, 0, 0, 0, 0, fault, fault, 0, fault, fault };
__attribute__((section(".id"), used)) const char image_id[32] = "H30NG AIR UNIT|" VERSION;      // at 0x40: how H30NG knows the image

static bool wait_bit(volatile uint32_t *r, uint32_t mask, uint32_t want) { for (uint32_t i = 0; i < 400000; i++) if ((*r & mask) == want) return true; return false; }
static void clocks(void) {
    CRM_CTRL |= 1; wait_bit(&CRM_CTRL, 2, 2);                // first back to the internal clock
    CRM_CFG &= ~3u; wait_bit(&CRM_CFG, 0xC, 0);
    CRM_CTRL &= 0xFEF2FFFFu; CRM_CFG = 0; CRM_MISC1 = 0; CRM_CLKINT = 0x9F0000;
    CRM_CTRL |= 1u << 16; bool crystal = wait_bit(&CRM_CTRL, 1u << 17, 1u << 17);
    // 8 MHz / 2 x 50 = 200 MHz; the two peripheral buses at 100 MHz. Crystal dead: the internal 8 MHz, serial ports then still work
    CRM_CFG = 1u << 31 | 3u << 29 | 1u << 18 | (crystal ? 3u << 16 : 0) | 4u << 11 | 4u << 8;
    CRM_CTRL |= 1u << 24; wait_bit(&CRM_CTRL, 1u << 25, 1u << 25);
    CRM_MISC3 |= 0x30; CRM_CFG |= 2; wait_bit(&CRM_CFG, 0xC, 8); CRM_MISC3 &= ~0x30u;      // step by step to the high speed
    CRM_CFG = (CRM_CFG & ~(7u << 24)) | 4u << 24; CRM_MISC1 = (CRM_MISC1 & 0x0FFEFFFFu) | 9u << 28;   // clock output: 200 / 4 = 50 MHz, for the network chip
}
void pin(uint32_t g, int n, int mode) { volatile uint32_t *r = &R32(g + (n > 7 ? 4 : 0)); int s = (n & 7) * 4; *r = (*r & ~(15u << s)) | (uint32_t)mode << s; }
void board_init(void) {
    clocks();
    const uint32_t ahb = 1u << 0 | 1u << 1 | 7u << 14;       // DMA1, DMA2, network
    const uint32_t apb2 = 1u << 0 | 7u << 2 | 1u << 14 | 3u << 24;   // pin functions, ports A B C, USART1, USART6, UART7
    const uint32_t apb1 = 1u << 4 | 3u << 19;                // TMR6, UART4, UART5
    CRM_AHBEN |= ahb; CRM_APB2EN |= apb2; CRM_APB1EN |= apb1;
    for (int c = 1; c <= 7; c++) DMA_CTRL(DMA1, c) = DMA_CTRL(DMA2, c) = 0;
    CRM_APB2RST = 1u << 14 | 3u << 24; CRM_APB1RST = apb1; CRM_AHBRST = 1u << 14;    // serial ports, timer, network as after power-on
    __asm volatile("dsb"); CRM_APB2RST = 0; CRM_APB1RST = 0; CRM_AHBRST = 0;
    IOMUX_REMAP7 = (IOMUX_REMAP7 & ~(7u << 16)) | 2u << 16;  // debug port: two wires only, PB3 and PB4 are free for UART7
    IOMUX_REMAP8 = (IOMUX_REMAP8 & ~(15u << 24 | 1u << 18)) | 1u << 24 | 1u << 18;   // UART7 on PB3/PB4, network chip by RMII
    TMR6_DIV = 20000 - 1; TMR6_PR = 0xFFFF; TMR6_SWEV = 1; TMR6_CTRL = 1;            // counts tenths of a millisecond
    GPIO_SET(GPIOA) = 1u << 6; pin(GPIOA, 6, PIN_PULL);      // SET button, pulled up
    led(false); pin(GPIOA, 5, PIN_OUT);
}
uint32_t ms(void) {
    static uint16_t last; static uint32_t rest, t;
    uint16_t c = (uint16_t)TMR6_CVAL; rest += (uint16_t)(c - last); last = c;
    t += rest / 10; rest %= 10; return t;
}
void watchdog_start(void) { WDT_CMD = 0x5555; WDT_DIV = 2; WDT_RLD = 3000; WDT_CMD = 0xAAAA; WDT_CMD = 0xCCCC; }   // 40 kHz / 16: 1.2 s
void watchdog_feed(void) { WDT_CMD = 0xAAAA; }
void led(bool on) { if (on) GPIO_CLR(GPIOA) = 1u << 5; else GPIO_SET(GPIOA) = 1u << 5; }
bool button(void) { return !(GPIO_IN(GPIOA) >> 6 & 1); }
