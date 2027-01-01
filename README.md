# H30NG

An open-source control app, boot patch, stick firmware and air unit firmware for the **Skydroid H30** ground station controller and its R30 air unit.

H30NG makes the functions of the controller available in one app on the controller itself. No computer is required for normal use.

### 📖 [User manual](docs/USER_GUIDE.md): all pages of the app, explained with images

### 🔧 [Installation guide](docs/INSTALL.md): start here with a new controller

> **Beta software.** H30NG changes the boot image and the stick firmware of a device that controls aircraft. Read [Safety and known limitations](docs/LIMITATIONS.md) before use, and test every configuration with the propellers removed. Use is at your own risk.

H30NG is an independent project. It is not affiliated with or supported by Skydroid.

![Skydroid H30 with the Overview page of H30NG](docs/images/h30ng.jpg)

## Features

| Area | Functions |
|---|---|
| **Sticks and channels** | 16 channels in 1 µs steps, stick modes 1–4, channel order, reverse, range, multi-position buttons, calibration, sticks as Android gamepad |
| **External modules** | ExpressLRS and mLRS on the trainer jack (CRSF, bidirectional), telemetry, original Lua configuration scripts |
| **Internal radio** | Pairing, saved air units, band, power, bandwidth, frequency hopping, encryption, signal details, modem updates for controller and air unit |
| **Air unit** | Own firmware for the Skydroid R30: CRSF or SBUS output, faster failsafe, link quality, lock while armed, installed over the radio link |
| **Sharing** | MAVLink and camera video to a second computer, internet over USB (sharing of MAVLink and video is experimental) |
| **Power** | USB-PD fast charging at 9 V, corrected battery values, power switches for radio, fan, USB-A, Ethernet and speaker |
| **System** | Boot logo and animation, SSH, ADB management, Debian Linux alongside Android, HTTP API |

Android, the installed apps and the control link of the controller remain in place. H30NG does not remove or block any manufacturer software.

## Getting started

1. Check [compatibility](docs/COMPATIBILITY.md).
2. Read [safety and known limitations](docs/LIMITATIONS.md).
3. Follow the [installation guide](docs/INSTALL.md).
4. Learn the app with the [user manual](docs/USER_GUIDE.md).

## Documentation

**User documentation**

| Document | Contents |
|---|---|
| [Compatibility](docs/COMPATIBILITY.md) | Hardware types, Android versions, radio firmware |
| [Installation](docs/INSTALL.md) | App, boot patch, stick firmware, updates, removal |
| [User manual](docs/USER_GUIDE.md) | All pages of the app, with images |
| [Internal radio and air units](docs/RADIO.md) | Pairing, link modes, synchronization, modem updates, wiring |
| [ELRS and mLRS modules](docs/MODULES.md) | Trainer jack, baud rates, telemetry, Lua scripts |
| [Sharing](docs/SHARING.md) | MAVLink, video and internet sharing |
| [Battery and charging](docs/CHARGING.md) | USB-PD, charging limits, power consumption |
| [Debian](docs/DEBIAN.md) | Linux environment on the controller |
| [HTTP API](docs/API.md) | Operating the app from a computer or script |
| [Recovery](docs/RECOVERY.md) | Procedures for every component |
| [Safety and known limitations](docs/LIMITATIONS.md) | Test status and restrictions |

**Technical documentation**

| Document | Contents |
|---|---|
| [Hardware](docs/technical/HARDWARE.md) | SoC, buses, serial ports, GPIO, differences between hardware types |
| [Boot patch](docs/technical/BOOT_PATCH.md) | Changes to the boot image, slots, services |
| [Stick firmware](docs/technical/STICK_FIRMWARE.md) | Architecture, serial protocol, flash layout |
| [Radio internals](docs/technical/RADIO_INTERNALS.md) | Data channels, modem behaviour, air unit interfaces |
| [Battery gauge and chargers](docs/technical/POWER.md) | Gauge scaling, charger chips, USB-PD service |
| [Boot screens](docs/technical/BOOT_SCREENS.md) | Logo and animation formats |
| [Building](docs/technical/BUILDING.md) | Tools and build steps |

**Device reference**

The [device reference](docs/device/README.md) describes the H30, its internal radio and the R30 air unit independently of H30NG: hardware, original firmware, protocols, measurements, and all known quirks and faults.

Third-party components, their licences and acknowledgements: [THIRD_PARTY.md](THIRD_PARTY.md). Special thanks to **Team BlackSheep** for publishing the CRSF protocol, to the **ExpressLRS** project, and to **OlliW** for mLRS.

## Licence

[GNU General Public License, version 3](LICENSE) or later.

## Contributing

Reports from other controllers are welcome, particularly from Android versions that are not in the [compatibility list](docs/COMPATIBILITY.md). Please include the H30NG version, the Android build number and the file created with **System > Diagnostics > Save diagnostics**. Review that file before you publish it.

Do not attach firmware images, radio backups or pairing keys to an issue: they contain manufacturer software or data unique to your device.

## Support the project

H30NG is free and open source. If it is useful to you, you can support its development with a donation.

<a href="https://ko-fi.com/joosttromp"><img src="https://img.shields.io/badge/Support_on_Ko--fi-FF5E5B?style=for-the-badge&logo=kofi&logoColor=white" height="40" alt="Support on Ko-fi"></a>&nbsp;&nbsp;<a href="https://www.paypal.me/JJMTromp"><img src="https://img.shields.io/badge/Donate_with_PayPal-003087?style=for-the-badge&logo=paypal&logoColor=white" height="40" alt="Donate with PayPal"></a>

Donations are voluntary and do not include support or warranty.

## Contact

joost [dot] tromp [at] gmail [dot] com
