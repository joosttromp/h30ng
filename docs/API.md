# HTTP API

The API reads and operates H30NG from a computer or script, for example for tests or for integration with a ground station. `GET /api/v1` returns the complete list of functions of the installed version.

## Activation

**Network > API** has three modes:

| Mode | Access |
|---|---|
| Off (default) | none |
| USB only | the API listens on 127.0.0.1; the computer connects through ADB |
| USB and network | additionally Wi-Fi, Ethernet in Android mode and VPN. Never the mobile network, never the network of the radio link |

**Show key…** displays the key that is required with every request.

```
adb forward tcp:8030 tcp:8030
curl -H "Authorization: Bearer $KEY" http://127.0.0.1:8030/api/v1/radio
curl -H "Authorization: Bearer $KEY" \
     -d '{"mode":"Long range","confirm_not_in_flight":true}' \
     http://127.0.0.1:8030/api/v1/radio/channel
```

The connection is not encrypted. Use a VPN on networks that you do not trust. After five attempts with an incorrect key, the address is blocked for 10 seconds.

## Requests

- `GET` reads, `POST` changes. The body is a JSON object. Unknown or invalid values are rejected with a list of valid ones.
- Response: `{"ok":true,"state":"done",…}` or `{"ok":false,"error":"text"}`.
- Functions that interrupt the control link or a power supply require `"confirm_not_in_flight": true`.
- Security-relevant functions require a tap on the screen of the controller within 60 seconds. A locked controller must be unlocked within this time.
- Only one change is processed at a time. During a firmware update or pairing, changes are rejected with code 409.
- Long operations return code 202 with a job number after 45 seconds (90 seconds with a tap). `"wait": seconds` changes this time. `GET /jobs/<number>` returns progress and result.
- Files are sent with `PUT /files/<name>` and then referenced with `"file": "<name>"`. Alternatively, use a path in `/sdcard`.

Every change is visible in the app and recorded in its log with the address of the sender. **Show changes on screen** additionally opens the page concerned. **Skip confirmations** omits the tap for bench tests; it can only be enabled on the screen and is switched off after every restart.

| Code | Meaning |
|---|---|
| 400 | invalid request |
| 401 | incorrect key |
| 403 | not confirmed on the screen |
| 404 | unknown path |
| 409 | not possible at the moment |
| 429 | too many incorrect keys |
| 500 | operation failed |
| 503 | no response from the radio, or not available on the screen |

## Excluded functions

The following functions are available on the controller only:

- stick values, channel settings, calibration and stick firmware
- radio firmware and frequency ranges
- boot patch, original boot images, start slot, fastboot and power-on logo
- installation and removal of Debian
- running Lua scripts

The API never returns keys, passwords, Wi-Fi names, SIM data or positions.

## Read

| Path | What |
|---|---|
| `/status` | Controller, versions, battery, temperatures, uptime, storage |
| `/switches` | Power switches: now and at boot |
| `/power` | Battery gauge, chargers, USB-PD |
| `/screen` | Brightness, timeout, full screen, colours |
| `/gps` | The controller's own GPS, without the position |
| `/sticks` | Stick controller: firmware, output, all settings, backups |
| `/channels` | The 16 channels in µs |
| `/controls` | All sticks, switches, knobs and buttons, independent of the channel settings |
| `/radio` | Internal radio: state and settings |
| `/radio/signal` | Signal per antenna, empty without an air unit |
| `/radio/units` | Saved air units |
| `/radio/pair` | Progress of pairing |
| `/radio/firmware` | Modem versions (`latest`, `outdated`), frequency ranges (`ranges_mhz`, `standard`) and data channel allocation (`data_channels`; modem R11 requires 2023-10 on both sides) of controller and air unit, and the progress of an update. Read only |
| `/airunit` | The connected air unit: versions, radio temperature, current transmit power and serial ports; with the H30NG air unit firmware also `link`: quality, signal, armed state and interruptions of the control link |
| `/telemetry` | Values from the module on the trainer jack, without the position |
| `/mavlink` | MAVLink sharing |
| `/video` | Video sharing |
| `/network` | Ethernet, Wi-Fi, mobile network, VPN, USB sharing |
| `/access` | SSH and ADB |
| `/boot` | Boot slots and their contents (takes a few seconds) |
| `/bootscreen` | Power-on logo and boot animation |
| `/debian` | Debian Linux |
| `/velocidrone` | The game Velocidrone and the low-latency sound fix |
| `/lua` | Lua scripts |
| `/log` | Last lines of the app's own log; ?lines=200 |
| `/files` | Files sent for later requests |
| `/jobs` | The last 50 changes |
| `/settings` | Settings of the API |
| `/ui` | What the open page shows, card by card |
| `/jobs/<id>` | One change: state and result |
| `/ui/screenshot` | The screen as PNG, while H30NG is in front |
| `/channels/stream` | The channels as server-sent events; ?hz=1..15 |
| `/telemetry/stream` | The telemetry as server-sent events; ?hz=1..10 |
| `/radio/signal/stream` | The signal as server-sent events, once a second |

