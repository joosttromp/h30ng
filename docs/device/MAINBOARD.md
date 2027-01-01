# Main board

## Processor and board

| | |
|---|---|
| SoC | Qualcomm SDM660, soc id 317 |
| Power management | PM660, PM660L |
| Memory | 4 GB RAM, 64 GB eMMC (Micron S0J9D8 or DP6DAB) |
| Graphics | Adreno 512; maximum 647 MHz on a chip of speed grade 135. The kernel provides 700 and 750 MHz for the grades 146 and 157 |
| Wi-Fi, Bluetooth | WCN3990 |

The device tree and the drivers show traces of several other designs: charger entries of Autel, a Goodix touch controller, a TCA8418 keypad and an NFC controller. **The keypad, the NFC controller and the Goodix touch controller are not fitted.**

The kernel image contains 111 device trees. The bootloader selects no. 68 (type LT9211) or no. 108 (type MIPI).

## Serial ports

| Node | Controller | Pins | Use |
|---|---|---|---|
| ttyMSM0 | c170000 | gpio4, gpio5 | kernel console, 115200 8N1; the location of the pads is not known |
| ttyMSM1 | c16f000 | gpio0 (TX), gpio1 (RX) | stick controller, 57600 8N1 |
| ttyMSM2 | c1b0000 | gpio28, gpio29 | radio module, AT commands |
| ttyHS0 | c1af000 | gpio16–19 | Bluetooth |

- The logic level of the processor pins is 1.8 V.
- The original system sets the access mode of ttyMSM1 and ttyMSM2 to 0666. **Any app can therefore communicate with the stick controller and the radio module** without special rights.
- `stty` of toybox leaves XON/XOFF active on ttyMSM1, which removes the bytes 0x11 and 0x13 from the data. `stty raw` enables the conversion to lower case on ttyMSM2. The settings of a port remain until they are changed again, or are lost when the last program closes it. Programs should configure the port themselves with `termios`.
- Only one program at a time can use a port reliably.

## I²C

| Bus | Controller | Pins (SDA, SCL) | Devices |
|---|---|---|---|
| i2c-1 | c175000 | – | type MIPI: 0x55 Sitronix CF1216 touch controller; type LT9211: none |
| i2c-3 | c177000 | gpio10, gpio11 | 0x55 bq27541 fuel gauge |
| i2c-4 | c178000 | gpio14, gpio15 | 0x2d LT9211 (type LT9211), 0x39 LT9611 HDMI transmitter |
| i2c-6 | c1b6000 | gpio22, gpio23 | 0x6b SGM41510 main charger |
| i2c-7 | c1b7000 | gpio26, gpio27 | 0x1a SGM41511 second charger |

The fuel gauge is located in the battery pack, not on the board. A VL53L0 time-of-flight sensor is connected to the camera bus.

## GPIO

| Function | GPIO | Remark |
|---|---|---|
| Radio module supply | 40 | high = on |
| Fan | 55 | fitted on type MIPI only; no hardware PWM available on this pin |
| USB-A 5 V | 56 | |
| Ethernet chip supply | 61 | |
| Stick controller supply | 72 | off and on restarts the stick controller |
| Speaker amplifier | 12 | |
| `lan_en` | 8 | declared, not used by any driver |
| LT9211 reset, interrupt, supply | 53, 68, 73 | type LT9211 |
| LT9611 reset, interrupt | 20, 70 | |
| Camera focus, camera shutter keys | 64, 113 | active low; key codes 0x210 and 0x2fe |
| Green system light | 44 | on by default |
| Red light | 73 | conflicts with the LT9211 supply, without a visible effect |

In the original system, the driver `skydroid_gpio` occupies the switching pins 12, 40, 55, 56, 61 and 72. Its device file `/dev/skydroid_gpio` has no function, and removing the driver from the device does not release the pins. `/dev/mem` is not available, and the kernel loads only modules that were signed with its own key. The pins can therefore only be controlled after a change to the device tree.

The debug values of gpio40 are not reliable with the original device tree. Whether the radio module is switched on can be determined by its network address.

