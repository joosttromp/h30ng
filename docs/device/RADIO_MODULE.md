# Radio module

The H30 and the R30 contain the same radio module. It is a complete computer with its own operating system. The function as ground or air side is determined by settings and by a few components of the firmware.

## Hardware

| | |
|---|---|
| Module | Morningcore (formerly Leadcore) MLink1 CX6602N; also sold as Chinowing VM21 |
| Dimensions | 43.4 × 45 × 3 mm |
| Processor | Leadcore LC1860, four Cortex-A7 cores, separate modem processor and signal processor |
| Memory | about 310 MB RAM available to Linux, 3.8 GB eMMC |
| Radio technology | based on LTE: OFDM, one transmitter, two receivers, QPSK to 64QAM, automatic repetition (manual) |
| Topology | star: one central node (H30) and up to 16 access nodes (manual) |
| Frequency bands | 806–826, 1427.9–1467.9 and 2401.5–2481.5 MHz (manual) |
| Bandwidth | 1.4, 3, 5, 10 and 20 MHz, separately for each direction |
| Transmit power | 25 dBm ± 2 (manual); the software permits settings up to 27 dBm |
| Sensitivity at 2.4 GHz | 20 MHz: −94 dBm at 10 Mbit/s; 10 MHz: −91 dBm at 10 Mbit/s, −96 dBm at 5 Mbit/s; 5 MHz: −93 dBm at 5 Mbit/s; 3 MHz: −98 dBm at 2 Mbit/s (manual) |

### Connections of the module

| Pin | Function | Basis |
|---|---|---|
| 8 | reset, active low | manual |
| 10, 11 | GPIO3, GPIO0: connected to each other during power-on = factory test mode | manual, firmware analysis |
| 14 | GPIO4: low = factory settings | manual |
| 19, 20 | COMUART receive, transmit: stick channel, 3.3 V | manual |
| 35–39 | JTAG, 2.85 V | manual |
| 41, 43, 44 | outputs 2.85 V, clock supply 3 V, 1.8 V | manual |
| 53 | POWER_KEY; connected to the supply on the R30 | measured |
| 54 | DL: high during power-on = download mode | tested |
| 69, 70 | USB | manual |

**In the R30**, the USB interface is accessible on the USB-C port. **In the H30**, it is apparently not connected to an external port. There, the module can be reached through the network and through the serial port ttyMSM2.

The supply of the module in the H30 is switched by gpio40. The web interface responds after about 6 to 14 seconds; the radio link is available after about 30 seconds.

## Firmware versions

| Radio system | Modem firmware | Remark |
|---|---|---|
| 20230412, 20230419 | R08 (2023-03) | delivered on air units and on some controllers |
| 20230816 | R09 (2023-05), signal processor R11 | |
| 20231009 | R11 (2023-08) | newest version found |

