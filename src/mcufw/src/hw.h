/* H30NG SKY MCU firmware - register definitions for the GD32F130C8T6 (Cortex-M3).
 * Only the registers this firmware uses. Layout follows the GD32F1x0 user manual
 * (STM32F0-style peripheral layout). Own code, written from the datasheet/manual. */
#ifndef HW_H
#define HW_H
#include <stdint.h>

#define REG(a) (*(volatile uint32_t *)(a))

/* ---- clocks (RCU) ---- */
#define RCU_BASE      0x40021000u
#define RCU_CTL       REG(RCU_BASE + 0x00)
#define RCU_CFG0      REG(RCU_BASE + 0x04)
#define RCU_APB2RST   REG(RCU_BASE + 0x0C)
#define RCU_APB1RST   REG(RCU_BASE + 0x10)
#define RCU_AHBEN     REG(RCU_BASE + 0x14)
#define RCU_APB2EN    REG(RCU_BASE + 0x18)
#define RCU_APB1EN    REG(RCU_BASE + 0x1C)
#define RCU_RSTSCK    REG(RCU_BASE + 0x24)
#define RCU_CTL1      REG(RCU_BASE + 0x34)   /* bit0 IRC28MEN, bit1 IRC28MSTB (ADC clock) */
#define RCU_APB2_ADC  (1u << 9)
#define RCU_CTL_PLLEN   (1u << 24)
#define RCU_CTL_PLLSTB  (1u << 25)
#define RCU_CFG0_SCS_MASK  3u
#define RCU_CFG0_SCSS_MASK (3u << 2)
#define RCU_CFG0_PLLMF_MASK ((0xFu << 18) | (1u << 27))
#define RCU_CFG0_PLLSEL (1u << 16)
#define RCU_AHBEN_PA  (1u << 17)
#define RCU_AHBEN_PB  (1u << 18)
#define RCU_AHBEN_PC  (1u << 19)
#define RCU_AHBEN_PF  (1u << 22)
#define RCU_APB1_TIM3   (1u << 1)
#define RCU_APB1_USART2 (1u << 17)   /* the USART at 0x40004400 (GD name USART1) */
#define RCU_APB2_TIM15  (1u << 16)
#define RCU_APB2_TIM1   (1u << 11)
#define RCU_APB2_USART1 (1u << 14)   /* the USART at 0x40013800 (GD name USART0) */

/* ---- flash controller (FMC) ---- */
#define FMC_BASE      0x40022000u
#define FMC_WS        REG(FMC_BASE + 0x00)
#define FMC_KEY       REG(FMC_BASE + 0x04)
#define FMC_STAT      REG(FMC_BASE + 0x0C)
#define FMC_CTL       REG(FMC_BASE + 0x10)
#define FMC_ADDR      REG(FMC_BASE + 0x14)
#define FMC_KEY1      0x45670123u
#define FMC_KEY2      0xCDEF89ABu
#define FMC_STAT_BUSY  (1u << 0)
#define FMC_STAT_PGERR (1u << 2)
#define FMC_STAT_WPERR (1u << 4)
#define FMC_STAT_ENDF  (1u << 5)
#define FMC_CTL_PG    (1u << 0)
#define FMC_CTL_PER   (1u << 1)
#define FMC_CTL_START (1u << 6)
#define FMC_CTL_LK    (1u << 7)

/* ---- GPIO ---- */
#define GPIOA_BASE    0x48000000u
#define GPIOB_BASE    0x48000400u
#define GPIOC_BASE    0x48000800u
#define GPIOF_BASE    0x48001400u
#define GPIO_CTL(p)   REG((p) + 0x00)   /* mode: 0 in, 1 out, 2 AF, 3 analog */
#define GPIO_OMODE(p) REG((p) + 0x04)
#define GPIO_OSPD(p)  REG((p) + 0x08)
#define GPIO_PUD(p)   REG((p) + 0x0C)   /* 1 pull-up, 2 pull-down */
#define GPIO_ISTAT(p) REG((p) + 0x10)
#define GPIO_OCTL(p)  REG((p) + 0x14)
#define GPIO_BOP(p)   REG((p) + 0x18)   /* low half set, high half reset */
#define GPIO_AFSEL0(p) REG((p) + 0x20)
#define GPIO_AFSEL1(p) REG((p) + 0x24)
#define GPIO_BC(p)    REG((p) + 0x28)   /* reset */

