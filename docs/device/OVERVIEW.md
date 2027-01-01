# System overview

The H30 combines a controller with sticks and switches, an Android computer with a 10.1-inch display and a digital radio link in one housing. The R30 is the corresponding air unit.

## Components

| Component | Part | Task |
|---|---|---|
| Main processor | Qualcomm SDM660 (Snapdragon 660) | Android 9, display, network, applications |
| Stick controller | GigaDevice GD32F130C8T6 | reads sticks, switches and buttons; generates the stick data |
| Radio module of the H30 | Morningcore CX6602N (Leadcore LC1860) | radio link; runs its own Linux/Android system |
| Radio module of the R30 | the same module | radio link |
| Controller of the R30 | Artery AT32F407RCT7 | SBUS, serial ports, pairing |

The complete system therefore contains **five independent processors with separate firmware**.

## Data paths

```
Sticks ── stick controller ──┬── trainer jack
              │              └── radio module ═══ radio ═══ radio module ── AT32 ── SBUS
              │ serial             │                            │            ├──── serial port 0
           Android ── Ethernet ── switch ── RJ45             switch ─────────┴──── serial port 1
                                                                └── network ports 0 and 1
```

- **The sticks do not pass through Android.** The stick controller sends the stick data directly to the radio module. Android configures and displays the channels only. A crash of Android does not interrupt the control link.
- **Network data** (video, telemetry) passes from the radio module through an internal Ethernet switch to Android and to the RJ45 port.
- Between the radio modules, stick data and network data use separate data channels with different priorities. See [Radio link](RADIO_LINK.md#data-channels).

## Specifications

Values from the manual, unless a measured value is stated.

| H30 | |
|---|---|
| Processor, memory | SDM660, 8 cores; 4 GB RAM; 64 GB eMMC (62,537,072,640 bytes); microSD slot |
| System | Android 9, kernel 4.4.153 |
| Display | 10.1 inches, 1920 × 1200, 10-point capacitive touch |
| Battery | 20,000 mAh, 74 Wh, single-cell voltage (two cells in parallel) |
| Connections | USB-C, USB-A, HDMI output, RJ45, SIM, microSD, trainer jack |
| Wireless | 800 MHz, 1.4 GHz and 2.4 GHz radio link; Wi-Fi 2.4 and 5 GHz; Bluetooth; 4G modem; GPS |
| Dimensions, weight | 346 × 196.5 × 89.4 mm; 1.5 kg |
| Protection class | IP65 |
| Temperature | operation −10 to +55 °C; storage −25 to +70 °C; charging up to 60 °C |

| R30 | |
|---|---|
| Supply | 7.2–72 V |
| Outputs | SBUS (16 channels), two serial ports, two Ethernet ports, USB-C |
| Antennas | two, MMCX |
| Dimensions, weight | 76.4 × 59 × 15 mm; 65 g |

Manufacturer statements on range (10 to 50 km, depending on the source) have not been verified.

The controller is registered under FCC ID 2ATGZQZYZH30. The published grants cover the 2.4 GHz and 5.8 GHz bands only, not the 800 MHz and 1.4 GHz bands mentioned in the manual.

## Hardware types

Two types of the H30 exist. They are identical in name and appearance.

| | Type LT9211 | Type MIPI |
|---|---|---|
| Display connection | through an LT9211 bridge chip | directly on the MIPI DSI port |
| Panel orientation | 1920 × 1200, landscape | 1200 × 1920, portrait |
| Touch controller | USB (ILITEK or SiS) | I²C (Sitronix CF1216) |
| Cooling fan | not fitted | fitted |
| Current limit of the PM660 in the device tree | none | 500 mA |
| Known Android builds | `H30_A01B01_…` | `H30_MIPI_…` |

**Boot images, `xbl` and `abl` of the two types must never be exchanged.** All identifiers that the bootloader evaluates (msm-id 0x13d, board-id 8, PMIC identifiers) are identical, so it cannot detect an image of the wrong type.

The running system identifies its type through the device tree: on type LT9211, the bridge node at I²C address 0x2d is enabled.

## Network addresses

The radio link operates in the network 192.168.144.0/24.

| Address | Device |
|---|---|
| 192.168.144.66 | radio module of the H30 |
| 192.168.144.10 | radio module of the air unit |
| 192.168.144.101 | controller (AT32) of the air unit |
| 192.168.144.100 | Android on the H30; the air unit sends telemetry to this address without a request |
| 192.168.144.108 | usual address of Skydroid cameras, for example `rtsp://192.168.144.108:554/stream=0` (manual) |

All devices of a type use the same addresses. Two systems must therefore not be connected to the same network.

## USB identifiers

| Identifier | Device and mode |
|---|---|
| 05c6:9008 | H30 in emergency download mode (EDL) |
| 05c6:900e | H30 after a kernel crash, waiting for a memory dump |
| 1a40:0101 | internal USB hub of the H30 |
| 0457:0819 | SiS touch controller |
| 18d1:1816 | air unit, normal operation: ADB and serial ports of the radio module |
| 18d1:4ee0 | air unit, fastboot |
| 18d1:181b | air unit, factory test mode |
| 1ab7:2100 | air unit, download mode of the processor |

## Related products

The H20 uses the radio module CX6652, whose firmware is not compatible. The radio module of the H30 is also sold as Chinowing VM21, and is used in products of other brands.
