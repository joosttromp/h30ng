# User manual

The menu on the left opens the pages of the app. The power menu (restart, power off, fastboot, screen off) is at the bottom of the menu. **Full screen** on the Overview page hides the Android status and navigation bars.

The images show complete pages. Pages that are longer than the screen are scrolled on the controller. Serial numbers and addresses in the images are examples, and the values and switch positions are not recommendations.

An index of all documents is [at the end of this page](#all-documents).

## Overview

![Overview page](images/overview.png)

The title shows **Ready**, or the most important item that needs attention. Selecting a card opens the related page.

| Card | Contents |
|---|---|
| Display | brightness and screen timeout |
| Battery | charge in mAh, remaining time, consumption or charging power |
| Control link | output, module or air unit, link quality |
| Temperature | processor, battery, internal radio |
| Connections | Wi-Fi, Ethernet, mobile network, VPN |
| GPS | satellites and accuracy of the controller's own receiver |
| Storage | internal storage and SD card |
| Needs attention | shown only when action is required |

**Keep active** keeps the GPS receiver running, so that a position is available immediately. The position itself is never displayed or stored.

## Sticks & channels

![Sticks & channels page](images/sticks.png)

- **Monitor:** live values of all 16 channels in µs.
- **Range, stick mode, channel order:** presets for all channels. Modes 1–4; AETR, TAER, EATR, RETA.
- **Channel settings:** control, minimum, centre, maximum and direction per channel. **Which control?** detects the control that you move.
- **Multi-position buttons:** combines two or more buttons into one switch with fixed positions, matching the flight mode bands of ArduPilot (1165, 1295, 1425, 1555, 1685, 1815 µs).
- **Beeps:** separate settings for switches and buttons.
- **Save** creates a backup, writes the settings and verifies them. **Undo** returns to the saved settings.
- **Calibration:** required after a gimbal has been replaced, or when the centre is incorrect. The factory calibration is saved first and can be restored at any time.
- **Sticks as gamepad:** makes the sticks available to Android apps as a joystick.

### Controls

| Control | Type |
|---|---|
| Left and right stick | self-centring |
| Two small sticks | move to the end positions; not suitable as primary flight controls |
| Left and right knob | hold their position |
| Left and right 3-position switch | three positions |
| L1, L2, R1, R2, RTH | latching buttons with indicator light |

RTH is an ordinary channel button. It has no function until it is assigned in the flight controller.

## Link

![Link page](images/link.png)

- **Stick output:** trainer jack (CRSF) or internal radio. Only one output is active at a time.
- **Internal Skydroid radio:** see [Internal radio and air units](RADIO.md).
- **MAVLink sharing, video sharing:** see [Sharing](SHARING.md).

### Advanced

**Advanced** on the Internal Skydroid radio card opens the **Internal radio** page:

![Internal radio page with a connected air unit](images/radio.png)

| Card | Contents |
|---|---|
| Radio | band and maximum power |
| Channel | link mode, bandwidths, airtime, frequency hopping, encryption |
| Radio firmware | modem versions of the controller and the air unit, update from a file |
| Air unit firmware | version in the air unit, installation of the H30NG firmware, return to the original firmware |
| Signal details | signal per antenna, frequency, errors, distance |
| Received by the air unit | link quality, signal and interruptions of the stick signal at the air unit; only with the H30NG firmware |
| Status | current settings, transmit power and temperature of the controller's radio |
| Air unit | versions, transmit power, temperature, serial ports, flight controller output. Locked while the aircraft is armed (H30NG firmware) |
| Service | restart the radio, restore the defaults |

All settings are explained in [Internal radio and air units](RADIO.md#settings).

## Telemetry

![Telemetry page with example data](images/telemetry.png)

Flight data of the aircraft, received over CRSF. The image shows example data.

| Area | Contents |
|---|---|
| Top line | flight mode, motors, radio link, GPS, distance to home, flight time |
| Left: primary flight display | artificial horizon with bank angle, speed, altitude, vertical speed, heading. The green symbol shows the direction in which the aircraft is actually moving |
| Right: navigation display | the aircraft in the centre with its heading at the top, flown track (blue), home (H), current track (green) and position. **−** and **+** change the range, a tap on the range returns to automatic |
| Battery | charge, voltage, current, consumption and estimates |
| Radio link | quality in both directions and its history |
| Messages | warnings and events, such as mode changes |

- **Speed:** airspeed if the flight controller sends it, otherwise ground speed. The title of the scale shows which one. See [Airspeed](MODULES.md#airspeed).
- **Units:** the **Units** card below the instruments sets the speed to km/h, m/s or knots, and the altitude to metres or feet. With feet, the vertical speed is shown in ft/min. Distances are always in metres and kilometres.
- **Home:** the position at arming. If telemetry starts during the flight, the first position received is shown as **start point (S)**, unless the flight controller reports the home position.
- **Battery estimates:** time until 20 % remain, charge needed to return, and the range from which a return is possible (dashed line). They are based on the average consumption and speed of the last minute and do not take wind into account. **Do not rely on them alone.**
- **Loss of telemetry:** the instruments are blanked and the reason is shown. The last position remains visible until the app is closed.
- **Flown track and home:** cleared about 5 seconds after the aircraft, receiver or module is disconnected on the ground. If telemetry is lost while the motors are armed, both remain visible, to help find the aircraft, until telemetry returns with the motors disarmed or a new flight begins.

Position, track and values are kept in memory only and are not saved. The display remains dark in the light theme. See [ELRS and mLRS modules](MODULES.md#telemetry).

The switches for callouts are prepared, but audio output is not available yet.

## Lua scripts

![Lua scripts page with the mLRS script running](images/lua.png)

Runs the original configuration scripts of ExpressLRS and mLRS. The image shows the mLRS script with a connected module and receiver. **Stop script** ends the script. See [ELRS and mLRS modules](MODULES.md#lua-scripts).

## Power & charging

![Power & charging page](images/power.png)

Battery gauge, charger status, charging power limit and the power switches. See [Battery and charging](CHARGING.md).

Each power switch has a setting for **now** and one for **at boot**. By default all are on.

| Switch | Remark |
|---|---|
| Internal radio | not required for ELRS or mLRS; uses more than 1 W |
| Fan | hardware type MIPI only |
| Stick controller | switching it off disables the sticks |
| USB-A port | also supplies a connected module |
| Ethernet | switched on again after 60 seconds unless confirmed |
| Speaker amplifier | |

## Network

![Network page](images/network.png)

| Card | Contents |
|---|---|
| Ethernet port | **Skydroid radio:** fixed address 192.168.144.100 for the internal radio and air unit. **Android network:** address from a router. **Fix MAC address** prevents a new random address after each restart |
| Remote access | SSH server with full (root) access; off by default |
| Mobile network (4G) | SIM status, signal, mobile data, roaming, APN |
| Internet sharing over USB | internet for a connected computer |
| API | see [HTTP API](API.md) |
| VPN | status and shortcut to the installed VPN app |

## System

![System page](images/system.png)

| Card | Contents |
|---|---|
| H30NG components | versions of the app, boot patch and stick firmware; updates |
| Boot | slots, installation, original boot images |
| Boot screens | logo and boot animation: save, replace, restore |
| ADB access | approval of computers, network access, access while switched off |
| Debian | see [Debian](DEBIAN.md) |
| Velocidrone | start with OpenGL, sticks as gamepad while the game is active, low-latency sound fix |
| Diagnostics | saves system information to one file |
| Appearance | dark or light |
| This unit | serial number, hardware type, boot slot, Android build and app version |

**Boot screens:** the logo accepts a still image. The animation accepts a still image or a `bootanimation.zip`. GIF files are not supported.

## All documents

- [H30NG: introduction and features](../README.md)
  - **Before use**
    - [Compatibility](COMPATIBILITY.md)
    - [Safety and known limitations](LIMITATIONS.md)
    - [Installation](INSTALL.md)
    - [Recovery](RECOVERY.md)
  - **Use**
    - User manual (this document)
      - [Internal radio and air units](RADIO.md)
      - [ELRS and mLRS modules](MODULES.md)
      - [Sharing](SHARING.md)
      - [Battery and charging](CHARGING.md)
      - [Debian](DEBIAN.md)
      - [HTTP API](API.md)
  - **How H30NG works**
    - [Hardware](technical/HARDWARE.md)
    - [Boot patch](technical/BOOT_PATCH.md)
    - [Stick firmware](technical/STICK_FIRMWARE.md)
    - [Radio internals](technical/RADIO_INTERNALS.md)
    - [Battery gauge and chargers](technical/POWER.md)
    - [Boot screens](technical/BOOT_SCREENS.md)
    - [Building](technical/BUILDING.md)
  - **The device itself**
    - [Device reference](device/README.md)
      - [System overview](device/OVERVIEW.md)
      - [Main board](device/MAINBOARD.md)
      - [Storage and boot process](device/STORAGE_AND_BOOT.md)
      - [Battery and power](device/BATTERY_AND_POWER.md)
      - [Android system](device/ANDROID.md)
      - [Stick controller](device/STICK_CONTROLLER.md)
      - [Radio module](device/RADIO_MODULE.md)
      - [Radio link](device/RADIO_LINK.md)
      - [Radio performance](device/RADIO_PERFORMANCE.md)
      - [Air unit R30](device/AIR_UNIT.md)
      - [Quirks and faults](device/KNOWN_ISSUES.md)
  - [Third-party components and licences](../THIRD_PARTY.md)