- The modem firmware is part of the radio system, but is stored in separate partitions (`modemarm`, `modemdsp`) and can run with an older radio system.
- The versions of the modem determine which settings are required. See [Allocation of the data channels](RADIO_LINK.md#allocation-of-the-data-channels).
- An update of the radio system **retains the existing settings**, although the new version has different defaults. Two devices with the same version can therefore have different settings.
- The modem firmware is identical in function for both roles.

## Operating system

Android 6.0.1 without a graphical interface, Linux 3.10.79. A shell becomes available on the serial console (ttyS1, 115200 baud) about 5 seconds after power-on, USB after 5.5 seconds; the modem starts after about 9 seconds.

### Partitions

| No. | Name | First sector | Size |
|---|---|---|---|
| 1 | `lcboot` | 0x600 | 512 KB |
| 2 | `fastboot_logo` | 0xa00 | 4 MB |
| 3 | `logo` | 0x2a00 | 4 MB |
| 4 | `fota` | 0x4a00 | 1 MB |
| 5 | `amt` | 0x5800 | 2 MB |
| 6 | `cipher` | 0x6800 | 1 MB |
| 7 | `panic` | 0x7000 | 2 MB |
| 8 | `tos` | 0x8000 | 10 MB |
| 9 | `modemarm` | 0xd000 | 27 MB |
| 10 | `modemdsp` | 0x1a800 | 25 MB |
| 11 | `kernel` | 0x27000 | 6 MB |
| 12 | `ramdisk` | 0x2b000 | 1 MB |
| 13 | `ramdisk_amt1` | 0x2b800 | 1 MB |
| 14 | `ramdisk_amt3` | 0x2c000 | 1 MB |
| 15 | `ramdisk_recovery` | 0x2c800 | 3 MB |
| 16 | `kernel_recovery` | 0x2e000 | 6 MB |
| 17 | `ddronflash` | 0x31000 | 512 KB |
| 18 | `misc` | 0x32800 | 2 MB |
| 19 | `cache` | 0x33800 | 128 MB |
| 20 | `system` | 0x73800 | 704 MB |
| 21 | `userdata` | 0x1d3800 | 2681 MB |

The bootloader is in the hardware boot area `mmcblk0boot0`.

**Data unique to a module:** `amt` (radio calibration, serial number), `cipher`, `ddronflash` and `userdata` (settings, pairing key). They must never be written to another module.

### Network services

| Port | Service | Protection |
|---|---|---|
| TCP 80 | web interface, AT commands, shell commands | none |
| TCP 200, 208, 209 | FTP with write access: `/data/local`, USB storage, updates | none |
| TCP 5051, 5052 | AT commands | login; an empty login terminates the service |
| UDP 9527–9529 | bridge between the serial port and the network | none |
| UDP 5000–5002, 5566 | logging, control | not examined |

The services are active on both sides of the link. **Every device in the network 192.168.144.0/24 has complete control of both radio modules**, including commands with root rights.

### Web interface

The interface is provided by the web server Boa. The login page compares the user name and password in the browser only; all pages and functions are accessible without it.

| Request (POST) | Field | Function |
|---|---|---|
| `/boafrm/formAtcmdProcess` | `FormAtcmd_Param_Atcmd` | any AT command |
| `/boafrm/formShellCmdProcess` | `FormShellcmd_Param_Shellcmd` | shell command as root, terminated after 20 seconds |
| `/boafrm/formDRPRMonitor` | `DdtcType=1` | signal values |
| `/boafrm/formCpReportMonitor` | `DdtcType=1` | connection state |

- The designations "UL" and "DL" of the web interface are based on the view of the module manufacturer. "UL" is the direction from the air unit to the H30.
- **Queries of the form `AT^DSON…=?` block the web interface** until the module is restarted. The serial port continues to work.
- The first word of a shell command must be a program, because the command is executed with `timeout`. Processes started in the background continue to run.
- Many pages originate from an LTE router and have no function here, for example Wi-Fi, SMS and firewall.

### Temperature

`/proc/driver/comip-thermal` contains the temperature of the module. Only read this file: write access changes the thermal protection.

Observed values: 46–62 °C in normal operation at low power, 72–77 °C on air units without a housing or with a high load.

The clock of the operating system deviates considerably on some modules; 2.4 % was measured on one air unit. Delay measurements must take this into account.

## Automatic power control

The radio systems 20230816 and 20231009 of the **H30** contain the service `lc-oms-install`. It is not present in 20230419 or in air units. It overrides the settings of the user (firmware analysis, confirmed by measurement):

1. About 15 seconds after each start, it sets the transmit power to 27 dBm.
2. With an SNR of at least 20 dB and a distance of up to 50 m, it changes to 10 dBm and 10 / 10 MHz.
3. With an SNR of 9 dB or less, or a distance of 100 m or more, it changes to 27 dBm and 10 / 1.4 MHz. It then terminates, and does not reduce the power again until the next start.

A single unfavourable measurement is sufficient for the third step. Selected bandwidths of 5 or 20 MHz are overwritten.

The service can be deactivated permanently by removing the execute permission of `/system/bin/lc-oms-install`. The file system must be made writable with `/system/bin/mount`; the `mount` command of BusyBox reports success without having an effect. The property `persist.sys.lc.opso` must not be used for this purpose, because it also controls the command services.

## Boot process

1. The ROM of the processor loads the first stage from `mmcblk0boot0`.
2. The first stage initializes the memory and loads U-Boot from sector 0x200 of the same area.
3. U-Boot selects the mode:

| Condition | Mode |
|---|---|
| `misc` contains `boot-recovery`, or a pending update exists | recovery system, with its own kernel |
| restart with the target bootloader | fastboot |
| GPIO0 and GPIO3 connected, or GPIO0 high | factory test mode, with the normal kernel |
| otherwise | normal start |

The prompt of U-Boot on the serial port cannot be reached, because the kernel is started first.

## Fastboot

On the air unit, `adb reboot bootloader` starts fastboot (18d1:4ee0).

- It provides no serial number. The device must be selected by its USB port.
- `flash`, `erase`, `getvar` and `reboot` work. `boot` and `continue` report success without having an effect.
- There is no lock and no signature check.
- **Fault: `flash` writes one sector (512 bytes) more than the size of the file.** A file with the size of its partition therefore overwrites the beginning of the following partition. A complete image of `modemdsp` destroys the beginning of `kernel` in this way, and the module no longer starts. Files must be at least 512 bytes smaller than the partition.

## Download mode

The processor contains a download mode in its ROM. It does not depend on the contents of the memory, and therefore permits recovery when the module no longer starts and offers no USB connection. The method described here additionally requires an intact second bootloader stage (U-Boot).

| | |
|---|---|
| Activation | pin 54 connected to 1.8 V during power-on |
| USB identifier | 1ab7:2100, vendor-specific interface, bulk OUT 0x08, bulk IN 0x81 |
| Behaviour | active for about 3.7 seconds, disconnects for 2.5 seconds, and repeats this as long as the pin is connected |

Protocol (firmware analysis of the manufacturer's tool, tested):

1. One transfer of 1536 bytes: `55`, length of the program (3 bytes, low byte first), 1532 bytes security block.
2. The program for address 0xE0040000 in transfers of 1000 bytes. The ROM sends no response, and starts the program after the last byte.

The header and the first stage in `mmcblk0boot0` have the same structure. The original first stage of the module can therefore be used as the program. No signature check was observed.

A complete procedure, tested on an air unit, is described under [Recovery](../RECOVERY.md#radio-module).

> **Warning:** pin 53 next to pin 54 carries the main supply. A contact between them can destroy the module. Tools and scripts for telephones with the same processor use a different partition layout and must not be used.

## Updates

- Official update packages are installed through the recovery system. It rejects packages for other devices and older versions.
- The modem firmware can also be replaced individually by writing `modemarm` and `modemdsp`, both over the network and over USB. Combinations of R11 with the radio systems 20230419 and 20231009 have been tested.
- The combination of R08 with the radio system 20231009 has not been tested.
