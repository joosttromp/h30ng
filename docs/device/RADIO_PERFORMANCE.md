# Radio performance

## Test conditions

Modem R11 on both sides, distance of less than 1 m, power limit 25 mW, frequency hopping. The values indicate the capacity of the link, **not its range**. Range and behaviour with a weak signal have not been measured.

Each value is a single measurement of 5 to 9 seconds. Two values represent two measurements. Differences of less than 20 % are not significant. The measurement at 2.4 GHz used a different air unit and different antennas from those at 1.4 GHz and 800 MHz.

## Data rates

One-way UDP data rate in Mbit/s. "Down" is the direction from the air unit to the H30. The airtime is stated as down / up.

| MHz down / up | Airtime | 2.4 GHz down | 2.4 GHz up | 1.4 GHz down | 1.4 GHz up | 800 MHz down | 800 MHz up |
|---|---|---|---|---|---|---|---|
| 3 / 1.4 | 60/40 | 4.2–4.3 | 0.53–0.54 | 4.41 | 0.54 | 1.78–1.12 | 0.55–0.53 |
| 3 / 3 | 60/40 | 4.2–4.4 | 2.14–2.15 | 4.43 | 2.17 | 4.37 | 2.2 |
| 5 / 1.4 | 60/40 | no data | no data | no data | no data | no data | no data |
| 5 / 3 | 60/40 | 8.0–8.0 | 2.15–2.17 | 8.05 | 2.17 | 8.02 | 2.2 |
| 5 / 5 | 60/40 | 7.3–7.9 | 3.85–3.88 | 7.96 | 3.94 | 8.02 | 3.93 |
| 10 / 1.4 | 60/40 | 13.3–16.6 | 0.54–0.54 | 16.77 | 0.56 | 3.85–4.32 | 0.54–0.54 |
| 10 / 3 | 60/40 | 15.5–16.1 | 2.22–2.15 | 16.57 | 2.24 | 16.69 | 2.27 |
| 10 / 5 | 60/40 | 15.3–16.6 | 3.84–3.98 | 16.49 | 3.94 | 16.66–16.22 | 3.94–4.03 |
| 10 / 10 | 60/40 | 15.4–16.5 | 8.04–7.32 | 16.75 | 8.5 | 15.4 | 8.62 |
| 20 / 1.4 | 60/40 | 17.7–14.2 | 0.55–0.53 | 25.66 | 0.55 | 11.49–12.71 | 0.55–0.54 |
| 20 / 3 | 60/40 | 18.0–25.5 | 2.18–2.15 | 25.93 | 2.26 | 25.91 | 2.14 |
| 20 / 5 | 60/40 | 19.6–24.7 | 3.93–3.88 | 25.62 | 3.89 | 25.88 | 3.9 |
| 20 / 10 | 60/40 | 17.6–16.9 | 8.61–8.57 | 25.64 | 8.58 | 24.83 | 8.41 |
| 20 / 20 | 60/40 | 18.9–24.8 | 13.75–13.83 | 25.32 | 13.78 | 24.98 | 13.7 |
| 3 / 1.4 | 80/20 | 6.2–5.9 | 0.10–0.10 | 6.2 | 0.1 | 5.8 | 0.1 |
| 3 / 3 | 80/20 | 5.8–5.5 | 0.79–0.73 | 6.22 | 0.79 | 6.24 | 0.76 |
| 5 / 1.4 | 80/20 | no data | no data | no data | no data | no data | no data |
| 5 / 3 | 80/20 | 11.2–11.1 | 0.78–0.73 | 11.25 | 0.74 | 11.26 | 0.74 |
| 5 / 5 | 80/20 | 10.6–11.1 | 1.43–1.48 | 11.14 | 1.44 | 11.22 | 1.46 |
| 10 / 1.4 | 80/20 | 22.8–20.3 | 0.10–0.10 | 23.45 | 0.1 | 22.91 | 0.1 |
| 10 / 3 | 80/20 | 23.0–22.9 | 0.74–0.76 | 23.26 | 0.75 | 23.4 | 0.77 |
| 10 / 5 | 80/20 | 23.1–23.0 | 1.50–1.44 | 23.45 | 1.38 | 23.28 | 1.41 |
| 10 / 10 | 80/20 | 21.6–22.7 | 3.33–3.08 | 23.49 | 3.4 | 23.41 | 3.48 |
| 20 / 1.4 | 80/20 | 32.3–24.6 | 0.10–0.10 | 35.08 | 0.1 | 34.99 | 0.1 |
| 20 / 3 | 80/20 | 22.5–19.2 | 0.76–0.78 | 33.27 | 0.72 | 34.84 | 0.78 |
| 20 / 5 | 80/20 | 27.1–31.9 | 1.44–1.44 | 35.01 | 1.37 | 35.09 | 1.48 |
| 20 / 10 | 80/20 | 26.0–34.6 | 3.44–3.47 | 34.8 | 3.61 | 34.59 | 3.62 |
| 20 / 20 | 80/20 | 32.6–26.2 | 5.59–5.52 | 32.76 | 5.66 | 35.1 | 5.63 |

