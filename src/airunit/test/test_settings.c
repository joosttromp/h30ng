#include "settings.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static _Alignas(4) uint8_t mem[2][PAGE_SIZE]; static long left = -1; static long steps;      // left: flash steps until the power goes, -1 = never
static int fails; static void check(int ok, const char *n) { if (!ok) { if (fails < 10) printf("FAIL %s\n", n); fails++; } }
static bool power(void) { steps++; if (left < 0) return true; if (!left) return false; left--; return true; }
static bool er(int p) { if (left == 0) return false; if (!power()) return false; if (left == 0) { for (int i = 0; i < PAGE_SIZE; i++) if (rand() & 1) mem[p][i] |= (uint8_t)rand(); return false; } memset(mem[p], 0xFF, PAGE_SIZE); return true; }   // cut during erasing: half erased
static bool wr(int p, unsigned o, const uint32_t *w, unsigned n) { for (unsigned i = 0; i < n; i++) { uint32_t c; memcpy(&c, mem[p] + o + 4 * i, 4); check(c == ~0u, "writes only on erased flash"); if (!power()) return false; uint32_t v = w[i]; if (left == 0) v |= (uint32_t)rand(); memcpy(mem[p] + o + 4 * i, &v, 4); if (left == 0) return false; } return true; }   // cut during a word: half written
static const uint8_t *at(int p) { return mem[p]; }
static const flash_if F = { er, wr, at };
int main(void) {
    settings_t a = {0}, b; srand(2);
    for (int p = 0; p < 2; p++) for (int i = 0; i < PAGE_SIZE; i++) mem[p][i] = 0xFF;
    check(!settings_load(&F, &b), "empty flash: nothing"); for (int p = 0; p < 2; p++) for (int i = 0; i < PAGE_SIZE; i++) mem[p][i] = (uint8_t)rand(); check(!settings_load(&F, &b), "random flash: nothing");
    a.speed[0] = 4; check(settings_save(&F, &a) && settings_load(&F, &b) && !memcmp(&a, &b, sizeof a), "save over foreign content");
    steps = 0; check(settings_save(&F, &a) && !steps, "nothing changed: no writing");
    long cuts = 0, neu = 0;
    for (int k = 0; k < 400000; k++) {
        settings_t old = a; a.output = (uint8_t)(rand() % 3); a.speed[1] = (uint8_t)rand(); a.goal[rand() % 16] = (char)rand();
        left = rand() % 3 ? rand() % 60 : -1; bool r = settings_save(&F, &a); bool cut = left == 0; left = -1; cuts += cut;
        check(settings_load(&F, &b), "always settings after a power cut"); bool isnew = !memcmp(&b, &a, sizeof a);
        check(isnew || !memcmp(&b, &old, sizeof a), "old or new, never something else"); if (!cut) check(r && isnew, "saved"); if (r) check(isnew, "said saved, is saved");
        neu += isnew; a = b;
    }
    printf("400000 changes, %ld power cuts, %ld new settings kept\n", cuts, neu); puts(fails ? "test_settings: FAILED" : "test_settings: ok"); return fails != 0;
}
