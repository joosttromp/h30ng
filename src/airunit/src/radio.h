// The radio module: commands over its serial port, pairing, signal
#ifndef RADIO_H
#define RADIO_H
#include "settings.h"
enum { Q_ADDRESS, Q_SET_ADDRESS, Q_RESTART };
typedef struct { bool known; uint32_t at; uint8_t rssi[2]; int8_t snr; uint8_t best; } link_t;     // what the air unit receives: -dBm per antenna
void radio_start(settings_t *s);
/** Every pass. [armed]: no new pairing. */
void radio_poll(uint32_t now, bool armed);
/** A question from the network; its answer comes as command_answer. false = busy. */
bool radio_ask(int what, const char *arg);
/** New pairing key from the H30, 16 digits. true = accepted (also when it is offered again). */
bool radio_new_key(const uint8_t *k, unsigned n);
bool radio_pairing(void);
/** Signal of the last three seconds, or known = false. */
link_t radio_link(uint32_t now);
#endif
