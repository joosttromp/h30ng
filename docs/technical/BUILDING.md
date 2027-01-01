# Building

All parts are built without Gradle on Linux (arm64). The helper programs for the controller are compiled natively as static arm64 binaries; a cross compiler is required on other hosts.

## Components

| Component | Directory | Tools |
|---|---|---|
| App | `src/app` | Kotlin 2.0.21, Android 9 platform (`android.jar`), build-tools 34 (d8, apksigner), aapt2, JDK |
| Helper programs | `src/app/native`, `src/gamepad`, `src/bootpatch/patcher` | gcc |
| Lua host | `src/luahost` | gcc; Lua 5.3.6 |
| Stick firmware | `src/mcufw` | arm-none-eabi-gcc; Python with Unicorn for the emulator test |
| Air unit firmware | `src/airunit` | arm-none-eabi-gcc with newlib; lwIP 2.2.1 included; Python with Unicorn for the simulator |
| Boot patch | `src/bootpatch` | Python 3, bsdiff4, gcc, xz, openssl |
| SSH server | `src/bootpatch/ssh` | gcc; Dropbear 2025.88 |

The scripts look for their tools in the folder `h30/tools` of the home directory. Other places are set with environment variables:

| Variable | Contents |
|---|---|
| `H30_ABT` | folder with `kotlinc`, `android-9/android.jar`, `android-14/lib` (d8, apksigner) and `aosp-testkey` |
| `AAPT_LIBS` | libraries for aapt2, if it does not start with those of the system |
| `EMU_PYTHON` | Python with the package `unicorn` |

## App

```
cd src/app
SIGN=platform ./build.sh          # result: out/H30NG-system.apk
test/run.sh                       # tests of the telemetry decoder, the flight log and the air unit update
```

- `SIGN=platform` signs with the public platform test key of the Android Open Source Project and adds the shared user ID `android.uid.system`. Without it, the app has no system privileges.
- Changing between the two signatures requires the app to be uninstalled.
- After changing a helper program, copy the new binary to `assets/bin`; for the stick firmware to `assets/mcu`, for the boot patch to `assets/boot`.

## Stick firmware

```
cd src/mcufw
./build.sh                        # builds, runs the host tests and the emulator test
```

Test a modified firmware without a connected aircraft. A firmware that does not start can be replaced as described under [Recovery](../RECOVERY.md#stick-firmware).

## Air unit firmware

```
cd src/airunit
./build.sh                        # tests of the logic, then out/air.bin
./test_air.sh                     # the complete image in a simulated controller, with a network of its own
```

Copy the result to `src/app/assets/airunit/h30ng-air.bin`. The simulator models the serial ports, DMA, flash memory and the network chip in real time. It is too slow for serial speeds above 460800 baud.

## Boot patch

The packages for the first installation are created from the original boot images. These are the property of the manufacturer and are **not** part of this repository. To rebuild the packages, place the images of your own controller in `src/bootpatch/factory` as `<id>.img`, and set `H30_MAGISK` to the folder `lib/arm64-v8a` of the Magisk 26.1 APK. `images.json` lists the size and SHA-256 of each known image.

The patch program itself (`h30patch`) can be built and used without these images:

```
h30patch check <image> <LT9211|MIPI>
```

Results differ between hosts, because compression tools of different versions produce different output.