## Change

| Path | What | Values | Tap on screen | `confirm_not_in_flight` |
|---|---|---|---|---|
| `/screen` | Brightness, timeout, full screen | `brightness_percent` whole number: 0 to 100<br>`timeout` text: as listed by GET /screen, such as 5 min<br>`full_screen` true or false |  |  |
| `/gps` | Keep the controller's GPS active | `keep_active` true or false (required) |  |  |
| `/sticks/output` | Destination of the stick channels | `to` one of jack, radio (required)<br>`switch_radio` true or false: also switch the internal radio on or off, now and at boot |  | always |
| `/sticks/baud` | Baud rate of the trainer jack | `baud` one of 400k, 921k, 1.87M (required) |  | always |
| `/radio/pair` | Pair an air unit: hold its SET button for a second after the tap. Runs until it is found or cancelled |  | always | always |
| `/radio/pair/cancel` | Cancel pairing |  |  |  |
| `/radio/pair/restore` | Restore the pairing from before an interrupted attempt |  |  | always |
| `/radio/units/use` | Connect to a saved air unit | `name` text (required) |  | always |
| `/radio/units/save` | Save the current pairing | `name` text (required) |  |  |
| `/radio/units/rename` | Rename a saved air unit | `name` text (required)<br>`to` text (required) |  |  |
| `/radio/units/remove` | Remove a saved air unit and its pairing key | `name` text (required) | always |  |
| `/radio/repair` | Synchronize the data channel allocation of both radios (part of **Sync radio settings**), when data is delayed or missing, or when the allocation does not match the modem firmware. Frequency ranges are not changed. Takes about a minute, or longer |  |  | always |
| `/mavlink` | Share MAVLink with another computer | `on` true or false<br>`source` one of mlrs, airunit<br>`computer` text: IP address, empty = remove<br>`control` true or false: that computer may control the drone | to allow control | to switch it or change the source: QGroundControl restarts |
| `/video` | Share the video of a camera on the air unit | `on` true or false<br>`camera` text: RTSP address, empty = remove<br>`mobile` true or false: also over the mobile network |  |  |
| `/radio/band` | Band; the radio restarts | `band` one of 800 MHz, 1.4 GHz, 2.4 GHz (required) |  | always |
| `/radio/power` | Maximum power of the controller; the air unit regulates its own power | `mw` one of 25, 50, 100, 200, 500 (required) |  | always |
| `/radio/channel` | A link mode, or bandwidths and airtime; omitted values are kept, or follow as on the page | `mode` one of Standard, More video, Long range<br>`down_mhz` one of 3, 5, 10, 20<br>`up_mhz` one of 1.4, 3, 5, 10, 20<br>`airtime` one of 60/40, 80/20: downlink/uplink |  | always |
| `/radio/hopping` | Frequency hopping, or a fixed frequency | `on` true or false (required)<br>`mhz` number: the fixed frequency, with "on": false |  | always |
| `/radio/encryption` | Encryption of the link (AES); the radio restarts | `on` true or false (required) | to switch it off | always |
| `/radio/restart` | Restart the internal radio |  |  | always |
| `/radio/defaults` | 2.4 GHz, 25 mW, Standard, hopping on; the pairing is kept |  |  | always |
| `/airunit/serial` | Baud rate of a serial port of the air unit | `port` one of 0, 1 (required)<br>`baud` one of 4800, 9600, 38400, 57600, 115200, 128000, 230400, 256000, 460800, 921600 (required) |  | always |
| `/airunit/counters/reset` | Reset the counters of the control link in the air unit |  |  |  |
| `/airunit/restart` | Restart the air unit |  |  | always |
| `/gamepad` | The sticks as an Android joystick | `on` true or false<br>`boot` true or false |  |  |
| `/telemetry/units` | Units of the Telemetry page (the API itself always uses m/s and metres) | `speed` one of km/h, m/s, kt<br>`altitude` one of m, ft |  |  |
| `/telemetry/callouts` | Callouts (audio is not available yet) | `airspeed` true or false<br>`mode` true or false |  |  |
| `/module/restart` | Restart a module that is powered by the USB-A port |  |  | always |
| `/lua/update` | Fetch the latest scripts from GitHub |  |  |  |
| `/lua/version` | Release or development version of a script | `id` text: as listed by GET /lua (required)<br>`development` true or false (required) |  |  |
| `/lua/import` | Import a script | `file` file name (sent before) or path in /sdcard (required) |  |  |
| `/lua/remove` | Remove an imported script | `id` text: as listed by GET /lua (required) | always |  |
| `/switches/radio` | Internal Skydroid radio | `on` true or false<br>`boot` true or false |  | to switch it off |
| `/switches/mcu` | Stick controller | `on` true or false<br>`boot` true or false |  | to switch it off |
| `/switches/fan` | Fan | `on` true or false<br>`boot` true or false |  |  |
| `/switches/usba` | USB-A port | `on` true or false<br>`boot` true or false |  | to switch it off |
| `/switches/speaker` | Speaker amplifier | `on` true or false<br>`boot` true or false |  |  |
| `/switches/eth` | Ethernet; comes back after 60 seconds without "keep" | `on` true or false<br>`boot` true or false<br>`keep` true or false: stay off |  | to switch it off |
| `/power/pd` | USB-PD 9 V service, until the next restart | `on` true or false (required) |  |  |
| `/power/limit` | Charging power limit | `percent` whole number: 70 to 100, in steps of 5 (required) |  |  |
| `/power/screen` | Screen on or off | `on` true or false (required) |  |  |
| `/power/restart` | Restart the controller |  | always | always |
| `/power/off` | Switch off the controller |  | always | always |
| `/network/ethernet` | Use of the Ethernet port, fixed MAC address | `mode` one of radio, android: android also switches the internal radio off<br>`fix_mac` true or false |  | to change the mode |
| `/network/mobile` | Mobile data | `data` true or false<br>`roaming` true or false |  |  |
| `/network/usb` | Internet for the computer on the USB port | `on` true or false<br>`mobile` true or false: also mobile data |  |  |
| `/access/ssh` | SSH server, password and keys | `on` true or false<br>`password` text: at least 8 characters, empty = remove<br>`add_keys` text: public keys<br>`remove_keys` true or false: all | always, except to switch it off |  |
| `/access/adb` | ADB | `on` true or false: off also ends the API over USB<br>`network` true or false: port 5555<br>`while_off` true or false<br>`all_computers` true or false: without approval<br>`revoke` true or false: all approved computers | to switch ADB off, to allow the network or all computers, to revoke |  |
| `/settings` | Settings of the API. "Skip confirmations" exists on the screen only | `show_changes` true or false<br>`mode` one of off, usb, network | to change the mode |  |
| `/settings/renew_key` | Renew the key; the new one is only shown on the screen |  | always |  |
| `/theme` | Colours of the app | `theme` one of dark, light (required) |  |  |
| `/diagnostics` | Save diagnostics to Downloads; takes up to a minute |  |  |  |
| `/debian` | Start or stop Debian | `on` true or false<br>`boot` true or false |  |  |
| `/velocidrone` | Functions that are active while the game runs; the sound fix applies to all games and requires a restart | `sticks` true or false<br>`speaker` true or false<br>`sound_fix` true or false |  |  |
| `/velocidrone/start` | Start the game with OpenGL |  |  |  |
| `/boot/originals/save` | Save an original boot image to Downloads | `build` text: as listed by GET /boot (required) |  |  |
| `/bootscreen/logo/save` | Save the logo to Pictures |  |  |  |
| `/bootscreen/animation` | Replace the boot animation with a picture or a bootanimation.zip | `file` file name (sent before) or path in /sdcard (required)<br>`fill` true or false |  |  |
| `/bootscreen/animation/restore` | Restore the original boot animation |  |  |  |
| `/bootscreen/animation/save` | Save the boot animation to Pictures |  |  |  |
| `/update` | Check for a new version of H30NG, and install it | `install` true or false (required) | to install |  |
| `/ui/page` | Open a page of the app, and bring H30NG to the front | `page` one of overview, sticks, link, radio, telemetry, lua, power, network, system (required)<br>`card` text: title of a card to show |  |  |
| `/ui/android` | Open one of Android's own screens, or an installed VPN app | `screen` one of apn, vpn, storage, date<br>`vpn_app` text: its name |  |  |
