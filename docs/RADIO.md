# Internal radio and air units

H30NG supports the internal radio of the H30 and the Skydroid R30 air unit. The H30 tool of the manufacturer is not required. Do not use both at the same time.

## Requirements

- Internal radio switched on (**Link** page).
- Ethernet set to **Skydroid radio** (**Network** page). The radio is connected through the internal Ethernet network.
- Antennas connected to both sides, suitable for the selected band.

After switching on, the radio requires about 30 seconds, in some cases up to a minute.

## Pairing

1. If the current pairing is to be kept, open **Air units** and save it.
2. Switch on the air unit near the controller.
3. Select **Pair > Start pairing**.
4. Hold the **SET** button of the air unit for 2 to 3 seconds, until its light flashes red and blue.
5. Wait for the confirmation. This can take several minutes.

Cancelling restores the previous pairing. Saved air units can be selected later without the SET button. One air unit is connected at a time.

## Settings

**Link > Advanced** opens the **Internal radio** page:

![Internal radio page with a connected air unit](images/radio.png)

| Setting | Options | Remark |
|---|---|---|
| Band | 800 MHz, 1.4 GHz, 2.4 GHz (default) | the air unit follows automatically |
| Maximum power | 25, 50, 100, 200, 500 mW | the controller always transmits at this power; the air unit adjusts its own power to the link, up to 500 mW |
| Link mode | Standard, More video, Long range | presets for bandwidth and airtime |
| Downlink bandwidth | 3, 5, 10, 20 MHz | video and telemetry |
| Uplink bandwidth | 1.4, 3, 5, 10, 20 MHz | sticks and commands |
| Airtime | 60/40, 80/20 | downlink/uplink |
| Frequency hopping | on (default), or one fixed frequency | |
| Encryption (AES) | on, off | the air unit follows automatically |

**You are responsible for using only frequencies and power levels that are permitted at your location.** The app does not check this.

Most changes interrupt the control link for a few seconds, and a restart of the radio interrupts it for about a minute. Never change radio settings in flight.

### Data rates

Measured at 2.4 GHz with modem R11 on both sides, at a distance of less than 1 m:

| Link mode | Bandwidth down / up | Airtime | Downlink | Uplink |
|---|---|---|---|---|
| Standard | 10 / 1.4 MHz | 60/40 | 13–17 Mbit/s | 0.5 Mbit/s |
| More video | 20 / 5 MHz | 80/20 | 27–32 Mbit/s | 1.4 Mbit/s |
| Long range | 5 / 3 MHz | 60/40 | 8 Mbit/s | 2.2 Mbit/s |

At 800 MHz, Standard uses an uplink of 3 MHz.

Leave a margin for video. In Standard, a video stream of at most 14 Mbit/s is recommended: when the link is saturated, video packets are lost and the delay of network traffic increases to about 0.5 seconds. Sticks and telemetry use separate data channels and remained unaffected in these tests.

These values do not predict the range. Range and behaviour at a weak signal have not been measured.

## Sync radio settings

Both radios must use the same allocation of data channels, and modem R11 requires a newer allocation than R08. Otherwise telemetry is lost as soon as video is transmitted, or no data arrives although the link is connected.

H30NG checks this continuously. **Sync radio settings** is enabled when a correction is required, and the reason is shown below the buttons:

| Message | Meaning |
|---|---|
| Radio settings mismatch | the two radios use different data channel allocations |
| Data channel allocation outdated | the modem firmware requires a newer allocation |
| Data link fault | data is delayed or missing although the signal is good |
| Frequency ranges outdated | a permitted frequency range differs from the current standard |

The synchronization takes about one minute. Both radios restart. Keep both switched on. An existing connection is sufficient, no cable is needed.

## Modem updates

Use the same modem version on the controller and the air unit. Different versions reduce the uplink speed considerably. R11 (2023-08) is recommended.

H30NG does not include radio firmware. **Update from file…** accepts:

- the update package of the manufacturer (.zip), or
- a full copy of the storage of a radio with this version (`mmcblk0`, also compressed as .gz).

Only versions known to H30NG are accepted, verified by checksum. If the controller already has R11, the air unit can be updated from the controller without a file.

1. Charge the controller to at least 20 %.
2. For the air unit: connect its USB-C port to the USB-A port of the controller. The air unit is never updated over the radio link. If another app requests access to the USB device, deny it.
3. Open **Link > Advanced > Radio firmware** and select the update.
4. Do not switch off either device or disconnect the cable. The update takes about 2 minutes and is verified before the restart.

The installed version is saved first. The settings are synchronized automatically afterwards. When updating over USB, connect only the air unit that is paired.

## Air unit firmware

The controller of the air unit has its own firmware, separate from the modem. H30NG includes a replacement:

| | Original firmware 1.19 | H30NG firmware |
|---|---|---|
| Output to the flight controller | SBUS | SBUS, CRSF on serial port 1, or CRSF on the NC connector |
| CRSF telemetry from the flight controller | – | yes, shown on the **Telemetry** page |
| Link quality for the flight controller | – | yes, with CRSF |
| SBUS failsafe flag after loss of the link | 2.2–2.8 s | 0.5 s; "frame lost" flag from about 30 ms |
| Serial port 1 | not usable for telemetry | the same function as serial port 0 |
| Several programs on one serial port (TCP) | each one receives a part of the data | each one receives all data, up to 4 connections per port |
| Changes while the aircraft is armed | possible | refused, when MAVLink is connected to a serial port |

