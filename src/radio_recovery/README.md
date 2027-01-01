# Recovery for Skydroid radio modules (R30 air unit)

Brings back a radio module that no longer starts after a failed firmware change: no USB and no link. It works even when the kernel,
Android or the recovery system are damaged. Not needed for a module that still starts.

**This tool contains no firmware.** You need your own backup or Skydroid's official update package for your module.

| | |
|---|---|
| Module | CX6602N ("CX6602N-RC", processor Leadcore LC1860) |
| Tested | R30 air unit, board V1.2, firmware 20230419: module with a damaged kernel fully repaired |
| Bootloader recognised, not tested on hardware | 20230412, 20230816, 20231009 |
| H30 controller | same module, but its USB doesn't seem to be wired out: not tested, probably only with soldering |
| Not covered | damaged bootloader (`mmcblk0boot0`), broken hardware |

Use it at your own risk. Opening the air unit may end its warranty.

## Before you need it: make a backup
The USB-C port of a working air unit is ADB of its radio module:
```
adb root
adb pull /dev/block/mmcblk0boot0 mmcblk0boot0.img        # bootloader, 2 MB
adb pull /dev/block/mmcblk0 mmcblk0.img                  # everything, 3.8 GB
sha256sum mmcblk0boot0.img mmcblk0.img > SHA256SUMS
```
The full backup contains your pairing key and calibration: keep it private and never write it to another module. This tool only writes the
firmware parts, never calibration, key or settings.

Check that the bootloader version is supported (changes nothing):
`python3 skydroid_radio_recovery.py info mmcblk0boot0.img`

## What you need
- Linux with Python 3.8 or newer, `fastboot` and `adb`
- a thin insulated wire, tools to open the air unit
- access to the USB device, once, as root:
```
echo 'SUBSYSTEM=="usb", ATTR{idVendor}=="1ab7", MODE="0660", GROUP="plugdev"' > /etc/udev/rules.d/60-leadcore.rules
udevadm control --reload
```
(your user must be in the group `plugdev`; fastboot needs the usual Android udev rules)

## Recovery
1. **Power and USB off.** Open the air unit. Connect both antennas and put the board on something that doesn't conduct.
2. Find the points. Board with the metal module up and the antenna connectors at the top:
   - **1.8 V**: round test pad marked `1.8V`, left of the module (= module pin 44)
   - **pin 54**: bottom edge of the module, 4th pad from the left (that edge starts with pin 51)
3. Fix one end of the wire to the 1.8 V pad.
   **Careful:** the pad right above it carries 3 V, the capacitor right below it and **pin 53, next to pin 54, carry the main supply**. Touching
   them with the wire can destroy the module.
4. Start: `python3 skydroid_radio_recovery.py boot --from mmcblk0boot0.img`
5. Connect USB. Hold the wire on pin 54, connect the power, keep holding.
6. After `OK: fastboot`: **remove the wire**, leave power and USB connected.
7. Write the firmware parts back (shows what it will write and asks first):
   `python3 skydroid_radio_recovery.py repair --from mmcblk0.img`
   or `--from CX6602N_full-...zip`. The source must be the **same version** as the rest of the module.
   Only one part: `--parts kernel`.
8. When the air unit is back on USB: `python3 skydroid_radio_recovery.py verify --from mmcblk0.img`

Step 4 writes nothing to the storage; it can be repeated as often as you like.

## If it doesn't work
| Message | Meaning |
|---|---|
| stays at "Waiting for the module" | no contact at pin 54 or at 1.8 V while the power came on, or the USB cable carries no data |
| no access to the USB device | udev rule missing |
| no fastboot within 12 seconds | the second stage of the bootloader on the module is damaged, or another version |
| unknown bootloader version | nothing was sent; please report the version, not the file |

## Warning about Skydroid's fastboot
Its `flash` command writes **one sector (512 bytes) more than the file**. A file as large as its partition destroys the start of the next
partition. That is how the first module got damaged: a full image of `modemdsp` erased the start of the kernel. This tool cuts off the empty end
of each file and refuses files that would still be too large. Do the same if you use fastboot yourself.

## How it works
1. Pin 54 high at power-on starts the download mode in the processor's ROM: USB 1ab7:2100, bulk OUT 0x08.
2. The ROM expects `55`, the program length (3 bytes, low byte first) and a 1532-byte security block in one transfer, then the program for address
   0xE0040000 in pieces of 1000 bytes. It doesn't answer. The module's own bootloader file has the same layout, so its first stage can be sent.
3. The first stage loads the second stage (U-Boot) from the module. A small hook changes one instruction of it in memory, so that it always
   chooses fastboot. If the expected instruction isn't there, nothing is changed.

Tests without hardware: `python3 test/run.py mmcblk0boot0.img`

Not made or supported by Skydroid, Morningcore or Leadcore.
