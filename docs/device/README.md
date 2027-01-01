# Skydroid H30 and R30: device reference

A technical description of the Skydroid H30 ground station controller, its stick controller, its internal radio and the R30 air unit. It is independent of the H30NG software and is intended for developers, integrators and repairers.

For the installation and use of H30NG, see the [main documentation](../../README.md).

## Documents

| Document | Contents |
|---|---|
| [System overview](OVERVIEW.md) | Components, data paths, specifications, hardware types, network addresses, USB identifiers |
| [Main board](MAINBOARD.md) | Processor, serial ports, I²C, GPIO, display, HDMI, USB, Ethernet, audio, sensors |
| [Storage and boot process](STORAGE_AND_BOOT.md) | Partitions, slots, boot images, bootloader, charging mode, emergency download mode |
| [Battery and power](BATTERY_AND_POWER.md) | Battery, fuel gauge, charger chips, charging rules, USB-PD, power consumption |
| [Android system](ANDROID.md) | Builds, manufacturer components, network, ADB, graphics, sound, preinstalled software |
| [Stick controller](STICK_CONTROLLER.md) | Chip, controls, original firmware, serial protocol, bootloader, calibration, trainer jack |
| [Radio module](RADIO_MODULE.md) | CX6602N hardware, operating system, services, firmware versions, boot process, download mode |
| [Radio link](RADIO_LINK.md) | Data channels, commands, settings, transmit power, encryption, pairing, address table |
| [Radio performance](RADIO_PERFORMANCE.md) | Data rates, delay, bandwidth requirements, saturation, frequency limits |
| [Air unit R30](AIR_UNIT.md) | Connectors, test pads, controller chip, firmware 1.19, network services, failsafe |
| [Quirks and faults](KNOWN_ISSUES.md) | All known peculiarities and defects, by component |

## Basis of the information

The information was obtained from several controllers of both hardware types and from two air units: by measurement, by reading the running systems, by analysis of the firmware for interoperability, and from public manuals. The strength of the evidence differs, and is indicated where it matters:

| Term | Meaning |
|---|---|
| measured, tested | observed on hardware |
| firmware analysis | read in the program code or in the configuration files; not necessarily observed in operation |
| manual | stated by a manufacturer |
| presumably, probably | a conclusion that has not been proven |

Statements without a remark were observed on hardware or read from the running system. Other production batches and firmware versions may differ.

These documents contain no manufacturer firmware, no program code of the manufacturer and no data of individual devices.

## Warning

Many of the procedures and interfaces described here can make a device unusable, or impair the control of an aircraft. Create a complete backup before writing to any memory, and test every change with the propellers removed. The operator is responsible for compliance with the radio regulations.

The names Skydroid, Qualcomm, Morningcore, Leadcore, Artery, GigaDevice and others belong to their respective owners and are used for identification only.
