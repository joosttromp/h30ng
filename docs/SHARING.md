# Sharing

## MAVLink sharing (experimental)

Passes the MAVLink connection of the aircraft to one additional computer, for example a second ground station on the same Wi-Fi network or in a VPN. QGroundControl on the controller continues to work.

| Source | Requirement |
|---|---|
| mLRS module | module on the USB-A port |
| Skydroid air unit | flight controller on serial port 0; Ethernet set to **Skydroid radio** |

1. **Link > MAVLink sharing:** select the source and enter the address of the computer.
2. Switch on sharing. The computer receives MAVLink on UDP port 14550, the default port of QGroundControl.

**Allow control** is off by default: the second computer can only observe. When it is on, that computer can change flight modes, missions and parameters. The most recent command applies, regardless of its origin. The Overview page indicates that control is allowed.

Sharing and control are switched off after every restart.

**Limitation with an air unit:** controller firmware 1.19 forwards only about 2.4 kB/s over the connection that is used for sharing. With a high telemetry rate, the second computer receives an incomplete stream. QGroundControl on the controller uses a different connection and is not affected. Reduce the telemetry rate of the flight controller if necessary. The [H30NG firmware](RADIO.md#air-unit-firmware) of the air unit does not have this limitation: 71 kB/s were measured over the network port at 921600 baud. The capacity of the radio link still applies.

## Video sharing (experimental)

Makes the RTSP stream of a camera on the air unit available to the same computer.

1. Enter the address of the camera, for example `rtsp://192.168.144.108:554/stream=0`.
2. Switch on sharing. The app shows the address to open on the computer: `rtsp://<address of the controller>:8554/<path>`.

- Only the computer entered under MAVLink sharing can connect.
- The video is passed on unchanged, by UDP or TCP as requested by the player.
- **Allow mobile data for video** is off by default. A stream of 4 Mbit/s uses about 1.8 GB per hour.
- If the camera requires a user name and password, enter them in the player.
- After an interruption of more than about 25 seconds, the player may have to be restarted.

This function has been tested with a simulated camera only.

The network of the aircraft is not opened to the second computer: radio and air unit accept commands without a password.

## Internet sharing over USB

**Network > Internet sharing over USB** provides internet access to a computer connected to the USB-C port. **Allow mobile data** is a separate switch and is off by default.

Android selects the source in a fixed order: Ethernet, Wi-Fi, mobile network. On a Wi-Fi network without internet access, such as the hotspot of a drone, the computer may therefore have no connection. In that case, switch off Wi-Fi on the controller and allow mobile data.