### Conclusions

- **5 / 1.4 MHz does not work in any band.** The link remains connected, but the data transfer stops with the first larger packet, until the transmitter is restarted. This is a fault of the modem firmware R11. With R08, the combination worked.
- The downlink rate depends on the downlink bandwidth and the airtime. The uplink bandwidth does not reduce it at a short distance.
- The uplink rate depends on the uplink bandwidth and the airtime only, and is the same in all bands.
- With an uplink of 1.4 MHz and an airtime of 80/20, only 0.1 Mbit/s remains for the uplink. **Downlink connections over TCP are then limited to about 5 Mbit/s**, because the acknowledgements do not have sufficient capacity.
- 2.4 GHz varies considerably at 20 MHz (14–35 Mbit/s), probably because of interference. 1.4 GHz and 800 MHz are more constant.
- **At 800 MHz, an uplink of 1.4 MHz at 60/40 considerably reduces the downlink rate** (4 instead of 16 Mbit/s at 10 MHz). The H30 receives about 20 dB more noise in this band, and the air unit does not increase its power sufficiently in this configuration. The source of the noise has not been determined. An uplink of 3 MHz avoids the problem.
- At 1.4 GHz, reception weakens above about 1463 MHz.

## Delay

| Situation | Round-trip time |
|---|---|
| link without load, airtime 60/40 | 28–32 ms |
| link without load, airtime 80/20 | 31–35 ms; 37–54 ms with an uplink of 1.4 MHz |
| 8 Mbit/s of video, 10 / 1.4 MHz | median 38 ms, 99 % below 68 ms, maximum 152 ms |
| 15 Mbit/s of video, 20 / 5 MHz | median 44 ms, 99 % below 89 ms, maximum 113 ms |
| downlink completely utilized | about 0.5 s for network data |
| uplink of 1.4 MHz completely utilized (from 0.5 Mbit/s) | several seconds |

At a load of 65 % in both directions, no packets were lost in 51 of 52 configurations.

The complete delay from a movement of the stick to the output of the air unit has not been measured.

## Saturation

Measured with 10 / 1.4 MHz at 60/40, at 2.4 GHz, with the settings 2023-10:

| Data | Result |
|---|---|
| Telemetry with source port 14550 (channel 2) | 12,150 of 12,150 packets received, longest gap 75 ms, also with an attempted 40 Mbit/s of video |
| The same packets with another source port (channel 3) | up to 36 % lost |
| Video | limited to 16.5 Mbit/s; the surplus is discarded, and the data rate does not collapse |
| Sticks | no additional gaps up to 14 Mbit/s of video |

For this configuration, a video data rate of at most 14 Mbit/s is recommended.

**The source port determines whether telemetry is protected.** Applications that transmit telemetry from the air unit side with a different port do not benefit from the priority.

## Requirements of typical applications

| Data | Data rate |
|---|---|
| Sticks | about 22 kbit/s, separate channel |
| Telemetry, serial port at 57600 baud, fully utilized | about 60 kbit/s |
| Telemetry, serial port at 115200 baud, fully utilized | about 120 kbit/s |
| Video 720p, H.265 | 2–3 Mbit/s (estimate) |
| Video 1080p, H.265 | 4–8 Mbit/s (estimate) |

The values for telemetry are calculated and include 30 % for the packet headers.

The downlink has sufficient reserves for the control and telemetry of an aircraft in every configuration. The uplink of 1.4 MHz is the limiting factor: at 60/40, a serial port of up to 230400 baud can be fully utilized; at 80/20, only up to 38400 baud. For video, UDP should be used in preference to TCP.

## Restoration of the link

| Event | Duration |
|---|---|
| Transmitter switched off and on | about 2–3 s with frequency hopping, 6–11 s with a fixed frequency |
| Sticks after the transmitter is switched on | 1–6 s |
| Sticks after the radio module of the H30 is switched on | about 19 s |
| Network data after a restart of the module | normally 10–30 s; up to 3 minutes without the measure described under [Address table](RADIO_LINK.md#address-table) |
