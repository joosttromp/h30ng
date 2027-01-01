# Radio link

This document describes the behaviour of the modem and its settings. For the hardware and the operating system of the module, see [Radio module](RADIO_MODULE.md). For measured data rates, see [Radio performance](RADIO_PERFORMANCE.md).

The direction from the air unit to the H30 is referred to as **down**, the direction from the H30 to the air unit as **up**.

## Data channels

The modem transmits the data in three channels with decreasing priority.

| Channel | Settings 2023-04 | Settings 2023-10 |
|---|---|---|
| 1 | sticks (`UAV_COMM`) | sticks |
| 2 | all network data (`LMI40`) | telemetry only |
| 3 | – | video and other network data |

The channel for network data uses the acknowledged mode, in which lost data is repeated. The stick channel does not.

### Allocation of the data channels

Modem R11 contains a rule that is absent in R08 (firmware analysis, confirmed by measurement):

- IPv4 packets (TCP and UDP) with a **source port of 14550 to 14553** are always assigned to channel 2.
- They are discarded when more than 30 packets are waiting on this channel. For other data, the limit is above 800.

If the video is also transmitted on channel 2, it displaces the telemetry. The settings of 2023-10 therefore assign network data to channel 3.

| Modem | Settings | Result |
|---|---|---|
| R08 on both sides | 2023-04 on both sides | works |
| R11 on both sides | 2023-10 on both sides | works; telemetry is not affected by video |
| R11 on both sides | 2023-04 on both sides | telemetry is lost from about 5 Mbit/s of video |
| R11 on both sides | different | the link appears normal; data transfer stops after the first load, or data arrives in intervals of many seconds |
| R08 and R11 mixed | 2023-04 | works, with considerably reduced uplink speed at 1.4 MHz |
| R08 | 2023-10 | not tested |

Each side uses its own table. **The modems do not detect a difference between the two sides.**

Telemetry packets received in 10 seconds, with simultaneous video (10 / 1.4 MHz, 60/40, R11):

| Video | Settings 2023-04 | Settings 2023-10 |
|---|---|---|
| none | 452 | 428 |
| 5 Mbit/s | 332 | 431 |
| 8 Mbit/s | 73 | 432 |
| 10 Mbit/s | 11 | 435 |
| 14 Mbit/s | – | 439 |

### Differences between the default settings

| Setting | 20230412, 20230419 | 20230816 | 20231009 |
|---|---|---|---|
| Channel of the network data | 2 | 2 | **3** |
| Acknowledged mode | channel 2 | channel 2 | **channel 3** |
| Dynamic bandwidth | off | **on** | on |
| Range at 1.4 GHz | 1427.9–1447.8 MHz | **1428.0–1458.0 MHz** | 1428.0–1458.0 MHz |
| Second value of `DSONBTS`, probably the maximum distance in km | 30 | **50** | 50 |

## Stick channel

The stick data passes directly from the serial port of one module to the serial port of the other (115200 baud). The operating system of the modules is not involved.

- With the default setting (`DSONURBC` 0), the modem forwards **only frames of 27 bytes that begin with `FC B1`**. Other data is discarded without a message. The type byte and the checksum are not verified. This applies to R08 and R11 and to both directions (firmware analysis).
- With `DSONURBC=1,<bytes>,<ms>`, all data is collected and forwarded (firmware analysis, not tested).
- Unmodified CRSF is therefore not transmitted. It could be embedded in frames of the required form; at 100 frames per second, about 2 kB/s would be available. Whether the electrical connections for the direction from the air unit to the H30 exist on both boards is not known.
- The stick data arrived at an average interval of 10.3 ms and a maximum interval of 40 ms, also with 14 Mbit/s of video.
- If the network data does not function because of different channel settings, the sticks are not affected.

## Commands

The commands are accepted through the serial port ttyMSM2 of the H30, the web interface and the ports 5051 and 5052. The modem firmware contains 123 commands of its own; the following are relevant.

"Restart" means that the setting becomes active after `AT+CFUN=0` and `AT+CFUN=1`, or after a restart of the module with `AT^POWERCTL=1`.

### Link

