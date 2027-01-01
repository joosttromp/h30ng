# Android system

## Builds

Android 9 (API level 28) for `sdm660_64`, with separate `system` and `vendor` partitions (Treble, VNDK 28). The security patch level is August 2019 (`system`) and August 2018 (`vendor`), regardless of the build date. `/data` is encrypted.

The builds were produced by an original design manufacturer: `ro.product.brand` is `Creator` or `DaiDi`, depending on the build, and the package names of the special apps begin with `com.creator`. The special functions of the H30 are limited to a few drivers, start scripts and apps. The remaining system corresponds to the reference software of Qualcomm.

| Build | Particularities |
|---|---|
| 20230624, 20230625, 20230908 (LT9211) | `user` builds; differences mainly in display timing and Google apps |
| 20231227 (MIPI) | |
| 20240131 (MIPI) | `userdebug` build: `adb root` and `su` available |

All known builds are listed under [Boot images](STORAGE_AND_BOOT.md#boot-images).

## Manufacturer components

| Component | Function |
|---|---|
| `com.skydroid.h30tool` (H30 tool, H30 Assistant) | pairing, radio settings, channel map, calibration, firmware updates |
| `com.creator.updater` | manual installation of an update file through the update engine of Android; no network access found |
| `com.creator.otacheck` | search for system updates on a server of the original manufacturer; sends the serial number and IMEI, but only when the search is started manually |
| `com.mediatek.factorymode` | factory test of all components. Despite its name, it runs on this Qualcomm device. Start: `am start -n com.mediatek.factorymode/.FactoryMode` |
| `upeth` | start script that activates `eth0` |
| `vendor.hbtp` | touch service for hardware that is not present; restarts continuously and fills the system log |
| `/oem/preloadapp/h12tool.apk` | tool for the H12, not installed |

The advanced settings of the H30 tool are protected by the password 999, which is stated in the public manual.

### Preinstalled third-party software

| Component | Remark |
|---|---|
| `com.baidu.map.location` | network location provider of the system. Contains the addresses of Baidu location services, to which Wi-Fi and cell information can be sent |
| `com.iflytek.speechcloud` | Chinese speech service with addresses of the manufacturer for data transfer and advertisements |
| CMFileManager, xbrowser, Google Pinyin | file manager, browser, input method |

The addresses were found by analysis of the apps. During a short recording of the network traffic of one controller, no connection to them was observed. The components can be deactivated reversibly with `pm disable-user`.

Several test and demonstration apps of Qualcomm are also installed, for example for Bluetooth, NFC and presence services. They have no function on this device.

## Ethernet

The system contains its own settings for the Ethernet port:

| Setting (`Settings.System`) | Meaning |
|---|---|
| `isEthernetOpen` | port on or off; **off by default** |
| `isEthernetStaticOpen` | 1 = fixed address for the radio link, not usable as an Android network; 0 = normal Android network with DHCP |

The default address for the radio link is 192.168.144.100. The air unit sends its telemetry to this address. With a different address, an application must first send a packet to the air unit.

When Ethernet is configured as a normal Android network, the radio module is not accessible, because its network does not match.

## ADB

- A start script sets `persist.adb.tcp.port` to 5555 on every start. **ADB over the network is therefore active by default** when USB debugging is enabled.
- `service.adb.tcp.port` takes precedence over this value. After `adbd` has been restarted, the port can be closed in this way.
- In the build 20240131 (MIPI), `ro.adb.secure` is not set. A computer is then accepted **without approval**.
- `pm` and `am` are available as usual. For the transfer of raw images, write a file on the controller first, because a terminal connection can alter binary data.

## USB sharing

The original system activates internet sharing for every connected computer as soon as the display is unlocked (`screen_unlocked_functions` = `rndis`). This includes the mobile network.

## Location and time

- The GPS receiver works without a network. The network location of the system depends on the Baidu component.
- Without a network connection, the clock can be incorrect after a start; the year 1970 was observed. This affects certificates and the expiry of ADB approvals.

## Graphics

The Adreno 512 driver dates from 2020 and supports Vulkan 1.1.66.

- With one demanding game, the graphics processor stopped responding when Vulkan was used (`IOCTL_KGSL_GPU_COMMAND failed: errno 35`). OpenGL ES worked without errors. Eight other versions of the driver, from 2020 to 2024, produced the same result. The cause is not known.
- Newer drivers require functions of the graphics memory service that Android 9 does not provide.
- **Switching off the preemption of the graphics processor** (`/sys/class/kgsl/kgsl-3d0/preemption`) caused a crash with a restart in two cases.
- Operation of a grade 135 chip at 700 or 750 MHz caused a crash as soon as the graphics processor was under load.

## Sound

The audio configuration offers an output for low-latency playback ("raw") to which **no route to the speaker is assigned**. Programs that select this output, particularly games, remain silent. The audio service produces continuous errors and occupies about 70 % of one processor core. When the output is removed from `audio_policy_configuration.xml`, programs use the normal fast output. The file is identical in five examined system versions.

## Limits for modifications

- Apps that are signed with the public platform key of the Android Open Source Project receive system rights, because all builds use this key.
- **Static overlays of type `android` in `/vendor/overlay`** are recorded by Android in `/data/resource-cache/overlays.list`. If the overlay is removed later, Android no longer starts. The file must then be emptied.
- `post-fs-data` is triggered twice on encrypted devices, the first time with a temporary `/data`.
- The kernel refuses to start programs whose data segment contains zero-initialized data only.
- The update engine accepts packages that are signed with the public test key. It requires a value for `max_timestamp` (otherwise error 51), and rejects the installation from a slot whose partitions have been modified (error 20).
- The two Android 9 hardware types can use the same apps. Only the boot image and the `vendor` partition are specific to the type.

## Debian and other Linux systems

The kernel permits a Linux file system in a `chroot` environment. If `/dev` is shared, mounts below it also become visible in Android unless they are declared private, and a user with root rights in the environment can delete the device files of Android.
