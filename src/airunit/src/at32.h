// AT32F407 registers used here; names as in the chip's reference manual
#ifndef AT32_H
#define AT32_H
#include <stdint.h>
#define R32(a) (*(volatile uint32_t *)(uintptr_t)(a))
#define CRM_CTRL    R32(0x40021000)
#define CRM_CFG     R32(0x40021004)
#define CRM_CLKINT  R32(0x40021008)
#define CRM_APB2RST R32(0x4002100C)
#define CRM_APB1RST R32(0x40021010)
#define CRM_AHBEN   R32(0x40021014)
#define CRM_APB2EN  R32(0x40021018)
#define CRM_APB1EN  R32(0x4002101C)
#define CRM_CTRLSTS R32(0x40021024)
#define CRM_AHBRST  R32(0x40021028)
#define CRM_MISC1   R32(0x40021030)
#define CRM_MISC3   R32(0x40021054)
#define IOMUX_REMAP7 R32(0x40010030)
#define IOMUX_REMAP8 R32(0x40010034)
#define GPIOA 0x40010800u
#define GPIOB 0x40010C00u
#define GPIOC 0x40011000u
#define GPIO_IN(g)  R32((g) + 0x08)
#define GPIO_SET(g) R32((g) + 0x10)
#define GPIO_CLR(g) R32((g) + 0x14)
enum { PIN_FLOAT = 4, PIN_PULL = 8, PIN_OUT = 2, PIN_AF = 9 };      // 9 = alternate, push-pull, strong
#define TMR6_CTRL R32(0x40001000)
#define TMR6_SWEV R32(0x40001014)
#define TMR6_CVAL R32(0x40001024)
#define TMR6_DIV  R32(0x40001028)
#define TMR6_PR   R32(0x4000102C)
#define WDT_CMD R32(0x40003000)
#define WDT_DIV R32(0x40003004)
#define WDT_RLD R32(0x40003008)
#define USART1 0x40013800u
#define UART4  0x40004C00u
#define UART5  0x40005000u
#define USART6 0x40016000u
#define UART7  0x40016400u
#define U_STS(u)   R32((u) + 0x00)
#define U_DT(u)    ((u) + 0x04)
#define U_BAUD(u)  R32((u) + 0x08)
#define U_CTRL1(u) R32((u) + 0x0C)
#define U_CTRL2(u) R32((u) + 0x10)
#define U_CTRL3(u) R32((u) + 0x14)
#define DMA1 0x40020000u
#define DMA2 0x40020400u
#define DMA_CLR(d)     R32((d) + 0x04)
#define DMA_CTRL(d, c) R32((d) + 0x08 + 20 * ((c) - 1))              // c = 1..7
#define DMA_CNT(d, c)  R32((d) + 0x0C + 20 * ((c) - 1))
#define DMA_PADR(d, c) R32((d) + 0x10 + 20 * ((c) - 1))
#define DMA_MADR(d, c) R32((d) + 0x14 + 20 * ((c) - 1))
#define DMA_SRC(d, c)  R32((d) + ((c) < 5 ? 0xA0 : 0xA4))
#define FLASH_UNLOCK R32(0x40022004)
#define FLASH_STS    R32(0x4002200C)
#define FLASH_CTRL   R32(0x40022010)
#define FLASH_ADDR   R32(0x40022014)
#define EMAC_CTRL    R32(0x40028000)
#define EMAC_FRMF    R32(0x40028004)
#define EMAC_MIIADDR R32(0x40028010)
#define EMAC_MIIDT   R32(0x40028014)
#define EMAC_A0H     R32(0x40028040)
#define EMAC_A0L     R32(0x40028044)
#define EDMA_BM  R32(0x40029000)
#define EDMA_TPD R32(0x40029004)
#define EDMA_RPD R32(0x40029008)
#define EDMA_RDL R32(0x4002900C)
#define EDMA_TDL R32(0x40029010)
#define EDMA_STS R32(0x40029014)
#define EDMA_OPM R32(0x40029018)
#define CHIP_RAM_224K ((R32(0x1FFFF810) & 0xFF) == 0xFE)     // memory option of the chip; Skydroid's firmware needs it too, so it is normally set
#define CHIP_UID ((const volatile uint32_t *)0x1FFFF7E8)
#endif