## Display

| Type | Path |
|---|---|
| LT9211 | DSI 0 → LT9211 → panel |
| MIPI | DSI 0 → panel |

The kernel names the panel of type LT9211 `ili9881c_wxga_video`. The panel is installed upside down; the original Android system rotates the image by 180°. Other Android systems therefore require a corresponding setting. The backlight is controlled by the PM660L, with 4095 steps.

## HDMI

The HDMI port is an **output** on both types: DSI 1 → LT9611 → HDMI.

- The output is fixed at **1920 × 1080 at 60 Hz**. The driver contains timings for 480p, 720p, 1080p30, 1080p60, 3840 × 1080 and 2160p30, but selects one entry at initialization. Further modes that Android lists for the display presumably produce no image.
- The kernel rejects pixel clocks above 148.5 MHz. 1920 × 1200 at 60 Hz (154 MHz) is therefore not possible. In an experiment, 1920 × 1200 at 57.8 Hz was transmitted after the registers of the LT9611 had been set manually; Android continued to draw 1920 × 1080, and the controller restarted once by itself.
- The identification data (EDID) of the monitor is available in `/sys/class/graphics/fb1/edid_raw_data`. The driver reads it only when a monitor is connected or the output starts.
- Some monitors list 1080p60 in their identification data but do not display it. This was confirmed with another signal source, and is not a fault of the H30.

**There is no HDMI input.** The factory test app and the Android framework contain functions for an HDMI input, which originate from other products. Video input is possible in principle with a USB capture device, because the kernel contains the drivers for USB video and USB audio. Android does not present such a device as a camera. This has not been tested.

## Touch

On type LT9211, the touch controller is connected to the internal USB hub and appears as a HID device (ILITEK or SiS). Some ground station programs list the ILITEK controller as a possible serial connection; it must not be opened as such.

## USB

| Port | Properties |
|---|---|
| USB-C | USB 2.0; device mode by default; charging |
| USB-A | USB 2.0, host; 5 V switched by gpio56 |
| Internal | hub 1a40:0101 with the touch controller (type LT9211) and the Ethernet adapter |

- **USB 3.0 is not available.** The processor supports it, but with an adapted device tree only 480 Mbit/s was established on both types, with a cable that had been verified. The high-speed lines are probably not connected on the board.
- The original device tree declares the USB-C port as a micro-USB port and ignores the CC lines. USB-PD is therefore not active.
- The host mode of the USB-C port can be selected with `/sys/devices/soc/a800000.ssusb/mode`. It is not known which component would supply 5 V in this case. This has not been tested.
- The kernel contains no drivers for USB serial adapters (`CONFIG_USB_ACM` is disabled; FTDI, CP210x and CH341 are absent). Apps must operate such devices through the USB host functions of Android.
- The kernel supports the HID gadget function (`CONFIG_USB_CONFIGFS_F_HID`). The controller could therefore act as a game controller for a computer. This has not been implemented.

## Ethernet

An RTL8152 USB adapter (10/100 Mbit/s) provides `eth0`. It is connected to an internal switch together with the RJ45 port and the radio module.

- **The adapter has no programmed MAC address** and receives a random one after each start. Address reservations in a router are therefore not effective without additional measures.
- Because the radio module is connected to the same switch, it is accessible from every network that is connected to the RJ45 port. See [Security](KNOWN_ISSUES.md#security).

## Sensors, sound and mobile network

- Temperature sensors of the processor and the PMIC, a VL53L0 sensor and the sensors of the original system. No camera is fitted.
- Sound card `sdm660-snd-card`, detection of a headset, speakers with a separate amplifier (gpio12).
- 4G modem of the SDM660 with support for two SIM cards. Signal, data transfer, roaming and sharing over USB were verified with one SIM card. On another controller, no cell was found; the cause was not determined, and the antennas had possibly not been reconnected after a repair.
- GPS works independently of the mobile network.

## Service button

A concealed button labelled "USB Boot" starts the [emergency download mode](STORAGE_AND_BOOT.md#emergency-download-mode) when it is held during power-on.
