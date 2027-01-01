# h30_gamepadd: sticks → Android joystick (C, static), H30NG N1 (2026-11-21)

C port of `src/skymcu/h30_gamepad.py`: same device ("H30 Sticks", USB 1209:4830), 16 axes (1000–2000), 12 buttons
(CH5–16 > 1750 µs), Mode-2 AETR layout. No Python/chroot needed. Build on the Pi: `gcc -O2 -static -Wall -Werror -o h30_gamepadd h30_gamepadd.c`.

| Option | |
|---|---|
| `-r Hz` | poll rate, default 40; `-r 0` = as fast as the MCU answers (57.5 Hz measured) |
| `-l FILE` | other lock file (the app uses this) |
| `-n` | dry run (no uinput, prints frames) · `-v` print changed frames · `-s N` stats every N s |
Single instance (lock /data/local/tmp/h30_gamepadd.lock), SIGTERM = clean exit (joystick removed).
Recovers by itself after missed replies (reopens the UART every 50 misses).

In the H30NG app: "Sticks as gamepad", now and at boot; the app starts this program itself. The rest of this section is the older way with root:

On/off: `gamepad.sh` (→ /data/adb/h30ng/gamepad.sh): `status`, `on`/`off` now (off = daemon stopped, no joystick, ttyMSM1 free),
`boot-on`/`boot-off`, `rate <Hz>`. **Boot default OFF**: ground stations usually show the stick positions the
flight controller received via MAVLink; a local joystick is opt-in (and in QGC an enabled joystick would also send MAVLink
MANUAL_CONTROL next to the RC link). Boot hook `service.d_h30_gamepadd.sh` runs `gamepad.sh boot` (starts only if boot-on). Log /data/local/tmp/h30_gamepadd.log (previous boot .1).
Don't run h30tool's channel monitoring at the same time (two pollers on one UART).

## Tests (inputs disconnected, MCU running) 2026-11-21
Android classes joystick (Classes 0x101, Sources 0x01000111) · axis events arrive (floating CH11 → ABS_BRAKE) · 57.5 Hz max ·
second instance refused · MCU power off/on during run: 58 misses, recovered · SIGTERM clean · boot service starts it ·
CPU 6.5 % of one core at 40 Hz after switching the wait loop to poll() (was 21 %), RSS 256 kB.
On/off tested: runtime on/off, reboot with boot-off → no joystick. The app's switch works (2026-12-05). Real stick movement in a ground station: not verified.
