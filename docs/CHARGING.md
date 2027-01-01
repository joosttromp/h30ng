# Battery and charging

## Battery

The battery pack has a capacity of 20000 mAh (74 Wh). The fuel gauge is configured for half of this value, and other apps therefore often display half the charge. H30NG shows the corrected values.

Typical consumption:

| Condition | Power | Runtime from full |
|---|---|---|
| Screen at 100 %, internal radio on | 11–12 W | about 5.5 hours |
| Screen off, internal radio on | 4–5 W | about 15 hours |

Switching off the internal radio saves more than 1 W.

## USB-PD fast charging

Without modification, the H30 charges quickly only with a charger that supplies 9 V permanently. The boot patch adds negotiation of 9 V with standard USB-PD chargers, both in Android and while the controller is switched off.

- Only the 9 V profile is requested, never a higher voltage.
- A charger with 9 V / 3 A (27 W) is recommended.
- Charging starts at 5 V. The change to 9 V and the increase to full power take about 30 seconds.
- With a nearly empty battery, 9 V is used from 2 % onwards.
- The last 10 % charge slowly, regardless of the charger.

**Charging power limit:** 70–100 % of the rated current of the charger, default 85 %. Reduce the value if the charger disconnects repeatedly. The charger circuits exceed the set value slightly, so that 100 % can overload some chargers.

At 9 V, about 5.6 A into the battery was measured, compared with 2.7 A at 5 V / 3 A.

| Tested with | Result |
|---|---|
| Several USB-PD chargers from 20 W to about 100 W | 9 V |
| Original charger | unchanged |
| USB-A charger, 18 W | 5 V, about 13 W |
| USB port of a computer | no charging, as with the original software |

## Troubleshooting

| Symptom | Action |
|---|---|
| "Charging at 5 V with this charger" | connect no other device to the charger; disconnect the charger from the wall for 10 seconds |
| "Limited to 5 V after repeated charger disconnects" | reduce the charging power limit, then reconnect |
| "Insufficient charger: battery discharging" | the controller uses more than the charger supplies; reduce the brightness or use a stronger charger |