The firmware is at an early stage: it has been tested on two air units on the bench, not in flight. The SBUS output, and serial port 1 as a second serial port, have been tested in simulation only.

**Installation:** **Link > Advanced > Air unit firmware > Install**. The firmware is sent over the radio link in about 25 seconds. Requirements: a good signal, and an aircraft that is not armed. The flight controller receives no sticks during the update. Settings and pairing are kept. If the update is interrupted, start it again.

**Return to the original firmware:** **Original from file…** accepts the file of version 1.19, verified by checksum. H30NG does not include it.

If the air unit no longer responds: switch it off, hold **SET**, switch it on, and release the button after about 3 seconds. The air unit is then in its update mode and accepts an installation over the radio link or a network cable. After such an installation, switch it off and on once.

### Received by the air unit

With the H30NG firmware, this card shows the control link as the air unit receives it:

| Value | Meaning |
|---|---|
| Link quality | stick frames that arrived in the last second, in percent |
| Antenna 1, 2, SNR | signal at the air unit |
| Longest gap between stick frames | normal: 20 to 30 ms. With the time of day when it is longer than 100 ms |
| Gaps over 100 ms | number of interruptions since the counters were reset or the air unit was switched on |

A flight controller usually reports a loss of the sticks after an interruption of 0.5 to 1 second. Gaps over 100 ms at a short distance indicate a problem with the antennas or interference.

## Air unit connections

View on the connectors in the order printed on the housing. RX and TX are named from the perspective of the air unit.

| Connector | Pins | Use |
|---|---|---|
| Serial 0 | RX, TX, GND | flight controller telemetry (MAVLink) |
| Serial 1 | RX, TX, GND | with the H30NG firmware: CRSF, or a second serial port. **Not usable for telemetry** with the original firmware 1.19 |
| NC | no connection; with wires added inside the air unit: RX, TX, GND | CRSF with the H30NG firmware |
| SBUS + power | SBUS, GND, VIN, VIN, GND, GND | stick output (send only); supply 7.2–72 V |
| Network 0, 1 | RD−, RD+, TD−, TD+ | camera or companion computer |
| Binding | KEY, LED, GND | external SET button and light |

> **The supply voltage is two pins away from the SBUS signal.** Never connect VIN to a flight controller. Verify the pin assignment with a multimeter before connecting anything.

**Telemetry:** set serial port 0 on the **Internal radio** page and the port of the flight controller to the same baud rate. 115200 is recommended.

**Flight controller output:** this choice on the **Internal radio** page requires the [H30NG firmware](#air-unit-firmware). With the original firmware the buttons are disabled and the output is always SBUS. Only one output is active at a time; the change takes effect immediately and is kept.

| Output | Connector | Flight controller |
|---|---|---|
| SBUS | SBUS | an input for SBUS (inverted signal), 16 channels |
| CRSF serial 1 | serial 1, no modification required | a serial port with the CRSF protocol; cross RX and TX |
| CRSF NC plug | NC, wires required inside the air unit | as above |

> **Never connect SBUS that is not inverted to ArduPilot.** While SBUS is selected, the TX pin of a modified NC connector carries the SBUS signal before the inverter. ArduPlane 4.7.3 recognized this signal as SBUS, but interpreted it with the wrong polarity: it reported a functioning receiver with random stick values, including full deflections. SBUS has no checksum that would prevent this. Use CRSF on this connector. This signal is only suitable for flight controllers on which the inversion of the input can be switched off.

**ArduPilot with CRSF:** set `SERIALx_PROTOCOL` of the port to 23. Setting bit 8 (value 256) of `RC_OPTIONS` increases the rate of the telemetry: about 10 additional messages per second instead of one value per second. Verified with ArduPlane 4.7.3. For a smooth attitude display, MAVLink on serial port 0 is better suited.

QGroundControl receives the telemetry automatically on UDP port 14550.

## Failsafe

**With the H30NG firmware:** SBUS repeats the last values, sets "frame lost" after about 30 ms and the failsafe flag after 0.5 s. CRSF stops transmitting. ArduPilot reported the loss within about 1 second. After a complete interruption, the radios needed about 25 seconds to reconnect.

**With the original firmware 1.19:**

- When the link is lost, the air unit **continues to send the last stick values** and sets the SBUS failsafe flag after 2.2 to 2.8 seconds.
- The flight controller must respond to this flag. A failsafe based on a missing signal or a low throttle value is not triggered.
- The failsafe values cannot be configured in the air unit.
- While a stick is moving, a single incorrect channel value can occur in rare cases. This was observed about three times in five minutes of stick movement.

Verify the failsafe with the propellers removed. See [Safety](LIMITATIONS.md#before-the-first-flight).

## Troubleshooting

| Symptom | Action |
|---|---|
| "The radio does not respond" | wait one minute; check that Ethernet is set to Skydroid radio |
| Air unit connected, no telemetry | check the baud rate on both sides and the crossed RX/TX lines; run **Sync radio settings** if it is enabled |
| Telemetry stops when video starts | run **Sync radio settings** |
| Low uplink speed | compare the modem versions under **Radio firmware** |
| Air unit no longer starts after a firmware change | see [Recovery](RECOVERY.md#radio-module) |
