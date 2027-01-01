# Boot patch

The patch is applied to the boot image of the controller itself. H30NG contains no complete boot image. The packages for the first installation contain the differences to the known original images, and one original file: `/init` (Android, Apache 2.0).

## Slots

- A slot consists of `boot`, `system` and `vendor`. There are two; `/data` is shared.
- Kernel and `vendor` must originate from the same build, because modules load only with their own kernel.
- After seven failed starts, the bootloader switches to the other slot.

## Changes

| Part | Change |
|---|---|
| Kernel | `skip_initramfs` is replaced by `want_initramfs`, so that the ramdisk is used; two instructions that force Quick Charge detection are changed, so that USB-PD starts immediately. An unknown kernel is left unchanged in the second respect |
| Device tree | exactly one of the 111 trees is modified: switching pins released, USB-PD enabled, nodes of components that are not fitted disabled; type LT9211: no `verify` for `vendor` |
| Kernel command line | `msm_poweroff.download_mode=0`: restart after a kernel crash instead of waiting in crash dump mode |
| Ramdisk | kept completely; an additional archive is appended |

The appended archive uses the layout of Magisk 26.1:

- **Original image:** the init component of Magisk is installed as `/init`, the original file is moved to `.backup/init`, and the services are placed in `overlay.d`. The Magisk app and its root management are **not** included.
- **Image that already contains Magisk:** only `overlay.d` is added.

Every modification must match exactly once. Otherwise the image is rejected.

## Installation methods

| Situation | Method |
|---|---|
| known image, no root | Android's update engine writes the patched image to the other slot and copies `system` and `vendor` from the running slot. The package is signed with the public Android test key, which the original system accepts |
| Magisk installed | the app requests root access once and patches the image on the controller |
| boot patch active | the app writes the boot partition directly and verifies it |

## Services

| Service | Function |
|---|---|
| `h30ng_boot` | sets the switching pins, grants the app access to the boot and logo partitions, records version and features |
| `h30ng_pd9v` | USB-PD at 9 V |
| `h30ng_chgadb`, `h30ng_chgoff` | charging mode: ADB, peripherals off |
| `h30ng_adb` | ADB settings |
| `h30ng_anim` | boot animation in `/oem` |
| `h30ng_mac` | fixed MAC address |
| `h30ng_ssh` | SSH server (Dropbear) |
| `h30ng_debian` | adapts and starts Debian |
| `h30ng_sound` | low-latency sound fix, off by default |
| `h30ng_late` | stops a non-functional touch service that fills the system log |

The settings are stored in `/data/system/h30ng/boot.conf` as lines of the form `name=on|off`:

| Name | Default |
|---|---|
| `radio`, `fan`, `mcu`, `usba`, `eth`, `speaker` | on |
| `ssh`, `debian`, `gamesound` (low-latency sound fix) | off |
| `eth_mac`, `adb_open`, `pd_percent` | set by the app |

The app checks for individual features of the patch, not for its version number.

## Notes for developers

- Never place a static overlay of type `android` in `/vendor/overlay`. Android records it in `/data/resource-cache/overlays.list` and no longer starts after the overlay has been removed.
- A service that restarts `adbd` must be started by init. A shell under ADB ends together with `adbd`.
- On encrypted controllers, `post-fs-data` is triggered twice, the first time with a temporary `/data`.
- In charging mode, `/dev/block/bootdevice` does not exist.
- Update packages require `max_timestamp`; otherwise the update engine reports error 51.
- Verify a written partition only after removing it from the cache (`h30patch evict`). Otherwise the memory is verified, not the storage.
- The last 64 KB of the logo partition contain settings for the charging mode and must not be overwritten.
