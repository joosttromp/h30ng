# Air unit R30

Board version V1.2. The board contains the [radio module](RADIO_MODULE.md), a controller chip and an Ethernet switch.

## Structure

| Component | Part | Task |
|---|---|---|
| Radio module | CX6602N | radio link, 192.168.144.10 |
| Controller | Artery AT32F407RCT7, 256 KB flash, LQFP64, 8 MHz crystal | SBUS, serial ports, pairing; 192.168.144.101 |
| Network chip of the controller | Davicom DM9161 | 100 Mbit/s |
| Switch | IC+ | connects the radio module, the controller and both network ports |

The controller is connected to the radio module by the network and by two serial connections: one for the stick data, one for AT commands.

## Connectors

The pins are listed in the order of the labels on the board. RX and TX are named from the perspective of the air unit.

### Side with the power connector

| Connector | Pins | Label | Controller |
|---|---|---|---|
| Serial port 0 | RX, TX, GND | RX7, TX7, G | UART7: PB3, PB4 |
| Serial port 1 | RX, TX, GND | RX1, TX1, G | USART1: PA10, PA9 |
| Reserved | not connected (3 pins) | NC | – |
| SBUS and power | SBUS, GND, VIN, VIN, GND, GND | SBUS, G, VIN, VIN, G, G | UART4 TX: PC10, through an inverter |

- **The supply voltage of up to 72 V is two pins away from the SBUS signal.** VIN must never be connected to a flight controller.
- On the two serial connectors, GND is the pin that is closest to the SBUS connector. On the SBUS connector, SBUS is the pin that is closest to the serial connectors.
- The serial ports use 3.3 V.
- SBUS is an output only.

### Side with the network connectors

| Connector | Pins | Label |
|---|---|---|
| Network 0 | RD−, RD+, TD−, TD+ | R0, T0 |
| Network 1 | RD−, RD+, TD−, TD+ | R3, T3 |
| Binding | KEY, LED, GND | KEY, LED, G |

KEY probably has the same function as the SET button.

### Other connections

| Connection | Function |
|---|---|
| USB-C | USB interface of the **radio module**, not of the controller; ADB and firmware updates |
| MMCX (2) | antennas, main and secondary |
| Lower button beside the radio module | reset of the radio module (manual) |
| Upper button beside the radio module | no effect on the radio module; probably reset of the controller |

### Lights

| Display | Meaning |
|---|---|
| red | supply present |
| red and blue flashing | pairing |
| green or white | connected |

## Test pads

| Pads | Function | Basis |
|---|---|---|
| G, V, C, D | debug port (SWD) of the controller: ground, supply, clock, data | tested |
| R, T, G | USART6 of the controller. R = PC7, input of the stick data; T = PC6, output, not used by the original firmware | firmware analysis, photographs |
| G, R4 | R4 = PC11, input of UART4, not used by the original firmware | tested |
| G, T0, R0 | probably the serial console of the radio module | assumption |
| SDA, SCL, GND | control bus of the switch | assumption |
| 1.8V, 2.85V, DP, DM | supplies and USB of the radio module | 1.8 V tested, others manual |

**No signal may be applied to pad R**, because the radio module transmits the stick data on this line.

## Serial ports of the controller

| Port | Pins | Use in the original firmware |
|---|---|---|
| USART1 | PA9, PA10 | serial port 1; start message of the firmware |
| USART2 | PA2, PA3 | not available, PA2 is used by the network |
| USART3 | PB10, PB11 | not available, PB11 is used by the network |
| UART4 | PC10, PC11 | SBUS output; the input is free |
| UART5 | PC12, PD2 | radio module, AT commands, 115200 baud (assumption) |
| USART6 | PC6, PC7 | radio module, stick data, 115200 baud; the output is free |
| UART7 | PB4, PB3 | serial port 0 |
| UART8 | PC2, PC3 | not used, **but not available**, see below |

**PC2 (pin 10) is not free**, although the firmware does not use it. When the pin has a high level, even through the internal pull-up resistor only, the connection between the network chip and the switch fails. A serial output at rest has a high level, and UART8 can therefore not be used. The cause on the board is not known. PC3 (pin 11) has no such effect.

**UART4** can be used in both directions: input at pad R4, output before the SBUS inverter. 420,000 baud was verified in both directions. SBUS is not available in this case. In an experiment, a modified firmware converted the received stick frames into CRSF frames at this port: 12,540 frames in 125 seconds, 100.3 per second, without errors, longest gap 24 ms.

## Notes on repairs and modifications

- The connection between the network chip DM9161 and the switch is sensitive. Two thin wires that were routed across this area caused the 100 Mbit/s connection to fail about 0.8 seconds after it had been established, in an endless loop. The controller was then no longer accessible, although it worked. Wires must be kept away from this area.
- **PC8 is the reset line of the network chip** (low for 2 ms, then high). Without this pulse, the network remains inactive after power-on. The chip has the address 0 and is connected by RMII.
- The controller supplies the clock of 50 MHz for the network chip on pin PA8. A halted or erased controller therefore also has no network connection.
- On one air unit, the SBUS inverter (component marked B13H) had a resistance of about 400 Ω to ground at its output. The SBUS voltage reached only 0.3 V, while all other functions were normal. A missing SBUS signal with a functioning link can therefore indicate this fault.
- Without a housing or heat sink, the radio module reached 77 °C on the bench. Active cooling is recommended in this case.
- Connect a powered USB serial adapter to the air unit only after the supply has been switched on. Otherwise it supplies the controller through the signal lines.

