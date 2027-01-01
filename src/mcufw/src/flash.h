/* Flash writes. Only pages on the allow-list below can be erased; everything else is refused. */
#ifndef FLASH_H
#define FLASH_H
#include <stdint.h>

#define CFG_PAGE_A 0x0800CC00u      /* H30NG settings record, copy A */
#define CFG_PAGE_B 0x0800D000u      /* H30NG settings record, copy B */

/* erase one allowed page and program n halfwords at page offsets ofs[i]; returns 1 when read back equal */
int flash_write_page(uint32_t page, const uint16_t *ofs, const uint16_t *val, int n);

#endif
