/* H30NG settings record (step 5): channels with 1 us ranges, buttons, beeps, calibration, multi-position buttons.
 * Stored A/B in two flash pages with seq + CRC-32. Pure C, host-tested (test/test_config.c). */
#ifndef CONFIG_H
#define CONFIG_H
#include <stdint.h>
#include "inputs.h"

#define CFG_MAGIC      0x43474E48u   /* "HNGC" little-endian */
#define CFG_FORMAT     2             /* 2: + output (192), jack speed (193, fw 0.15) and 6 reserved bytes; format 1 (192 bytes) still loads.
                                        * Firmware before 0.15 refuses a record with a speed other than 0 (400k) */
#define CFG_BODY_LEN   200
#define CFG_BODY_LEN_V1 192
#define CFG_HDR_LEN    12
#define CFG_REC_LEN    (CFG_HDR_LEN + CFG_BODY_LEN + 4)   /* 216 */

#define CFG_US_MIN     885
#define CFG_US_MAX     2115
#define IN_MULTIPOS    23            /* control id: buttons as one multi-position switch */
#define CFG_MAX_INPUT  23

#define BEEP_SWITCHES  1u
#define BEEP_BUTTONS   2u

/* where the channels go: one at a time (shared USART1) */
enum { OUT_JACK_CRSF = 0, OUT_SKY_RADIO = 1 };

enum { SPEED_400K = 0, SPEED_921K = 1, SPEED_1870K = 2 };

enum { CFG_SRC_OWN = 0, CFG_SRC_STOCK = 1, CFG_SRC_FACTORY = 2 };

typedef struct {
    uint8_t input, flags;            /* flags bit0 = reverse */
    uint16_t min, max, unassigned;
} chan_cfg_t;

typedef struct {
    chan_cfg_t ch[16];
    uint8_t latching;                /* bit i = button i (L1, L2, R1, R2, RTH) latching */
    uint8_t multipos;                /* bit i = button i is a member of the multi-position switch */
    uint8_t beep;                    /* BEEP_SWITCHES | BEEP_BUTTONS */
    uint8_t volume;                  /* 1..3 (3 = loudest) */
    uint8_t output;                  /* OUT_JACK_CRSF or OUT_SKY_RADIO */
    uint8_t speed;                   /* jack CRSF baud rate: SPEED_400K, SPEED_921K, SPEED_1870K (fw 0.15, byte 193) */
    cal_t cal;
} config_t;

uint32_t cfg_crc32(const uint8_t *p, int n);

void cfg_factory(config_t *c);                       /* AETR, 1000-2000, unassigned 1500, latching, no beeps */
int  cfg_valid(const config_t *c);
void cfg_to_body(const config_t *c, uint8_t body[CFG_BODY_LEN]);
int  cfg_from_body(config_t *c, const uint8_t body[CFG_BODY_LEN]);   /* 1 if valid; c unchanged otherwise */

/* whole record (header + body + crc) */
void cfg_to_record(const config_t *c, uint32_t seq, uint8_t rec[CFG_REC_LEN]);
int  cfg_from_record(config_t *c, uint32_t *seq, const uint8_t *rec);  /* 1 if magic/format/len/crc/body ok;
                                                                          format 1 loads with output = jack CRSF */

/* pick the newest valid record of two pages: returns 0 (none), 1 (A) or 2 (B) */
int  cfg_pick(const uint8_t *a, const uint8_t *b, config_t *c, uint32_t *seq);

/* first start, no H30NG settings yet: Factory (mode 2, AETR; the same on every unit) with this unit's calibration from the stock page
 * 0x0800EC00. The stock channel map is not taken over since fw 0.14; it stays in its own page for Skydroid's firmware. */
void cfg_first(config_t *c, const volatile uint16_t *cal_page);

/* channels in us: assigned = linear min..max (not reversed: stick up/right, button on = max, as before);
 * unassigned / dead ids (0, 7, 11, 12, 19, 22) = unassigned value; id 23 = multi-position value (0 = no members) */
void cfg_channels(const config_t *c, const uint16_t val[N_IN], uint16_t multipos_us, uint16_t us[16]);

#endif
