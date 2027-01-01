/* Channel map in the stock format (16 rows x [input id, min/10, centre/10, max/10, flag 0 = reversed])
 * and the stick-mode view of CH1-4 (a9). Pure C, host-tested (test/test_map.c). */
#ifndef MAP_H
#define MAP_H
#include <stdint.h>

#define MAP_LEN 80
#define MAP_MAX_INPUT 22

extern const uint8_t map_factory[MAP_LEN];  /* factory map: AETR, 1000-2000, nothing reversed (H30NG fw) */

/* 1 if every row is usable: input <= 22, min < centre < max, flag 0/1 */
int map_valid(const uint8_t m[MAP_LEN]);

/* a9 read: 2 bytes as stock ([1,0] = Mode 2, [0,1] = Mode 1, [0,0] = Mode 3, [1,1] = Mode 4);
 * returns 0 (and ff ff) when CH1-4 hold no known stick layout */
int map_stick_mode_get(const uint8_t m[MAP_LEN], uint8_t out[2]);

/* a9 set: rewrites input + reverse flag of CH1-4 as stock does; returns 0 for an unknown mode */
int map_stick_mode_set(uint8_t m[MAP_LEN], uint8_t a, uint8_t b);

/* stock flash page (0x0800E800): byte i in halfword i, magic 0xABCD at +0x100, 0x0101 at +0x102 */
#define MAP_PAGE_MAGIC_OFS 0x100
int map_from_page(const volatile uint16_t *page, uint8_t m[MAP_LEN]);   /* 1 if the magic is ok */

#endif
