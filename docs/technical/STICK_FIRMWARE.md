# Stick firmware

An independent implementation in C for the stick controller of the H30 (GD32F130C8T6, Cortex-M3 at 48 MHz, 64 KB flash, 8 KB RAM). It contains no code of the manufacturer.

## Principles

- The path from the sticks to the radio or module is handled entirely in this processor. Android configures and displays, but is not part of the control path.
- The bootloader and the settings pages of the manufacturer are never written.
- Every version passes host tests and is executed as a complete image in an emulator.

## Functions

- 10 analogue axes, two 3-position switches, five latching buttons with lights.
- 16 channels, 885–2115 µs in steps of 1 µs. Unassigned channels send a configurable value, 1500 µs by default.
- Output to one destination at a time: trainer jack or internal radio.

| Output | Format |
|---|---|
| Trainer jack (PB7) | CRSF, inverted, half duplex, 400k / 921k / 1.87M |
| Internal radio (PA9) | 115200 baud, 27-byte frame every 10 ms |

### Timing on the trainer jack

- Without timing requests: one frame every 4 ms at 400k, every 2 ms at 921k and 1.87M.
- With timing requests (CRSF type 0x3A, subtype 0x10, used by ExpressLRS): the requested interval and offset, valid for 2 seconds.
- The internal oscillator deviates by up to about 0.5 %. The firmware determines the deviation from the reported offsets and corrects it.
- Sticks are sampled after a frame, at most every 1.7 ms. Buttons are evaluated every 10 ms.
- Actual baud rates: 400000, 923077, 1846154.

## Serial protocol

Port ttyMSM1, 57600 baud. The framing is that of the original firmware: the text `fengyingdianzi:`, command, length, payload, XOR checksum.

| Command | Function |
|---|---|
| a1 | version |
| a5 `BOOT` | start the bootloader |
| b1 | 16 channels in µs |
| c0, c1, c2 | send a CRSF frame to the module, read received frames, state of the module |
| c3 | telemetry since a given sequence number |
| c4 | output diagnostics |
| d0, d1 | settings: information, read |
| d2, d3, d4 | settings: apply temporarily, save, return to saved state |
| d5, d6 | raw analogue values, original calibration |
| d7 | state of all physical controls |

Frames received from the module are not forwarded individually. The latest frame per type is stored with a counter, and the app retrieves the changes.

## Flash layout

| Address | Contents |
|---|---|
| 0x08000000 | bootloader of the manufacturer; update flag at 0x08001C00 |
| 0x08002000–0x0800CBFF | H30NG firmware |
| 0x0800CC00, 0x0800D000 | H30NG settings: two alternating copies with counter and CRC-32; the most recent valid copy is used |
| 0x0800D400–0x0800FC00 | settings of the manufacturer, including channel map (0xE800) and calibration (0xEC00); never written |

Settings are written only when they are saved. Versions before 0.15 reject settings with a baud rate other than 400k: set 400k before a downgrade.

## Update procedure

1. Command a5 sets the update flag and starts the bootloader.
2. The bootloader accepts a new image. It has no timeout in this state, and the data blocks are not numbered.
3. After an interruption: power cycle the stick controller (gpio72) and send the image **from the beginning**. Continuing an interrupted transfer produces a damaged firmware.
4. The bootloader starts the firmware only after a complete image has been received.

Holding L1 + L2 + R1 + R2 + RTH while the stick controller is powered on starts the bootloader without a functioning firmware.

## Internal radio frame

`FC B1`, followed by the type byte 0x16, 22 bytes with 16 channels of 11 bits, and a CRC-16 (polynomial 0x1021). The modem forwards only 27-byte frames that start with `FC B1`; see [Radio internals](RADIO_INTERNALS.md#stick-channel).
