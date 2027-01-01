# ELRS and mLRS modules

With H30NG stick firmware, the trainer jack operates like the module bay of an EdgeTX transmitter: inverted, bidirectional CRSF on one wire. ExpressLRS and mLRS transmitter modules can be connected directly.

## Connection

| Trainer jack | Module |
|---|---|
| signal (microphone contact) | signal pin of the module bay (S.Port) |
| ground | ground |

- The jack does **not** supply power. Use the power input of the module, or a USB-A supply where the module supports it.
- Do not supply a module from two sources at the same time.
- **Connect the antennas before switching on the module.**
- Set **Link > Stick output** to **Trainer jack: CRSF**. The internal radio is then not required and can be switched off.

If the module is supplied by the USB-A port, it can be restarted from the app.

## Baud rate

| Baud rate | ExpressLRS | mLRS |
|---|---|---|
| 400k (default) | up to 250 Hz | recommended |
| 921k | up to 500 Hz | possible |
| 1.87M | up to F1000 | possible |

ELRS modules detect a new baud rate automatically. mLRS modules must be restarted. 3.75M is not supported.

The stick firmware follows the timing requests of ELRS modules, as EdgeTX does.

## Failsafe

| What is lost | mLRS | ELRS |
|---|---|---|
| Radio link (module off, out of range) | the receiver stops sending; ArduPilot reported a failsafe after about 2.5 seconds on the bench | the receiver stops sending |
| **Only the stick signal between the H30 and the module** (loose trainer jack plug) | **no failsafe:** the receiver keeps sending the last stick values and the flight controller does not notice | failsafe |

> **mLRS:** secure the plug of the trainer jack, and power the module from the USB-A port of the H30. The module then also switches off when the controller does.

Always test the failsafe of your own aircraft with the propellers removed.

## Telemetry

The **Telemetry** page shows the data that the module returns. Supported CRSF frames: GPS, vertical speed, battery, barometric altitude, airspeed, attitude, flight mode and link statistics, as well as the most important ArduPilot passthrough messages.

### Airspeed

CRSF supports airspeed, but not every flight controller sends it. Without airspeed, the page shows ground speed.

| Flight controller and link | Airspeed |
|---|---|
| ArduPilot or PX4 with mLRS (MAVLink on the receiver) | yes, taken from the MAVLink data |
| ArduPilot, CRSF receiver | only with passthrough: enable bit 8 of `RC_OPTIONS` and bit 0 of `FRSKY_OPTIONS` |
| PX4, CRSF receiver | no |

This table is based on the source code of the projects and has not been verified with real airspeed sensors.

Without an airspeed sensor, ArduPilot may send an estimated value.

### Link quality

The link statistics of CRSF cover both directions. The transmitter module reports them, not the flight controller.

| Link | Shown for each direction |
|---|---|
| ELRS | link quality (%), signal strength (dBm), signal-to-noise ratio |
| mLRS | the same, but no signal-to-noise ratio for the direction to the aircraft |
| Built-in radio | signal-to-noise ratio and signal strength, read directly from the radios |

### Armed state

The armed state is shown only if the flight controller reports it. For ArduPilot, enable bit 12 of `RC_OPTIONS` ("Annotate CRSF flight mode with * on disarm").

### Status

| Status | Condition |
|---|---|
| No data from the flight controller | no new data for 3 seconds |
| No module detected | no link data for 1.5 seconds |
| No receiver | link quality 0 |

mLRS repeats the last values when the flight controller stops sending. H30NG recognizes this and does not present repeated values as current data.

At very low ELRS packet rates, the limit of 3 seconds may be too short.

## Lua scripts

H30NG runs the original scripts `elrs.lua` and `mLRS.lua` without modification.

1. Set the stick output to **Trainer jack: CRSF**.
2. Open **Lua scripts** and select **Check for updates**. The scripts are downloaded from the GitHub repositories of their projects and are not part of H30NG.
3. Start the script and use the keys on the screen.

**Release** uses the latest official version, **Development** the current state of the repository. Other tool scripts for EdgeTX can be added with **Import**; scripts that use functions beyond those required by ELRS and mLRS may not run.

- With mLRS, opening or reloading the script causes the module to load its saved settings. Unsaved changes are lost.
- The sticks remain active while a script is running. Do not change module settings in flight.
- The functions Save, Bind and Tools of the mLRS script, and Bind of the ELRS script, have not been tested.
