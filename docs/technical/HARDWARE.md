# Hardware

Determined on several controllers of both types by reading the running system and the device tree.

## Platform

| | |
|---|---|
| SoC | Qualcomm SDM660, PMICs PM660 and PM660L |
| Memory | 4 GB RAM, 64 GB eMMC |
| System | Android 9, kernel 4.4.153, two slots (A/B), system-as-root |
| Bootloader | unlocked on all controllers examined; no signature check of the boot image |
| Stick controller | GD32F130C8T6 (Cortex-M3, 64 KB flash, 8 KB RAM) |
| Internal radio | CX6602N module (Leadcore LC1860), a small Linux/Android system of its own |
| Wi-Fi, Bluetooth | WCN3990 |

## Hardware types

| | LT9211 | MIPI |
|---|---|---|
| Display | LT9211 bridge at i2c-4 0x2d, 1920 × 1200 landscape panel | panel directly on DSI, 1200 × 1920 portrait |
| Touch | USB (ILITEK or SiS) | Sitronix CF1216 at i2c-1 0x55 |
| PM660 input limit in the device tree | none | 500 mA |
| Fan | pin present, not fitted | fitted |
| Device tree used | no. 68 of 111 | no. 108 of 111 |
| Boot logo format | 1919 × 1200, 24 bit, inverted vertically | 1200 × 1920, 32 bit, rotated |

All other parts are identical, including the identifiers read by the bootloader (msm-id 0x13d, board-id 8). The bootloader can therefore not detect an image of the wrong type.

## Serial ports

| Node | Pins | Use |
|---|---|---|
| ttyMSM0 | gpio4, gpio5 | kernel console, 115200 8N1 |
| ttyMSM1 | gpio0 (TX), gpio1 (RX) | stick controller, 57600 |
| ttyMSM2 | gpio28, gpio29 | internal radio, AT commands |
| ttyHS0 | gpio16–19 | Bluetooth |

Do not configure ttyMSM1 with `stty` of toybox: XON/XOFF remains active and removes the bytes 0x11 and 0x13. Only one program at a time can use the port.

## I²C

| Bus | Pins (SDA, SCL) | Devices |
|---|---|---|
| i2c-3 | gpio10, gpio11 | 0x55 bq27541 fuel gauge |
| i2c-4 | gpio14, gpio15 | 0x2d LT9211 (DSI to panel, type LT9211), 0x39 LT9611 (DSI to HDMI) |
| i2c-6 | gpio22, gpio23 | 0x6b SGM41510 main charger |
| i2c-7 | gpio26, gpio27 | 0x1a SGM41511 second charger |

A TCA8418 keypad controller and an NFC controller are declared in the device tree, but not fitted.

## GPIO

| Function | GPIO | Remark |
|---|---|---|
| Internal radio | 40 | high = on |
| Fan | 55 | on/off only, no hardware PWM |
| USB-A 5 V | 56 | |
| Ethernet chip | 61 | |
| Stick controller | 72 | off/on restarts it |
| Speaker amplifier | 12 | |
| LT9211 reset, interrupt, power | 53, 68, 73 | |
| LT9611 reset, interrupt | 20, 70 | |
| Keys | 64, 113 | camera focus, camera shutter; active low |
| System light | 44 | green |

In the original system, the driver `skydroid_gpio` occupies the switching pins without providing a control interface. The boot patch releases them.

## USB and network

- The internal USB 2.0 hub connects the touch controller (type LT9211) and an RTL8152 Ethernet adapter (`eth0`).
- `eth0` leads to an internal switch with the RJ45 port and the internal radio.
- The Ethernet adapter has no programmed MAC address and uses a random one after each start.
- The USB-C port operates at USB 2.0 speed. USB 3.0 could not be established on either type, even with a modified device tree; the high-speed lines are probably not connected.

| Address | Device |
|---|---|
| 192.168.144.66 | internal radio of the controller |
| 192.168.144.10 | radio of the air unit |
| 192.168.144.101 | controller chip of the air unit |
| 192.168.144.100 | Android on the H30, expected by the air unit |

## Video

- The HDMI port is an output (LT9611), fixed at 1920 × 1080 at 60 Hz.
- There is no HDMI receiver. Video input would require a USB capture device.
