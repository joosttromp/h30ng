# Quirks and faults

This list summarizes all known peculiarities and defects of the devices and of the original software. Details are contained in the linked documents.

**Relevance:** *Flight safety* – can impair the control of an aircraft. *Function* – a function does not work, or not as expected. *Data* – risk of damage or loss of data. *Note* – peculiarity without direct consequences.

## Control and failsafe

| Relevance | Observation | Affected |
|---|---|---|
| Flight safety | When the link is lost, the air unit continues to transmit the last stick values. The failsafe flag follows after 2.2 to 2.8 seconds only. [Details](AIR_UNIT.md#failsafe) | R30, controller firmware 1.19 |
| Flight safety | The failsafe values and the failsafe time cannot be configured | as above |
| Flight safety | While a stick is moving, a single incorrect channel value can occur on SBUS: the firmware changes the buffer while it is being transmitted, and SBUS has no checksum. Three certain cases were observed in five minutes of stick movement | as above |
| Flight safety | The pairing mode can be started in flight with the SET button or the external KEY contact. SBUS stops immediately | as above (firmware analysis) |
| Flight safety | The SBUS connector carries the supply voltage of up to 72 V two pins away from the signal | R30 |
| Flight safety | When the controller is switched off with a connected charger, the control link can return for about 6 seconds. [Details](STORAGE_AND_BOOT.md#charging-mode) | H30 |
| Flight safety | mLRS 1.5 receivers continue to transmit the last values when only the signal at the trainer jack is missing | external modules |
| Flight safety | An update of the stick firmware from version 1.1 to 1.3 resets the channel map. The channel assignment and the direction of Y2 can change | H30, original stick firmware |
| Function | The centre value in the channel map has no effect; the centre is always 1500 µs | original stick firmware |
| Function | Unassigned channels transmit the lowest value of their range | original stick firmware |
| Note | All main sticks are self-centring, including the throttle | H30 |
| Note | The small sticks practically reach the end positions only | H30 |
| Note | Every read request to the stick controller triggers a tone | original stick firmware |
| Data | Button states are written to the flash memory each time a button is pressed, which limits its service life | original stick firmware |

## Radio link

| Relevance | Observation | Affected |
|---|---|---|
| Function | Telemetry is lost as soon as video is transmitted. [Details](RADIO_LINK.md#allocation-of-the-data-channels) | modem R11 with settings 2023-04 |
| Function | The link appears normal, but data transfer stops with the first load | different channel settings on the two sides |
| Function | No data for up to 3 minutes although the link is connected. [Details](RADIO_LINK.md#address-table) | all versions examined |
| Function | An update of the radio system retains the old settings. Devices with the same version can therefore be incompatible | all versions |
| Function | Transmit power and bandwidth change by themselves. [Details](RADIO_MODULE.md#automatic-power-control) | H30 with radio system 20230816 or 20231009 |
| Function | 5 MHz downlink with 1.4 MHz uplink: data transfer stops with the first larger packet | modem R11 |
| Function | A new bandwidth is confirmed, but becomes active only after the transmitter has been restarted | modem R11 |
| Function | No link on some channels at 1.4 GHz, because the two sides permit different ranges | settings up to 20230419 combined with newer ones |
| Function | Considerably lower data rate at 800 MHz with an uplink of 1.4 MHz | all |
| Function | Different modem versions reduce the uplink rate | R08 combined with R11 |
| Function | After a different air unit has been connected, Android can retain the hardware address of the previous one. Its radio module then does not respond for several minutes | H30 |
| Note | The signal strength at the H30 is not a measure of the link quality | all |
| Note | The names for uplink and downlink are reversed in the web interface | radio module |
| Note | Queries of the form `AT^DSON…=?` block the web interface until the next restart | radio module |
| Note | An empty login on port 5051 terminates the service | radio module |

## Air unit

| Relevance | Observation | Affected |
|---|---|---|
| Function | Serial port 1 returns its data to the connected device, and is not usable for telemetry. [Details](AIR_UNIT.md#serial-ports-and-network-services) | controller firmware 1.19 |
| Function | Telemetry over TCP is limited to about 2.4 kB/s | as above |
| Function | Several TCP clients share the data; none of them receives a complete data stream | as above |
| Function | Serial port 1 outputs a start message, which a connected device can misinterpret | as above |
| Data | The settings are stored without a copy or checksum | as above |
| Data | Switching off during pairing results in the loss of the previous key | as above (firmware analysis) |
| Data | Deactivating the read protection erases the bootloader, for which no public file exists | controller chip |
| Note | Pin 10 of the controller appears unused, but interrupts the network connection when it has a high level | R30, board V1.2 |
| Note | Failure of the SBUS inverter observed on one device | R30 |
| Note | The clock of the radio module deviated by 2.4 % on one device | R30 |

## Firmware updates

| Relevance | Observation | Affected |
|---|---|---|
| Data | Fastboot of the radio module writes 512 bytes more than the file contains, and can thereby destroy the following partition. [Details](RADIO_MODULE.md#fastboot) | radio module, all versions examined |
| Data | The bootloader of the stick controller has no time limit and no block numbers. A transfer resumed at the wrong position damages the firmware. [Details](STICK_CONTROLLER.md#bootloader) | stick controller |
| Data | The bootloaders of the stick controller and the air unit do not verify the origin of a firmware | both |
| Data | Boot images of the wrong hardware type are not rejected. [Details](OVERVIEW.md#hardware-types) | H30 |
| Function | The H30 tool restores the previous key on the H30 after 2 minutes, although the air unit has already adopted the new one | H30 tool 3.9.4.3 |
| Function | The H30 tool starts the installation of an update even if the transfer of the file has failed | H30 tool 3.9.4.3 (firmware analysis) |

## Power supply

| Relevance | Observation | Affected |
|---|---|---|
| Function | All capacity values of the fuel gauge are half of the actual values. [Details](BATTERY_AND_POWER.md#fuel-gauge) | all |
| Function | The USB port of a computer does not charge the battery | all |
| Function | No USB-PD in the original system | all |
| Function | The last 10 % are always charged slowly | all |
| Note | Two power supplies of the system permanently report 0 % | all |
| Note | The gauge reports "Full" while the battery is already being discharged | all |
| Note | The PM660 is limited to 0.5 A in the device tree | type MIPI |
| Note | `adb reboot -p` restarts the controller when a USB supply is connected | all |

## Android and hardware

| Relevance | Observation | Affected |
|---|---|---|
| Function | The Ethernet adapter has a random MAC address after each start | all |
| Function | Programs with low-latency audio output remain silent. [Details](ANDROID.md#sound) | all system versions examined |
| Function | A Vulkan application caused the graphics processor to stop responding | tested on type MIPI |
| Function | USB 3.0 is not available | both types |
| Function | HDMI is limited to 1920 × 1080 at 60 Hz; there is no HDMI input | both types |
| Function | After a kernel crash, the controller remains switched on with a black display | all |
| Note | Two different systems have the same build name 20230625 | type LT9211 |
| Note | The device tree declares components that are not fitted | all |
| Note | The driver for the switching pins occupies them without providing a function | all |
| Note | The service `vendor.hbtp` restarts continuously and fills the system log | all |
| Note | Failure of the I²C bus 4 leads to the loss of both the display and HDMI, because both converters use this bus; observed on one device | type LT9211 |
| Note | A considerably reduced range of the raw stick values was observed on one device; the cause was the stick unit | H30 |

## Security

The devices are designed for use in an isolated network. The following properties must be considered as soon as other networks are connected:

| Observation | Recommendation |
|---|---|
| The radio modules on both sides accept commands with root rights, file transfers and changes of settings **without authentication**. [Details](RADIO_MODULE.md#network-services) | do not connect the network 192.168.144.0/24 to other networks |
| The RJ45 port is connected to the same switch as the radio module | when the port is used in another network, switch off the radio module |
| The air unit forwards data from every network device to the flight controller | connect trusted devices only |
| Encryption of the radio link is off by default | activate AES |
| The general pairing key is identical for all devices | carry out pairing without other systems nearby |
| All system builds are signed with public test keys. Any person can create an app with system rights, or an update package that the system accepts | install software from trusted sources only |
| ADB over the network is active by default on port 5555 when USB debugging is enabled | switch off USB debugging or close the port |
| The build 20240131 (MIPI) accepts ADB connections without approval, and provides root access | as above |
| Every app can access the stick controller and the radio module through the serial ports | install trusted apps only |
| The security patch level is August 2019 or older | do not use the controller as a general-purpose Internet device |
| Preinstalled apps contain addresses of external services for location and speech. [Details](ANDROID.md#preinstalled-third-party-software) | deactivate them if they are not required |
| Every connected computer receives the Internet connection of the controller, including the mobile network. [Details](ANDROID.md#usb-sharing) | deactivate USB sharing in the developer options |

## Not known

- Range, and behaviour with a weak signal
- Complete delay of the stick data
- Whether the return direction of the stick channel is electrically connected in both devices
- Location of the console pads of the H30
- Source of the increased noise at 800 MHz
- Cause of the graphics fault with Vulkan
- Behaviour of controller firmware versions of the air unit other than 1.19
