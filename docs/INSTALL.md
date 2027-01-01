# Installation

Allow about 30 minutes. Remove the propellers of any connected aircraft, and charge the controller to at least 50 %.

H30NG consists of three parts. They are installed from the app, in this order:

| Step | Part | Purpose |
|---|---|---|
| 1 | App | user interface and settings |
| 2 | Boot patch | access to power switches, USB-PD, SSH, boot screens |
| 3 | Stick firmware | CRSF modules, telemetry, extended channel settings |

Step 3 is optional if you only use the internal radio with the original channel layout.

## Before you start

- Check that your Android version is listed under [compatibility](COMPATIBILITY.md).
- Back up personal data. The installation does not erase it, but a recovery might.
- Note your current channel layout if you intend to return to the original stick firmware.

## 1. App

Download the APK from the releases page and open it on the controller, or install it from a computer:

```
adb install -r H30NG.apk
```

- Google Play Protect may offer to scan the app. Select **More details > Install without scanning**. An `adb install` waits without a message while this question is on the screen.
- H30NG is signed with the public Android test key, which the manufacturer also uses for the Android system of the H30. This gives the app system privileges without root. See [Security](LIMITATIONS.md#security) for the consequences.

## 2. Boot patch

The controller has two system slots, A and B. The patch is installed in the slot that is **not** in use. The running system remains unchanged and serves as a fallback.

1. Open **System** and select **Install boot patch…**.
2. Confirm the target slot. Its previous contents are replaced by a copy of the running system with the patch applied. Apps and data are shared by both slots and are kept.
3. Do not switch off the controller. The installation takes 2 to 5 minutes, and the result is verified.
4. Restart the controller.
5. Open **System** again. The page shows the active boot patch version.
6. Select **Save … to Downloads** to export the original boot image, and copy it to a computer. The copy on the controller is erased by a factory reset.

If the patched slot does not start, the bootloader returns to the previous slot after seven failed attempts. See [Recovery](RECOVERY.md#the-controller-does-not-start).

**Controllers with Magisk:** H30NG requests root access once. Select **Once**, not **Forever**: a permanent permission would apply to every app that runs as the system user. Magisk is kept. If Magisk is installed or updated later, it removes the boot patch; the app then reports that the patch must be reinstalled.

## 3. Stick firmware

The stick controller is a separate processor that reads the sticks and sends the channels to the radio or the module. It operates independently of Android.

1. Open **Sticks & channels** and select **Install H30NG firmware…**.
2. Confirm. The update takes about 15 seconds. The sticks are disabled during this time.
3. Check every stick, knob, switch and button on the same page.

After the first installation, the channels are set to **Mode 2, AETR, 1000–2000 µs**. The calibration is kept. The previous channel layout is not adopted: **check the channel assignment in your flight controller before flying.**

If the update is interrupted, start it again. See [Recovery](RECOVERY.md#stick-firmware).

## 4. Control link

Select the destination of the stick channels on the **Link** page:

- **Internal Skydroid radio:** continue with [Internal radio and air units](RADIO.md).
- **Trainer jack: CRSF:** continue with [ELRS and mLRS modules](MODULES.md).

Then verify the failsafe behaviour as described under [Safety](LIMITATIONS.md#before-the-first-flight).

## Updates

**System > Check for updates** looks for a new release on GitHub and installs it after confirmation. The app also indicates when it contains a newer boot patch or stick firmware. These are updated separately, by hand. Boot patch updates are written to the active slot and take effect after a restart.

## Removal

1. **Sticks & channels > From a file…**: write an original stick firmware image, if required. H30NG does not include one.
2. **System > Restore original…**: restore the original boot image, then restart.
3. Uninstall the app in the Android settings.

Settings and backups remain in `/data/system/h30ng` until a factory reset.
