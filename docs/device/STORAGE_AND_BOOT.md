# Storage and boot process

## Partitions

The eMMC has a GUID partition table. Sizes of the partitions:

| Partition | Slots | Size |
|---|---|---|
| `xbl` | A and B | 3584 KB |
| `tz` | A and B | 4 MB |
| `rpm` | A and B | 512 KB |
| `hyp` | A and B | 512 KB |
| `pmic` | A and B | 512 KB |
| `fsg` | single | 2 MB |
| `boot` | A and B | 64 MB |
| `system` | A and B | 3072 MB |
| `vendor` | A and B | 800 MB |
| `keymaster` | A and B | 1 MB |
| `cmnlib` | A and B | 1 MB |
| `cmnlib64` | A and B | 1 MB |
| `mdtpsecapp` | A and B | 4 MB |
| `mdtp` | A and B | 32 MB |
| `modem` | A and B | 110 MB |
| `dsp` | A and B | 16 MB |
| `abl` | A and B | 1 MB |
| `dip` | single | 1 MB |
| `devinfo` | single | 4 KB |
| `apdp` | single | 256 KB |
| `msadp` | single | 256 KB |
| `dpo` | single | 1 KB |
| `splash` | single | 33424 KB |
| `limits` | single | 4 KB |
| `toolsfv` | single | 1 MB |
| `logfs` | single | 8 MB |
| `ddr` | single | 1 MB |
| `sec` | single | 16 KB |
| `bluetooth` | A and B | 1 MB |
| `fsc` | single | 1 KB |
| `ssd` | single | 8 KB |
| `modemst1` | single | 2 MB |
| `modemst2` | single | 2 MB |
| `persist` | single | 32 MB |
| `misc` | single | 1 MB |
| `keystore` | single | 512 KB |
| `devcfg` | A and B | 1 MB |
| `frp` | single | 512 KB |
| `logdump` | single | 64 MB |
| `sti` | single | 2 MB |
| `storsec` | single | 128 KB |
| `rawdump` | single | 128 MB |
| `vbmeta` | A and B | 64 KB |
| `logo` | single | 30 MB |
| `oem` | single | 256 MB |
| `userdata` | single | 49.3 GB |

The start addresses are identical on the controllers examined. The two hardware boot areas of the eMMC are empty.

**Data unique to a device.** The following partitions contain calibration data, addresses, identities and encryption data. They must never be written to another controller: `persist`, `modemst1`, `modemst2`, `fsg`, `devinfo`, `frp`, `ssd`, `ddr`, `limits`, `oem`.

`splash` is empty and is not used; the start logo is in `logo`.

## Slots

- A slot consists of `boot`, `system`, `vendor` and the firmware partitions marked "A and B". `userdata`, `logo` and `oem` are shared by both slots.
- The kernel and `vendor` must originate from the same build. With a different kernel, the modules are not loaded; the most noticeable effect is the loss of Wi-Fi.
- After **seven failed starts**, the bootloader switches to the other slot. This was observed on type LT9211.
- `user` builds do not contain `bootctl`. The slot can be changed through the boot control service or with fastboot.
- An Android version other than 9 changes `userdata` in such a way that Android 9 can no longer use it, even from the other slot.

## Boot images

| Type | Build | Kernel and system | SHA-256 of the boot image (beginning) |
|---|---|---|---|
| LT9211 | 20230624 | contains Magisk 26.1; origin of the modification not known | – |
| LT9211 | 20230625 | kernel #2, without Google apps | `dfb862383169c02a` |
| LT9211 | 20230625 | kernel #4, with Google apps | `b1ec564078f372df` |
| LT9211 | 20230908 | kernel #6, with Google apps | `ab90d0f0b1d0004c` |
| MIPI | 20231227 | | `64c68f906b769d96` |
| MIPI | 20240131 | `userdebug` build | `9d565897dbb81961` |

- The checksums apply to the image without the remaining bytes of the partition.
- Two different systems have the build name 20230625. They can be distinguished with `/proc/version`.
- The image contains the kernel (4.4.153, gzip) with 111 appended device trees and a ramdisk. In normal operation the kernel ignores the ramdisk and mounts `system` as the root file system (system-as-root). The word `skip_initramfs` in the kernel command line causes this. A start from the ramdisk requires the corresponding word in the kernel itself to be changed.

