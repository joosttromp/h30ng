# Boot screens

| Phase | Source | Displayed by |
|---|---|---|
| Logo after switching on | partition `logo`, one BMP at the beginning; shared by both slots | bootloader |
| Boot animation | `/oem/media/bootanimation.zip`, otherwise `/system/media/bootanimation.zip` | Android |
| Battery symbols while charging | contained in the bootloader | bootloader; cannot be changed |

**The last 64 KB of the logo partition contain H30NG settings for the charging mode.** Do not write to this area.

## Formats

| | LT9211 | MIPI |
|---|---|---|
| Logo size | 1919 × 1200 | 1200 × 1920 |
| Colour depth | 24 bit | 32 bit (B, G, R, 0xFF) |
| Orientation | inverted vertically | landscape image rotated 90° counterclockwise |
| Resolution field | 3780 ppm | 2835 ppm |
| File size | 6912054 bytes | 9216054 bytes |

If the format is incorrect, the bootloader displays its own Android logo.

The animation is a ZIP file **without compression** that contains `desc.txt` with the first line `1920 1200 <frames per second>` and PNG images. The file mode must be 0644.

## Storage location of the animation

Android starts the animation before the encrypted `/data` partition is available. The animation is therefore stored in `/oem`. The original file is kept as `bootanimation.orig`.
