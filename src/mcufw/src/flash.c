#include "flash.h"
#include "hw.h"

static int page_allowed(uint32_t page)
{
    return page == BOOTFLAG_PAGE || page == CFG_PAGE_A || page == CFG_PAGE_B;
}

static uint32_t wait_ready(void)
{
    while (FMC_STAT & FMC_STAT_BUSY) { }
    uint32_t st = FMC_STAT;
    FMC_STAT = FMC_STAT_ENDF | FMC_STAT_PGERR | FMC_STAT_WPERR;
    return st & (FMC_STAT_PGERR | FMC_STAT_WPERR);
}

int flash_write_page(uint32_t page, const uint16_t *ofs, const uint16_t *val, int n)
{
    if (!page_allowed(page)) return 0;
    for (int i = 0; i < n; i++) if (ofs[i] >= 0x400 || (ofs[i] & 1)) return 0;

    uint32_t err = 0;
    if (FMC_CTL & FMC_CTL_LK) { FMC_KEY = FMC_KEY1; FMC_KEY = FMC_KEY2; }
    wait_ready();
    FMC_CTL |= FMC_CTL_PER;
    FMC_ADDR = page;
    FMC_CTL |= FMC_CTL_START;
    err |= wait_ready();
    FMC_CTL &= ~FMC_CTL_PER;
    FMC_CTL |= FMC_CTL_PG;
    for (int i = 0; i < n && !err; i++) {
        *(volatile uint16_t *)(page + ofs[i]) = val[i];
        err |= wait_ready();
    }
    FMC_CTL &= ~FMC_CTL_PG;
    FMC_CTL |= FMC_CTL_LK;
    if (err) return 0;
    for (int i = 0; i < n; i++) if (*(volatile uint16_t *)(page + ofs[i]) != val[i]) return 0;
    return 1;
}
