# Compatibility

## Controllers

The H30 exists in two hardware types. H30NG detects the type automatically.

| | Type LT9211 | Type MIPI |
|---|---|---|
| Display connection | through an LT9211 bridge chip | directly connected |
| Cooling fan | not fitted | fitted |
| Boot images | not interchangeable | not interchangeable |

**Never install a boot image of the other type.** The bootloader cannot distinguish the two and will not prevent it. H30NG only patches the image of the controller it runs on.

## Android versions

All known versions are based on Android 9 with kernel 4.4.153.

| Type | Build | Boot patch installation |
|---|---|---|
| LT9211 | 20230625 (two variants) | without root |
| LT9211 | 20230908 | without root |
| MIPI | 20231227 | without root |
| MIPI | 20240131 | without root |
| LT9211 | 20230624, contains Magisk | with the installed Magisk |
| any other | – | only with Magisk; the image is patched on the controller when every check succeeds, and a warning is shown |

The build is shown under **System > This unit**. Without root access, H30NG cannot read an unknown boot image and declines the installation. The remaining functions of the app are still available.

One of the two 20230625 variants has been recognized and patched, but not yet started on a controller.

## Functions by component

| Component installed | Functions |
|---|---|
| App only | overview, telemetry and radio pages, mobile network, Ethernet mode, sharing |
| App and boot patch | power switches, USB-PD, fixed MAC address, SSH, Debian, boot screens, ADB while switched off, low-latency sound fix |
| App and stick firmware | CRSF, telemetry and Lua scripts on the trainer jack, extended channel settings, calibration |

The recommended configuration is all three.

## Internal radio and air units

| Component | Supported |
|---|---|
| Air unit | Skydroid R30, controller firmware 1.19 or H30NG 0.8 |
| Modem firmware | R11 (2023-08) recommended on both sides; R08 (2023-03) recognized |
| Radio system | 20230419, 20230816, 20231009 |

## External modules

| System | Tested with | Baud rates |
|---|---|---|
| ExpressLRS 4.1.0 | RadioMaster Nomad, GEPRC GemX receiver | 400k, 921k, 1.87M |
| mLRS 1.5 | Matek module | 400k recommended |

Other modules for an EdgeTX module bay (inverted CRSF on one wire) are expected to work, but have not been tested.