| Command | Values | Function |
|---|---|---|
| `DDTC` | 0 automatic, 1 central node, 2 access node | role; restart |
| `DAPI` | text of up to 64 characters | pairing key |
| `DAOCNDI` | 01 = 800 MHz, 04 = 1.4 GHz, 08 = 2.4 GHz; `0D,,xx` = all except xx | frequency band; restart. The air unit follows automatically |
| `DSONSBR` | band, from, to, … | permitted ranges in steps of 0.1 MHz; band 64 = 2.4 GHz, 65 = 800 MHz, 66 = 1.4 GHz |
| `DRPS` | frequency, bandwidth, "power" | stored values |
| `DRPC` | as above | current values; not stored |
| `DSSMTP` | "power" | maximum power of the air unit |
| `DSONSSB` | down 0–5, up 0–5 | bandwidth: 0 = 1.4, 1 = 3, 2 = 5, 3 = 10, 5 = 20 MHz |
| `DSTC` | 0–3 | airtime up : down = 2:3, 3:2, 4:1, 1:4 |
| `DFHC` | 0, 1 | frequency hopping |
| `DLF` | 1, frequency | fixed frequency |
| `DSFNF` | number, frequencies | own list of up to 32 hopping frequencies (firmware analysis) |
| `DSONMCS` | 0 or 1, 0–27 | fixed modulation |
| `DCIAC` | 0–3 | encryption: none, SNOW 3G, AES, ZUC |
| `DSONTDL` | 0, 1 | distance level; with 1 (default), only the airtime values 0 and 3 are permitted |
| `DSONAC` | 0–2, 255; default 2 | antenna configuration; meaning of the values not known |
| `DSLP` | 0 or 1, 0 or 1 | power saving |
| `DSONCTX` | several | **continuous transmission for tests; do not use** |

- The power must be stated in quotation marks. Without them, a chained command is terminated with an error and can leave the transmitter switched off; `AT+CFUN=1` restores it.
- With modem R11, a new bandwidth becomes active only after the transmitter has been switched off and on. Without this step, the command is confirmed, but the previous width remains.
- `DSONSSB` is ignored if the bandwidth in `DRPS` has a different value. Both must be set.

### Data

| Command | Values | Function |
|---|---|---|
| `DPDBC` | channel, device | assignment of a device to a data channel, for example `3,"LMI40"` |
| `DUBR` | 1200–4000000 | baud rate of the serial stick port |
| `DSONURBC` | 0 or 1, 1–5000, 10–1000 | collection of serial data: on, bytes, time |
| `UARTSEND` | "address:text" | text message to the serial port of one device; used for pairing |

### Several devices (firmware analysis, not tested)

| Command | Function |
|---|---|
| `DSONSWLS`, `DSONSWLM` | list of permitted devices by serial number |
| `DSONUSN` | own serial number |
| `DIPAN` | addresses of the connected devices |
| `DSONQIP` | address of one access node |

The central node forwards data between the connected devices. Two air units, or a second H30 as an additional receiver, are therefore conceivable. As all devices of a type have the same addresses, the addresses would have to be changed first.

### Measured values

`AT^DAPR=1` (H30) and `AT^DRPR=1` (air unit) activate a report every second, with one line per antenna; `=2` requests a single report. The values are, in this order: address, antenna, RSSI, frequency, RSRP, RSRQ, SNR, distance in m, transmit power of the reporting device, bytes down and up, error rate, total error rate, modulation (MCS), blocks, channel quality (CQI), highest and lowest SNR within 10 seconds. The last value indicates the amount of serial data, and is 0 when no stick data is transmitted.

`DACS` reports the connection state.

- **RSRP on the H30 is not a measure of the link quality**, because the air unit adjusts its power. SNR and error rate are suitable.
- The distance is imprecise: 30 m was displayed at less than 1 m.

## Special functions

`AT^DSONSSF=<function>,<0 or 1>`

| Function | Meaning | Default |
|---|---|---|
| 0 | acknowledgements in normal order | off |
| 1 | access to an external network | off |
| 2 | power saving during reception (DRX) off | on |
| 3 | reduced latency | off |
| 4 | low power consumption | off |
| 7 | different scheduling of the time slots; the H30 retains its role after the loss of the link | on |
| 9 | dynamic bandwidth: the H30 changes the channel width according to the load | depends on the version |
| 5, 6, 8 | no use found in the firmware | off |

No effect of the dynamic bandwidth was measured at a short distance. The H30 tool of the manufacturer switches it off when 5 MHz is selected.

## Stored settings

The settings are stored in `/data/leadcore/nvram/` in the files `nvram_sysconfig_ma.bin`, `_ba.bin` and `_da.bin`. The first is the active file; the others are copies, which the modem does not necessarily update. The default values are in `/system/etc/nvram/`.

