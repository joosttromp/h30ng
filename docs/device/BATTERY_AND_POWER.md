# Battery and power

## Battery

The pack contains two lithium-ion cells of type 1160100 in parallel, with a total of 20,000 mAh and 74 Wh. The fuel gauge, a TI bq27541, is located in the pack.

One pack delivered 19.7 Ah after 6 cycles in a complete discharge and charge.

## Fuel gauge

**The gauge is configured for 10,000 mAh, that is, half of the actual capacity.** All values that the gauge calculates itself are half of the actual values. The original driver corrects only the current.

| Value | Source | Correction |
|---|---|---|
| `current_now` | register 0x14; doubled by the driver | none |
| `charge_now` | register 0x0c | × 2 |
| `charge_full` | register 0x12 | × 2 |
| `charge_full_design` | | × 2 |
| remaining charge | register 0x10 | × 2 |
| average power | register 0x24, in units of 10 mW | × 2 |
| percentage, health, voltage, temperature, cycles | | none |

- The supplies `qcom_battery` and `bms` of the original system permanently report 0 % and are not usable.
- A gauge that has not yet completed a full cycle can report a capacity that is too high.
- Near full charge, the gauge continues to report "Full" although the battery is being discharged. The sign of `current_now` is reliable; negative means discharging.

## Power consumption

Measured on type LT9211 without a connected air unit.

| State | Power | Calculated operating time |
|---|---|---|
| Display at 100 %, radio on | 11–12 W | about 5.5 h |
| Display off, radio on | 4–5 W | about 15 h |
| Radio module in total | about 1.6 W | |
| Transmitter of the radio module only | about 1.1 W | |

Without a display and with the radio switched off, the board requires about 0.9 W at rest and 4 W with all processor cores at full load.

## Charger chips

Three components draw current from the USB input:

| Component | Address | Task | Input limit | Charge current |
|---|---|---|---|---|
| PM660 | SPMI | USB detection, Type-C, USB-PD | up to 3 A; 0.5 A on type MIPI | – |
| SGM41510 (similar to BQ25890) | i2c-6 0x6b | main charger | 1.2 A (register 0x00 = 0x56) | register 0x04, up to 3.6 A |
| SGM41511 (similar to BQ25601) | i2c-7 0x1a | second charger | 1.7 A (register 0x00 = 0x10) | register 0x02, up to 3 A |

### Initial values

The driver writes these registers once during the start, and does not restore them later:

| Chip | Values |
|---|---|
| SGM41510 | `00=56 02=00 03=1a 04=38 05=85 06=6a 07=87 08=03 09=44 0a=73 0d=92` |
| SGM41511 | `00=10 01=1a 02=b7 03=a2 04=60 05=8e 06=a6 07=5c 0a=00 0b=14` |

- Bit 7 of register 0x00 disconnects the input (high-impedance state). It must be set in **both** chips in order to stop charging.
- After this state, or after a charger has been connected, the SGM41511 can set its limit to 2.4 A (0x17) by itself.
- The minimum input voltage is 4.4 V for the SGM41510 (register 0x0d) and 4.5 V for the SGM41511 (register 0x06). The SGM41511 disconnects above 10.5 V.
- `/sys/class/power_supply/sgm4151x/registers` accepts write access to register 0x00 only.

## Charging rules

1. On the USB port of a computer (type SDP), the kernel switches **both chargers off**. The battery is then not charged. On a charging port (CDP or DCP) they are switched on.
2. The fuel gauge driver determines the charge current:

| Battery level | Main charger | Second charger |
|---|---|---|
| 1–89 % | 3.5 A | on |
| 91–94 % | 2 A | off |
| 0 %, 90 % and 95–100 % | 1 A | off |
| temperature outside about 0–60 °C | off | unchanged |

The last 10 % are therefore always charged more slowly, regardless of the charger.

With the display and the radio switched on, the consumption can exceed the power of a weak USB source. The battery is then discharged although a charger is connected.

## Fast charging

The original system does not support USB-PD: the USB-C port is declared as micro-USB, and the PD controller is disabled in the device tree. Fast charging takes place only with a charger that constantly supplies 9 V, such as the one supplied by the manufacturer. The Quick Charge detection is active, but was not observed to provide a higher charging power.

With an adapted device tree, the PD controller of the PM660 works on both hardware types. Findings:

- A request for 9 V immediately after the first contract is rejected. It is accepted about 3 seconds later.
- The two SGM chargers do not follow the USB-PD contract. Without a separate limit, they draw more than 3 A together at a low battery level, and the charger disconnects repeatedly.
- Some chargers disconnect when the load increases in a single step.
- With 9 V and 3 A, about 5.6 A flowed into the battery, compared with 2.7 A at 5 V and 3 A.
- 27 W is approximately the maximum that the battery accepts. A voltage above 9 V offers no advantage and is not permissible for the SGM41511.

## Operation without a battery

These findings apply to a board that is supplied through USB only:

- The second charger maintains the battery supply rail, from which the internal USB hub and the Ethernet adapter are supplied. When charging is switched off, both fail until the next restart.
- The safety timer of the SGM41511 expires after 10 to 20 hours, with the same result. The timer can be switched off with register 0x05 (0x8e → 0x86) after each start.
- The start requires a short peak current that thin or long USB cables do not supply.
- The original bootloader prevents such a start; see [Operation without a battery](STORAGE_AND_BOOT.md#operation-without-a-battery).