## Verification

- The bootloader is unlocked on all controllers examined.
- `vbmeta` is empty. The boot image is not verified.
- On type LT9211, `system` and `vendor` use the older dm-verity method. The bootloader supplies the necessary parameters.
- `xbl` is not signed (`secure: no`), but its segments are verified with a table of SHA-256 values within the file.
- All builds are signed with the public test keys of the Android Open Source Project. See [Security](KNOWN_ISSUES.md#security).

## Start sequence

| Stage | Task |
|---|---|
| `xbl` | memory, power management, display; starts the charging display when a charger triggered the start |
| `abl` | selection of the slot and device tree, start logo, fastboot |
| Kernel | device drivers. The switching pins become active after about 3.4 s |
| Android | boot animation after about 14.6 s; encrypted `/data` available after about 17.3 s |

Times are examples from one controller, measured from the start of the kernel.

### Start logo

`logo` contains one uncompressed BMP file at the beginning of the partition.

| | LT9211 | MIPI |
|---|---|---|
| Size | 1919 × 1200 | 1200 × 1920 |
| Colour depth | 24 bit | 32 bit (B, G, R, 0xFF) |
| Orientation | inverted vertically | landscape image rotated 90° counterclockwise |
| Resolution field | 3780 pixels per metre | 2835 pixels per metre |
| File size | 6,912,054 bytes | 9,216,054 bytes |

With a different format, the bootloader displays an Android logo. The battery symbols that are shown while charging are part of `xbl`.

### Boot animation

Android uses `/oem/media/bootanimation.zip` and, if it does not exist, `/system/media/bootanimation.zip`. The ZIP file must not be compressed. The original animation has 7 images at 7 images per second.

## Charging mode

When the controller is switched off and a charger is connected, it starts the kernel and a minimal system that displays the state of charge.

- `ro.bootmode` has the value `charger`. `/data` is not mounted, and `/dev/block/bootdevice` does not exist.
- In this mode, the original driver switches off the fan, USB-A, speaker amplifier, Ethernet chip and stick controller.
- The switching pins are briefly active before that. When the controller is switched off with a connected charger, **the control link can therefore return for about 6 seconds**.
- ADB runs in this mode, but does not know the approved computers because `/data` is missing.
- `adb reboot` starts Android from this mode.
- `adb reboot -p` with a connected USB supply restarts the controller instead of switching it off.

### Operation without a battery

The charging program in `xbl` switches the controller off when no battery is detected, or when the reported battery temperature is outside the permitted range. The display lights up briefly in this case. A start with a disconnected battery pack is therefore not possible with the original `xbl`, even with an adequate supply at the battery contacts.

## Fastboot

`adb reboot bootloader` starts fastboot. The usual commands, including `flash`, `set_active` and `boot`, are available. The battery is charged in this mode.

On some USB 3.0 ports of computers, the bootloader displays "Press any key to shutdown". A USB 2.0 hub between the devices solved this in one case.

## Emergency download mode

The emergency download mode (EDL) of the processor works even when the bootloader is damaged.

1. Start the mode with `adb reboot edl`, or switch the controller off completely and hold the concealed "USB Boot" button while switching it on. Both methods have been tested.
2. The controller appears as 05c6:9008, in the first case after up to 60 seconds.
3. A signed loader for the SDM660 is required in order to read and write the memory. Loaders for this processor are in circulation; none is supplied here.

After the first command, some programs no longer detect the memory type. The type eMMC must then be specified explicitly.

A complete restoration of all partitions has not been carried out. Individual partitions have been restored many times.

## Behaviour after a kernel crash

In the original configuration, the controller remains in a memory dump mode after a kernel crash: the display is black, and the controller appears as 05c6:900e. It can be left by holding the power button, or by a reset command over USB. The kernel parameter `msm_poweroff.download_mode=0` causes a restart instead.

## Other Android versions

A generic Android 11 system image was started on type LT9211. Display, touch and basic functions worked after adaptation. The attempt was discontinued because the NFC service restarted continuously, the display orientation remained partly incorrect, and the system was less stable. For a current kernel, the source code of the manufacturer would be required, which has not been published.

Firmware files for "SDM660 Android 10" that are offered online are intended for other boards and overwrite the bootloader. They must not be used.
