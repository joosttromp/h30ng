# Recovery

## The controller does not start

1. **Wait.** After seven failed attempts, the bootloader starts the other slot. If the screen remains black, hold the power button until the controller switches off, and switch it on again. Repeat if necessary.
2. Open H30NG. The **System** page shows which slot is active.
3. Restore the original boot image, or reinstall the patch.

After the first installation, the other slot contains the unmodified system.

### Fastboot

If Android does not start in either slot, but the bootloader does, an original boot image can be written from a computer. This requires the image that you exported during the [installation](INSTALL.md#2-boot-patch). Use only an image from the same hardware type.

```
fastboot getvar current-slot
fastboot flash boot_a original_boot.img      # or boot_b
fastboot reboot
```

Some USB ports are not compatible with the fastboot mode of the H30. If the connection fails, use a USB 2.0 hub.

### Emergency download mode

The Qualcomm emergency download mode (EDL) is independent of the installed software and permits a complete restoration, provided that you have a full backup of **your own** controller. It requires suitable tools and experience.

Partitions that are unique to each device (`persist`, `modemst1`, `modemst2`, `fsg`, `devinfo`, `frp`, `ssd`, `ddr`, `limits`, `oem`) must never be copied to another controller.

## Boot patch removed by Magisk

Installing or updating Magisk replaces the boot patch. Select **System > Reinstall boot patch…**. Magisk is kept.

## Stick firmware

An interrupted update does not damage the stick controller. Its bootloader waits until a complete firmware has been written.

1. Select **Try again**. The app restarts the stick controller and writes the firmware from the beginning.
2. If there is no reply: switch the controller off. Hold **L1 + L2 + R1 + R2 + RTH** while switching it on, then select **Try again**.

An interrupted transfer must never be resumed; it must always start from the beginning. The app takes this into account.

Settings and calibration are stored separately from the firmware. **Restore factory…** in the calibration card returns to the original calibration.

## Boot screens

**Restore** on the System page returns to the original logo and animation. If a logo has the wrong format, the bootloader displays its own Android logo; the controller still starts.

## Internal radio

| Situation | Action |
|---|---|
| Settings unclear | **Internal radio > Service > Restore defaults**: 2.4 GHz, 25 mW, Standard, hopping on. The pairing is kept |
| Pairing interrupted | **Air units > Restore previous** |
| No data although connected | **Sync radio settings** |
| Modem update failed | **Try again**. Do not switch off the radio before the update has been verified |

## Radio module

An air unit whose radio module no longer starts can be repaired with the separate recovery tool in `radio_recovery`, provided that a backup or an update package of the manufacturer is available. The air unit must be opened for this.

The same radio module in the controller does not have an accessible USB port. A module that no longer starts there can probably be recovered only by soldering. This is why H30NG accepts only known modem versions and verifies them before the restart.
