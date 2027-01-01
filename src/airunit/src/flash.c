#include "flash.h"
#include "at32.h"
#define MAIN  0x0803F000u                                    // the bootloader never erases from here on
#define SPARE 0x0803E800u
#define SKY   0x0803F800u
static bool done(void) { for (uint32_t i = 0; i < 40000000 && (FLASH_STS & 1); i++) ; uint32_t s = FLASH_STS; FLASH_STS = 0x34; return !(s & 0x15); }
static bool unlock(void) { if (FLASH_CTRL & 0x80) { FLASH_UNLOCK = 0x45670123; FLASH_UNLOCK = 0xCDEF89AB; } return !(FLASH_CTRL & 0x80) && done(); }
static bool erase_at(uint32_t a) {
    bool ok = unlock(); if (ok) { FLASH_CTRL |= 2; FLASH_ADDR = a; FLASH_CTRL |= 0x40; __asm volatile("dsb"); ok = done(); FLASH_CTRL &= ~2u; }
    FLASH_CTRL |= 0x80; for (unsigned i = 0; ok && i < PAGE_SIZE; i += 4) ok = R32(a + i) == ~0u;
    return ok;
}
static bool write_at(uint32_t a, const uint32_t *w, unsigned n) {
    bool ok = unlock(); if (ok) { FLASH_CTRL |= 1; for (unsigned i = 0; ok && i < n; i++) { R32(a + 4 * i) = w[i]; ok = done() && R32(a + 4 * i) == w[i]; } FLASH_CTRL &= ~1u; }
    FLASH_CTRL |= 0x80; return ok;
}
static uint32_t page(int p) { return p ? SPARE : MAIN; }
static bool f_erase(int p) { return erase_at(page(p)); }
static bool f_write(int p, unsigned o, const uint32_t *w, unsigned n) { return write_at(page(p) + o, w, n); }
static const uint8_t *f_at(int p) { return (const uint8_t *)(uintptr_t)page(p); }
const flash_if FLASH = { f_erase, f_write, f_at };
uint32_t sky_get(int i) { return R32(SKY + 4 * i); }
bool sky_set(int i, uint32_t v) {                            // power off in the middle: page empty = the bootloader waits for an update, over the network
    if (sky_get(i) == v) return true;
    uint32_t w[SKY_WORDS]; for (int k = 0; k < SKY_WORDS; k++) w[k] = sky_get(k);
    w[i] = v; return erase_at(SKY) && write_at(SKY, w, SKY_WORDS);
}
uint32_t own_ip(void) {
    uint32_t a = sky_get(SKY_IP), first = a & 255, last = a >> 24;
    return first == 0 || first == 127 || first >= 224 || last == 0 || last == 255 ? 101u << 24 | 0x90A8C0u : a;      // nonsense: 192.168.144.101
}
void settings_start(settings_t *s) {
    *s = (settings_t){ .output = OUT_SBUS, .speed = { 4, 4 } };                  // 115200 both
    if (settings_load(&FLASH, s)) return;
    if (sky_get(0) < SPEEDS) s->speed[0] = (uint8_t)sky_get(0);
    if (sky_get(4) < SPEEDS) s->speed[1] = (uint8_t)sky_get(4);
    uint32_t o = R32(MAIN + 4); if (R32(MAIN) == 0x54554F48 && R32(MAIN + 8) == ~o && o < OUT_COUNT) s->output = (uint8_t)o;   // the test firmware's setting, same numbers
}
