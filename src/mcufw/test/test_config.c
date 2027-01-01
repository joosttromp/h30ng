/* host tests for the settings record: body/record codec, validation, A/B pick, migration from the stock pages */
#include <stdio.h>
#include <string.h>
#include "config.h"
#include "map.h"

static int fails;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

int main(void)
{
    config_t f, c, d;
    uint8_t body[CFG_BODY_LEN], rec[CFG_REC_LEN], rec2[CFG_REC_LEN];
    uint32_t seq;

    /* CRC-32 reference value ("123456789" -> CBF43926) */
    CHECK(cfg_crc32((const uint8_t *)"123456789", 9) == 0xCBF43926u);

    /* Factory: valid, AETR 1000-2000, nothing reversed, unassigned 1500, all latching, no beeps */
    cfg_factory(&f);
    CHECK(cfg_valid(&f));
    CHECK(f.ch[0].input == 3 && f.ch[1].input == 4 && f.ch[2].input == 2 && f.ch[3].input == 1);
    CHECK(f.ch[1].flags == 0 && f.ch[0].min == 1000 && f.ch[0].max == 2000 && f.ch[9].unassigned == 1500);
    CHECK(f.latching == 0x1F && f.multipos == 0 && f.beep == 0 && f.output == OUT_JACK_CRSF && f.speed == SPEED_400K);

    /* body round trip */
    f.ch[3].min = 988; f.ch[3].max = 2012; f.ch[5].flags = 1; f.multipos = 0x15; f.beep = 3; f.volume = 1; f.output = OUT_SKY_RADIO;
    cfg_to_body(&f, body);
    CHECK(body[192] == 1 && body[193] == 0 && body[199] == 0);
    memset(&c, 0, sizeof c);
    CHECK(cfg_from_body(&c, body) && !memcmp(&c, &f, sizeof c));

    /* invalid bodies are refused and leave the target untouched */
    struct { int ofs; uint8_t v; } bad[] = {
        { 0, 24 },            /* control id > 23 */
        { 1, 2 },             /* flags */
        { 2, 0x74 },          /* min 884 (0x0374) */
        { 128, 0x20 },        /* latching mask */
        { 131, 0 },           /* volume 0 */
        { 131, 4 },
        { 192, 2 },           /* output */
        { 193, 3 },           /* jack speed */
        { 194, 1 },           /* reserved must be 0 */
        { 199, 1 },
    };
    for (unsigned i = 0; i < sizeof bad / sizeof bad[0]; i++) {
        uint8_t b2[CFG_BODY_LEN];
        memcpy(b2, body, sizeof b2);
        if (bad[i].ofs == 2) { b2[2] = 0x74; b2[3] = 0x03; } else b2[bad[i].ofs] = bad[i].v;
        d = f;
        CHECK(!cfg_from_body(&d, b2) && !memcmp(&d, &f, sizeof d));
    }
    d = f; d.speed = SPEED_1870K; cfg_to_body(&d, body); CHECK(body[193] == 2 && cfg_from_body(&c, body) && c.speed == SPEED_1870K);
    cfg_to_body(&f, body);
    d = f; d.ch[0].min = 2000; d.ch[0].max = 2000; CHECK(!cfg_valid(&d));     /* min == max */
    d = f; d.ch[0].max = 2116; CHECK(!cfg_valid(&d));
    d = f; d.ch[0].unassigned = 880; CHECK(!cfg_valid(&d));
    d = f; d.cal.mid[3] = d.cal.hi[3]; CHECK(!cfg_valid(&d));                 /* calibration order */
    d = f; d.ch[0].min = 885; d.ch[0].max = 2115; CHECK(cfg_valid(&d));
    d = f; d.ch[0].input = IN_MULTIPOS; CHECK(cfg_valid(&d));

    /* record: magic, CRC, A/B pick by sequence (with wrap), corruption falls back to the other copy */
    cfg_to_record(&f, 7, rec);
    CHECK(rec[0] == 'H' && rec[1] == 'N' && rec[2] == 'G' && rec[3] == 'C');
    CHECK(cfg_from_record(&c, &seq, rec) && seq == 7 && !memcmp(&c, &f, sizeof c));
    d = f; d.ch[0].min = 1100;
    cfg_to_record(&d, 8, rec2);
    uint8_t erased[CFG_REC_LEN]; memset(erased, 0xFF, sizeof erased);
    CHECK(cfg_pick(rec, rec2, &c, &seq) == 2 && seq == 8 && c.ch[0].min == 1100);
    CHECK(cfg_pick(rec2, rec, &c, &seq) == 1 && seq == 8);
    CHECK(cfg_pick(rec, erased, &c, &seq) == 1 && seq == 7);
    CHECK(cfg_pick(erased, erased, &c, &seq) == 0);
    rec2[50] ^= 1;                                   /* torn/corrupt newer copy -> older one */
    CHECK(cfg_pick(rec, rec2, &c, &seq) == 1 && seq == 7 && c.ch[0].min == 1000);
    cfg_to_record(&f, 0xFFFFFFFFu, rec); cfg_to_record(&d, 0, rec2);          /* seq wrap: 0 is newer */
    CHECK(cfg_pick(rec, rec2, &c, &seq) == 2 && seq == 0);

    /* format 1 record (192-byte body, no output byte) still loads, output = jack CRSF; wrong len/format refused */
    {
        config_t v = f; v.output = OUT_JACK_CRSF;
        uint8_t r1[12 + CFG_BODY_LEN_V1 + 4];
        cfg_to_record(&v, 5, rec);
        memcpy(r1, rec, 12 + CFG_BODY_LEN_V1);
        r1[4] = 1; r1[5] = 0; r1[6] = CFG_BODY_LEN_V1; r1[7] = 0;
        uint32_t c1 = cfg_crc32(r1, 12 + CFG_BODY_LEN_V1);
        for (int i = 0; i < 4; i++) r1[12 + CFG_BODY_LEN_V1 + i] = (uint8_t)(c1 >> (8 * i));
        memset(&c, 0xAA, sizeof c);
        CHECK(cfg_from_record(&c, &seq, r1) && seq == 5 && c.output == OUT_JACK_CRSF && c.ch[3].min == 988 && c.beep == 3);
        r1[4] = 2;                                   /* format 2 with a 192-byte length: refused */
        CHECK(!cfg_from_record(&c, &seq, r1));
        cfg_to_record(&f, 9, rec);                   /* format 2 newer than format 1 copy */
        r1[4] = 1;
        CHECK(cfg_pick(r1, rec, &c, &seq) == 2 && seq == 9 && c.output == OUT_SKY_RADIO);
        CHECK(rec[4] == 2 && rec[6] == 200);
    }

    /* first start: Factory with the calibration of the stock page */
    uint16_t cal_page[512]; memset(cal_page, 0xFF, sizeof cal_page);
    for (int k = 0; k < N_ADC; k++) { cal_page[k] = 3700; cal_page[10 + k] = 2000; cal_page[20 + k] = 300; }
    cal_page[20 + 4] = 2500;                                            /* broken axis 4: keeps the default */
    cal_page[0x80] = 0xABCD; cal_page[0x81] = 0x0202;
    c.latching = 0; c.ch[0].input = 9;
    cfg_first(&c, cal_page);
    CHECK(cfg_valid(&c));
    CHECK(c.ch[0].input == 3 && c.ch[1].input == 4 && c.ch[2].input == 2 && c.ch[3].input == 1);   /* mode 2, AETR */
    CHECK(c.ch[0].min == 1000 && c.ch[0].max == 2000 && c.ch[15].flags == 0 && c.latching == 0x1F);
    CHECK(c.cal.hi[0] == 3700 && c.cal.mid[0] == 2000 && c.cal.lo[0] == 300);
    cal_t def; cal_default(&def);
    CHECK(c.cal.lo[4] == def.lo[4] && c.cal.mid[4] == def.mid[4]);

    printf("test_config: %s (%d failures)\n", fails ? "FAIL" : "ok", fails);
    return fails != 0;
}
