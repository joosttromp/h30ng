# Battery gauge and chargers

## Fuel gauge

The bq27541 is configured for 10000 mAh, whereas the battery pack has 20000 mAh. All values that the gauge calculates itself are therefore half of the actual values. The original driver corrects only the current.

| Value in `/sys/class/power_supply` | Correction |
|---|---|
| `current_now` | none |
| `charge_now`, `charge_full`, `charge_full_design` | × 2 |
| average power (register 0x24) | × 2 |
| percentage, health, voltage, temperature, cycles | none |

The supplies `qcom_battery` and `bms` always report 0 % and must be ignored. A value corrected by H30NG applies only when the design capacity reads 10000 mAh.

## Chargers

Three components draw current from the USB input. Only the PM660 follows a USB-PD contract by itself.

| Component | Address | Input limit (original) | Charge current |
|---|---|---|---|
| PM660 | SPMI | up to 3 A; 0.5 A on type MIPI | – |
| SGM41510 (similar to BQ25890) | i2c-6 0x6b | 1.2 A (register 0x00 = 0x56) | up to 3.6 A |
| SGM41511 (similar to BQ25601) | i2c-7 0x1a | 1.7 A (register 0x00 = 0x10) | up to 3 A |

The original gauge driver controls charging:

| Battery level | Main charger | Second charger |
|---|---|---|
| 1–89 % | 3.5 A | on |
| 91–94 % | 2 A | off |
| 0 %, 90 %, 95–100 % | 1 A | off |
| temperature outside about 0–60 °C | off | unchanged |

On the USB port of a computer (SDP), both chargers are switched off.

## USB-PD service

`h30ng_pd9v` runs as root in Android and in charging mode.

1. It limits all inputs until the USB-PD contract has been established.
2. It requests the fixed 9 V profile, from 2 % battery level and 3.40 V. Below that, charging takes place at 5 V.
3. It distributes the permitted current among the three components: 0.5 A for the PM660, up to 1.2 A for the SGM41510, up to 1.7 A for the SGM41511.
4. It increases the current by 200 mA per second.
5. If the charger disconnects at 9 V, the limit for this charger is reduced by 400 mA. Below 1.7 A, the service remains at 5 V. The learned limits are discarded at a restart.

The state is available in `/dev/h30ng_pd`, the log with `dmesg | grep h30ng_pd9v`.

**Why not more than 9 V:** the SGM41511 switches off above 10.5 V, and 27 W is approximately the maximum that the battery accepts.

### Notes for developers

- A request for 9 V immediately after the contract is rejected. About 3 seconds later it is accepted.
- At 9 V without limits for the two SGM chargers, the total current exceeds 3 A, and the charger disconnects repeatedly.
- Some chargers disconnect when the load increases in a single step.
- After leaving the high-impedance state, the SGM41511 can return with a limit of 2.4 A. Check the register and set it again.
