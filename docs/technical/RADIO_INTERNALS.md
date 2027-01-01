# Radio internals

Observations on the internal radio of the H30 and the R30 air unit. They were obtained by measurement and by analysis for interoperability, and apply to modem firmware R08 (2023-03) and R11 (2023-08) and to controller firmware 1.19 of the air unit. This document contains no manufacturer code.

## Structure

Both sides use the same radio module, which runs a small Linux/Android system and a separate modem. The module forwards Ethernet packets between the two sides. The air unit additionally contains a controller chip (AT32F407) for SBUS, serial ports and the SET button.

## Data channels

| Channel | Settings 2023-04 | Settings 2023-10 |
|---|---|---|
| 1 | sticks | sticks |
| 2 | network data and telemetry | telemetry only |
| 3 | – | video and other network data |

Modem R11 assigns IPv4 packets with **source port 14550–14553** to channel 2 and discards them when more than 30 packets are waiting on this channel. For other data the limit is above 800. R08 has no such rule.

| Modem | Settings | Result |
|---|---|---|
| R08 | 2023-04 | works |
| R11 | 2023-10 | works; telemetry is unaffected by video |
| R11 | 2023-04 | telemetry is lost as soon as video is transmitted |
| R11 on both sides, different settings | | the link appears normal until the first load, then no data is transferred |

Example, 10 seconds of telemetry with simultaneous video in link mode Standard:

| Video | R11 with settings 2023-04 | R11 with settings 2023-10 |
|---|---|---|
| none | 452 packets | 428 packets |
| 5 Mbit/s | 332 | 431 |
| 8 Mbit/s | 73 | 432 |
| 10 Mbit/s | 11 | 435 |

H30NG changes the settings of the air unit first, using a script that runs on the air unit itself, because the link is interrupted in the process. The controller follows. If no data arrives afterwards, the previous settings are restored.

## Address table

The modem of the controller maintains a table of MAC addresses and discards packets to unknown destinations. New entries are created **only from ARP and DHCP packets**. The table is empty after a restart. As Android remembers the address of the air unit, it may not send an ARP request for several minutes, and no data is transferred although the link is connected.

H30NG causes both the radio and Android to send ARP requests after every start. Data is then available after about 30 seconds.

## Transmit power

The controller always transmits at the configured maximum. The air unit regulates its power according to the link quality. The received signal strength at the controller is therefore not a measure of link quality. SNR and error rate are suitable for this purpose.

In the radio systems 20230816 and 20231009, controllers contain a service that automatically changes power and bandwidth depending on signal and distance, and thereby overrides the selected settings. H30NG disables this service by removing the execute permission of `/system/bin/lc-oms-install` in the radio. `chmod 755` restores it.

## Frequency ranges

| Band | Standard range |
|---|---|
| 800 MHz | 806.0–825.9 MHz |
| 1.4 GHz | 1428.0–1458.0 MHz |
| 2.4 GHz | 2401.5–2481.4 MHz |

Both sides must have the same ranges. Early air units have a different range at 1.4 GHz.

A downlink of 5 MHz with an uplink of 1.4 MHz does not work: the link remains connected, but data transfer stops. H30NG does not offer this combination.

## Stick channel

With the default settings, the modem forwards only frames of 27 bytes that start with `FC B1` on the serial stick channel. Other frames are discarded without a message. The rule applies in both directions. Plain CRSF is therefore not transmitted, but could be embedded in such frames.

Measured on the SBUS output with a Pixhawk 6X: an update every 10.3 ms on average, 40 ms at most, also with 14 Mbit/s of video.

## Air unit

### Network services

| Address and port | Service |
|---|---|
| 192.168.144.101, UDP 14550 | serial port 0; sent to 192.168.144.100 without a request, then to the most recent sender |
| 192.168.144.101, TCP 14550 | serial port 0; about 2.4 kB/s. Several clients **share** the data |
| 192.168.144.101, UDP/TCP 14551 | serial port 1 |
| 192.168.144.101, UDP 1901 | commands: version, serial speeds, addresses, restart |

There is no authentication, and every client can send to the flight controller.

### Known faults of controller firmware 1.19

- **Serial port 1** sends its data to its own address by default, and thus returns it to the connected device. It is not usable for telemetry.
- **SBUS:** new channel values are copied into the buffer while it is being transmitted. In rare cases, a channel then contains a combination of the old and the new value.
- **Failsafe:** the last values are repeated, and the failsafe flag is set after 2.2 to 2.8 seconds. The "frame lost" flag is not used.
- The firmware has no commands for failsafe values, channel order or SBUS settings.

## Pairing

After the SET button has been pressed, the air unit listens on all bands with a general pairing key that is identical for all devices, and waits two minutes for an individual key. The general key is contained in the source code of H30NG, because pairing is not possible without it. Individual keys are never displayed or logged by H30NG.

## Notes for developers

- Never send queries of the form `AT^DSON…=?` through the web interface of the radio. They block it.
- Do not use `AT+CFUN` tests as a substitute for a complete restart: the behaviour of the address table differs.
- Do not copy the partitions for calibration, keys and user data from one radio to another.