/* ---- USART (0x40004400 = SoC link RX) ---- */
#define USART2_BASE   0x40004400u
#define USART_CTL0(u) REG((u) + 0x00)
#define USART_CTL1(u) REG((u) + 0x04)
#define USART_CTL2(u) REG((u) + 0x08)
#define USART_BAUD(u) REG((u) + 0x0C)
#define USART_STAT(u) REG((u) + 0x1C)
#define USART_INTC(u) REG((u) + 0x20)
#define USART_RDATA(u) REG((u) + 0x24)
#define USART_TDATA(u) REG((u) + 0x28)
#define USART1_BASE   0x40013800u     /* CRSF out: TX swapped onto PB7 (the jack) */
#define USART_CTL0_UEN   (1u << 0)
#define USART_CTL0_TEN   (1u << 3)
#define USART_CTL0_TCIE  (1u << 6)
#define USART_CTL0_TBEIE (1u << 7)
#define USART_STAT_TC    (1u << 6)
#define USART_STAT_TBE   (1u << 7)
#define USART_CTL0_REN   (1u << 2)
#define USART_CTL0_RBNEIE (1u << 5)
#define USART_CTL1_STRP  (1u << 15)   /* swap TX/RX pins */
#define USART_CTL1_RINV  (1u << 16)   /* RX pin inverted (idle low) */
#define USART_CTL1_TINV  (1u << 17)   /* TX pin inverted */
#define USART_STAT_ORERR (1u << 3)
#define USART_STAT_RBNE  (1u << 5)
#define USART_STAT_FERR  (1u << 1)
#define USART_STAT_NERR  (1u << 2)
#define USART_STAT_BSY   (1u << 16)  /* receive in progress */
#define USART_INTC_CLRALL 0x00121B5Fu

/* ---- TIM15 (free-running timebase for the PB15 bit-banged replies) ---- */
#define TIM15_BASE    0x40014000u
#define TIM_CTL0(t)   REG((t) + 0x00)
#define TIM_CNT(t)    REG((t) + 0x24)
#define TIM_PSC(t)    REG((t) + 0x28)
#define TIM_CAR(t)    REG((t) + 0x2C)
#define TIM_SWEVG(t)  REG((t) + 0x14)
#define TIM_CHCTL1(t) REG((t) + 0x1C)   /* CH2/CH3 control (STM32 CCMR2: CH3 bits 7:0, CH4 bits 15:8) */
#define TIM_CHCTL2(t) REG((t) + 0x20)   /* channel enables (CCER) */
#define TIM_CH3CV_CH4(t) REG((t) + 0x40) /* CH4 compare value (CCR4) */
#define TIM_CCHP(t)   REG((t) + 0x44)   /* break / main output enable (BDTR) */
#define TIM1_BASE     0x40012C00u
#define TIM3_BASE     0x40000400u     /* frame timer, 1 MHz */
#define TIM_INTEN(t)  REG((t) + 0x0C)   /* interrupt enable (bit 0 = update) */
#define TIM_INTF(t)   REG((t) + 0x10)   /* interrupt flags */

/* ---- ADC (single conversions, software start by re-setting ADCON, as stock) ---- */
#define ADC_BASE      0x40012400u
#define ADC_STAT      REG(ADC_BASE + 0x00)
#define ADC_CTL0      REG(ADC_BASE + 0x04)
#define ADC_CTL1      REG(ADC_BASE + 0x08)
#define ADC_SAMPT0    REG(ADC_BASE + 0x0C)
#define ADC_SAMPT1    REG(ADC_BASE + 0x10)
#define ADC_RSQ0      REG(ADC_BASE + 0x2C)
#define ADC_RSQ2      REG(ADC_BASE + 0x34)
#define ADC_RDATA     REG(ADC_BASE + 0x4C)
#define ADC_STAT_EOC  (1u << 1)
#define ADC_CTL1_ADCON  (1u << 0)
#define ADC_CTL1_CLB    (1u << 2)
#define ADC_CTL1_RSTCLB (1u << 3)
#define ADC_CTL1_ETERC  (1u << 20)

/* ---- free watchdog (FWDGT) ---- */
#define FWDGT_BASE    0x40003000u
#define FWDGT_CTL     REG(FWDGT_BASE + 0x00)
#define FWDGT_PSC     REG(FWDGT_BASE + 0x04)
#define FWDGT_RLD     REG(FWDGT_BASE + 0x08)
#define FWDGT_STAT    REG(FWDGT_BASE + 0x0C)

/* ---- Cortex-M core ---- */
#define SCB_VTOR      REG(0xE000ED08u)
#define SCB_AIRCR     REG(0xE000ED0Cu)
#define SYST_CSR      REG(0xE000E010u)
#define SYST_RVR      REG(0xE000E014u)
#define SYST_CVR      REG(0xE000E018u)
#define NVIC_ISER0    REG(0xE000E100u)
#define NVIC_ICER0    REG(0xE000E180u)
#define NVIC_ICPR0    REG(0xE000E280u)

#define IRQ_TIM3      16
#define IRQ_USART1    27
#define IRQ_USART2    28

#define SYSCLK_HZ     48000000u
#define APP_BASE      0x08002000u
#define UID_BASE      0x1FFFF7ACu     /* 96-bit unique ID */
#define BOOTFLAG_PAGE 0x08001C00u     /* Skydroid bootloader flag page (0x0103, 0xABCD = stay in bootloader) */

static inline void irq_off(void) { __asm volatile ("cpsid i" ::: "memory"); }
static inline void irq_on(void)  { __asm volatile ("cpsie i" ::: "memory"); }

#endif
