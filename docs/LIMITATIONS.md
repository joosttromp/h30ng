# Safety and known limitations

## Before the first flight

Perform these checks **with the propellers removed**, and repeat them after every update of the stick firmware, the radio or the module:

1. Every stick, switch and button controls the intended channel, in the correct direction.
2. The end positions and centre values in the flight controller are correct.
3. **Failsafe:** switch off the controller, and separately the module or internal radio. The flight controller must respond as intended.
4. The link recovers when the transmitter is switched on again.
5. The battery level and temperature of the controller are plausible.

Never change radio settings, stick output, firmware or module settings in flight.

The stick controller operates independently of Android: a crash of the app or of Android does not interrupt the stick channels. Switching off the stick controller, the internal radio or the supply of the module does.

## Test status

| Function | Status |
|---|---|
| Boot patch: installation, update, restoration, return to the other slot | tested on both hardware types; return to the other slot on LT9211 only |
| Stick firmware: all controls, update | tested on both hardware types |
| ELRS and mLRS: sticks, telemetry, scripts | tested on the bench with a simulated flight controller; mLRS sticks, telemetry, MAVLink and failsafe also with ArduPilot |
| Internal radio: sticks, telemetry, failsafe flag | tested on the bench with a PX4 flight controller |
| H30NG air unit firmware 0.8: CRSF on serial port 1 and on the NC connector, MAVLink on serial port 0, failsafe, pairing, lock while armed, installation over the radio link | tested on the bench with two air units and ArduPilot |
| Telemetry with a saturated radio link | tested at short distance |
| USB-PD charging | tested with several chargers on both hardware types |
| API, Debian, Velocidrone | tested on hardware type MIPI only |

**Not tested:**

- flight operation, range and behaviour at a weak signal
- ELRS with a real flight controller, including failsafe
- H30NG air unit firmware: the SBUS output, serial port 1 as a second serial port, an interrupted update or pairing, and the return to the original firmware (simulation or analysis only)
- video sharing with a real camera
- complete end-to-end delay of the sticks
- calibration wizard on hardware
- recovery menu and factory reset with the boot patch installed
- Magisk versions other than 26.1
- USB-PD at full power with a nearly empty battery, in the current version

## Known limitations

- **Air unit R30, controller firmware 1.19:** late failsafe flag, rare incorrect channel values, serial port 1 not usable. See [Failsafe](RADIO.md#failsafe).
- **Air unit R30, H30NG firmware:** the lock while armed requires MAVLink on one of the serial ports. Without it, changes remain possible while the aircraft is armed.
- **SBUS that is not inverted** (NC connector with SBUS selected) must not be connected to ArduPilot. See [Air unit connections](RADIO.md#air-unit-connections).
- **One air unit at a time.**
- **HDMI is an output only,** fixed at 1920 × 1080 at 60 Hz. There is no HDMI input.
- **USB-C operates at USB 2.0 speed.**
- A factory reset erases the saved original boot images. Export them.
- When a charger is connected while the controller is being switched off, the control link can return for about 6 seconds before it is switched off.

## Security

- H30NG is signed with the **public Android test key**, like the original system of the H30. This is required for system privileges without root. As a result, anyone can create an app that Android accepts as an update of H30NG. **Install H30NG only from the official releases page.**
- **SSH** and the **HTTP API** are off by default. SSH provides full root access. The API is not encrypted. On untrusted networks, use both through a VPN only.
- **ADB over the network** is off by default. After a restart, the port can be open for about 10 seconds until H30NG applies the setting; this is a property of the original system.
- **ADB while switched off** (charging) is on by default with the boot patch, for approved computers only. It can be switched off on the System page.
- The internal radio and the air unit accept commands without a password from every device in their network. Do not connect this network to others.
- Pairing uses a general key that is identical for all air units of this type. Carry out the pairing without other systems of the same type nearby.