## Firmware of the controller

This section describes the original firmware. H30NG includes a [replacement](../RADIO.md#air-unit-firmware). It uses the same commands, and reports its version as "H30NG x.y".

| | |
|---|---|
| Known versions | 1.9, 1.13, 1.14, 1.16, 1.19 |
| Examined version | 1.19 |
| Clock | 200 MHz |
| Structure | endless loop without an operating system, with a timer interval of nominally 1 ms |
| Watchdog | about 1.2 seconds |

### Memory

| Address | Contents |
|---|---|
| 0x08000000–0x0800FFFF | bootloader, version 1.0 |
| 0x08010000 | firmware (about 64 KB) |
| 0x0803F800 | settings, one page without a copy or checksum |

- The settings are stored by erasing and rewriting the page. They can be lost if the supply is interrupted at this moment.
- At the first start, the firmware sets an option of the chip for 224 KB of working memory, and restarts.

### Read protection

The controllers are delivered with **active read protection**. The debug port remains available, but provides no access to the flash memory. **When the protection is deactivated, the chip erases its entire flash memory, including the bootloader.** The bootloader is not part of any update file. The protection must therefore not be deactivated without a verified copy of the memory.

While the protection is active, a connected debugger also interrupts the running program until the next power-on. Programs that run on the controller itself can read the flash memory.

A complete restoration (bootloader, firmware and settings) with a debug probe was carried out successfully.

### Sticks and SBUS

- Input: frames `FC B1 16` with 16 channels and a checksum, 100 per second. Frames with an incorrect checksum are ignored.
- Output: SBUS, 100,000 baud, 8E2, inverted, 16 channels. Measured interval 10.3 ms on average and 3.8 to 40 ms in individual cases. The nominal interval in the firmware is 7 ms.
- After power-on, SBUS remains silent until the first valid stick frame has arrived. The same applies after pairing has been started.

### Failsafe

| Time after the last stick frame | Behaviour |
|---|---|
| 0 to 2.2–2.8 s | the last values are transmitted without any indication |
| afterwards | the last values are still transmitted, with the failsafe flag set |
| return of the link | the flag is cleared with the first valid frame |

- The firmware specifies 1.5 seconds. The measured time is longer, probably because the internal timer interval is not exactly 1 ms. The same deviation explains the SBUS interval.
- The "frame lost" flag is never set.
- **A flight controller must evaluate the failsafe flag.** Failsafe detection by a missing signal or a low throttle value does not respond.
- Failsafe values and the time cannot be configured. There is also no command for the channel order.

### Serial ports and network services

| Service | Behaviour |
|---|---|
| UDP 14550 | serial port 0. Data is sent to 192.168.144.100 without a request, afterwards to the address from which a packet was last received, always to port 14550 |
| TCP 14550 | serial port 0. One connection per address. Several clients share the data: each one receives a part |
| UDP 14551, TCP 14551 | serial port 1 |
| UDP 1901 | commands and firmware updates |
| UDP broadcast, port 5206 | message when more data arrives from the network than a serial port can transmit |

- UDP reaches the full data rate of the serial port (11.4 kB/s at 115200 baud). **TCP reaches only about 2.4 kB/s** and discards the remaining data. A complete parameter download took 5.4 seconds over UDP, and was incomplete over TCP.
- TCP and UDP each receive a complete copy of the data of serial port 0.
- There is no authentication. Every connected device can transmit to the flight controller.

**Serial port 1 is not usable for telemetry.** Its default destination address is its own address. The controller therefore receives its own packets and returns them to the connected device. In this state, neither UDP nor TCP clients receive data. A TCP connection that is established before the first data transfer works with considerable gaps, and cannot be restored after it has been closed. The fault was reproduced on two air units.

### Commands

Packets to UDP port 1901: the text `fengyingdianzi:`, command, length, data, checksum (exclusive OR).

| Command | Data | Function |
|---|---|---|
| A1 | `IP:0` or `IP:1` | read the address of the controller or the radio module |
| A2 | as above, with address | set the address |
| B1, B2 | `UART`, or 2 bytes | read, set the baud rates of the serial ports |
| C1 | | accepted without effect |
| C2 | 16 digits | pairing key; accepted during pairing only |
| D1 | `0` or `1` | restart the controller or the radio module |
| E1 | `UPGRADE` | start the update mode |
| E2 | block number (4 bytes), 128 bytes | data block |
| E3 | CRC-16/XMODEM | completion |
| F1 | `VERSION` | version |

- Requests are occasionally answered with "NO" or not at all. They must be repeated.
- During the first seconds after an update, the bootloader responds and reports version 1.0.
- An update comprises 509 blocks and takes about 13 seconds.
- The firmware image is not signed. The bootloader verifies only the checksum of the transfer and the first word of the program.
- **Update mode without a functioning firmware:** hold the SET button while the supply is switched on. The bootloader then remains active until the next power-on (tested).

### Pairing button

The button must be held until the light flashes red and blue. The firmware specifies 2000 intervals of the internal timer (nominally 2 seconds); about one second was noted in practical tests. The procedure is described under [Pairing](RADIO_LINK.md#pairing).