| Address | Contents | Command |
|---|---|---|
| 0xC370 | pairing key | `DAPI` |
| 0xC394 | role | `DDTC` |
| 0xC398 | frequency band | `DAOCNDI` |
| 0xC3AC | list of frequencies | |
| 0xC3F0 | bandwidth | `DRPS`, `DSONSSB` |
| 0xC3F2 | airtime | `DSTC` |
| 0xC3F3 | encryption | `DCIAC` |
| 0xC3F8 | acknowledged mode per channel | – |
| 0xC404 | maximum power, own | `DRPS` |
| 0xC406 | maximum power, air unit | `DSSMTP` |
| 0xC408 | baud rate of the stick port | `DUBR` |
| 0xC40E | frequency hopping | `DFHC` |
| 0xC410 | special functions, one bit each | `DSONSSF` |
| 0xC414 | frequency ranges | `DSONSBR` |
| 0xC458 | distance and product type | `DSONBTS`, read only |
| 0xC467 | collection of serial data | `DSONURBC` |
| 0xC470–0xC473 | device list, distance level, work mode, antennas | |
| 0xC477 | channel of the network data | `DPDBC` |
| 0xC47C | fixed modulation | `DSONMCS` |
| 0xC480 | fixed frequency | `DLF` |

The files contain no checksum. The value at 0x97D4 is a counter.

## Transmit power

- The H30 always transmits at its configured maximum.
- The air unit adjusts its power to the link quality. At a short distance, values between −28 and +7 dBm were reported, although 14 dBm was permitted.
- Air units reported 15 to 22 dBm in one arrangement in which the limit was 14 dBm. Whether the limit of the air unit is always observed has not been conclusively determined.
- The settings of the H30 are overridden by the manufacturer's service on some versions. See [Automatic power control](RADIO_MODULE.md#automatic-power-control).

## Frequency ranges

| Band | Range |
|---|---|
| 800 MHz | 806.0–825.9 MHz |
| 1.4 GHz | 1428.0–1458.0 MHz; older settings 1427.9–1447.8 MHz |
| 2.4 GHz | 2401.5–2481.4 MHz |

**Both sides must have the same ranges.** The H30 selects the channel without considering the range of the air unit. With different ranges at 1.4 GHz, no link is established on some channels, and never with 20 MHz. A change of the modem firmware does not change the range.

The band is stored per device and becomes active after a restart. The channel changes with every start when frequency hopping is active.

## Encryption

Encryption is **off by default**. The pairing key only determines which devices may connect. When encryption is selected on the H30, the air unit adopts it when it connects. AES caused no reduction of the data rate. Whether the data is actually encrypted has not been verified with a receiver.

## Address table

The modem of the H30 maintains a table that assigns MAC addresses to the connected devices (firmware analysis, confirmed by measurement):

- **Packets to unknown addresses are discarded.**
- Entries are created from ARP and DHCP packets only. Other packets only extend the lifetime of an existing entry (2 hours).
- The table is empty after each restart.

Android remembers the address of the air unit, and possibly does not send an ARP request for several minutes. **During this time, no data is transferred although the link is connected.** Delays of up to 3 minutes were observed. An ARP request from both the radio module and Android ends this state immediately.

## Pairing

### Principle

A link requires the same key on both sides. A new air unit receives an individual 16-digit key as follows:

1. The H30 selects the general key `8888888888888888`, which is identical for all devices.
2. The SET button of the air unit starts the pairing mode. The air unit saves its current key temporarily, activates all bands, and also selects the general key.
3. After the connection, the H30 transmits the individual key to the controller of the air unit: UDP port 1901, command C2; the response is "OK".
4. Both sides restart the transmitter with the individual key.

The air unit waits for the individual key for 120 seconds, and then returns to its previous key.

Observed duration: 19 to 82 seconds until the first connection, and 4 to 130 seconds until the connection with the individual key.

An H30 can be connected to an air unit that is already paired by transferring the key only. The SET button is not required for this.

### Restrictions

- While pairing is in progress, any H30 with the general key can connect. The procedure should be carried out without other systems nearby.
- If the air unit is switched off during the waiting time, its previous key is lost, because it exists in the working memory only (firmware analysis). Pairing must then be repeated.
- **Pairing is not blocked in flight.** The SBUS output stops as soon as the pairing mode starts (firmware analysis).
- The H30 tool of the manufacturer (version 3.9.4.3) limits the entire procedure to 2 minutes, even if the individual key has already been accepted. It then restores the previous key on the H30 only, and the two devices no longer match.
- The module manufacturer provides its own pairing method (`MATCH_KEY`), which is not used on these devices.
