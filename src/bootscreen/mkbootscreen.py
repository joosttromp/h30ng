#!/usr/bin/env python3
"""H30NG boot screen builder (prototype for the app feature).

Makes the two user-replaceable boot visuals of a Skydroid H30 from one picture
(or an animated GIF / a folder of frames):
  logo.bmp           -> written raw to the 'logo' partition; shown by XBL DisplayDxe
                        from power-on until Android's boot animation starts.
                        Format = Skydroid's original: 1920x1200 landscape content,
                        rotated 90 deg CCW, stored 1200x1920, 32 bpp BGRA (A=ff), bottom-up,
                        BI_RGB, 54-byte header (both panel families shipped this).
  bootanimation.zip  -> /oem/media/bootanimation.zip (overrides the Skydroid one in
                        /system/media). desc 1920x1200, frames in part0/, zip STORED.
  preview.png        -> what the screen should look like.

Needs Pillow (~/h30/tools/img-venv). Usage:
  mkbootscreen.py IMAGE|GIF|DIR -o OUTDIR [--fit contain|cover] [--bg #000000] [--fps 10]
  mkbootscreen.py --test-pattern -o OUTDIR      # orientation test (arrows + labels)
"""
import argparse, io, os, struct, sys, zipfile
from PIL import Image, ImageDraw, ImageFont, ImageSequence

W, H = 1920, 1200


def fit(img, mode, bg):
    img = img.convert("RGB")
    canvas = Image.new("RGB", (W, H), bg)
    sw, sh = img.size
    s = (min if mode == "contain" else max)(W / sw, H / sh)
    nw, nh = max(1, round(sw * s)), max(1, round(sh * s))
    r = img.resize((nw, nh), Image.LANCZOS)
    canvas.paste(r, ((W - nw) // 2, (H - nh) // 2))
    return canvas


def logo_bmp(frame):
    """Skydroid layout: rotate landscape 90 deg CCW -> 1200x1920, 32bpp bottom-up BGRX."""
    p = frame.rotate(90, expand=True)  # PIL: positive = counter-clockwise
    pw, ph = p.size
    assert (pw, ph) == (1200, 1920)
    raw = p.convert("RGBA").tobytes("raw", "BGRA", 0, -1)  # bottom-up rows, B G R ff
    hdr = struct.pack("<2sIHHI", b"BM", 54 + len(raw), 0, 0, 54)
    dib = struct.pack("<IiiHHIIiiII", 40, pw, ph, 1, 32, 0, 0, 2835, 2835, 0, 0)
    return hdr + dib + raw


def boot_zip(frames, fps):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_STORED) as z:  # bootanimation requires STORED
        z.writestr("desc.txt", f"{W} {H} {fps}\np 0 0 part0\n")
        for i, f in enumerate(frames):
            b = io.BytesIO(); f.save(b, "PNG", optimize=True)
            z.writestr(f"part0/{i:04d}.png", b.getvalue())
    return buf.getvalue()


def test_pattern():
    im = Image.new("RGB", (W, H), "#101418")
    d = ImageDraw.Draw(im)
    try:
        f = ImageFont.truetype("DejaVuSans-Bold.ttf", 110); fs = ImageFont.truetype("DejaVuSans.ttf", 56)
    except OSError:
        f = fs = ImageFont.load_default()
    d.rectangle([0, 0, W - 1, H - 1], outline="#38E1FF", width=12)
    d.polygon([(W // 2, 40), (W // 2 - 90, 200), (W // 2 + 90, 200)], fill="#7CFFB2")
    d.text((W // 2, 260), "TOP", font=f, fill="#7CFFB2", anchor="mt")
    d.polygon([(40, H // 2), (200, H // 2 - 90), (200, H // 2 + 90)], fill="#FFB547")
    d.text((240, H // 2), "LEFT", font=f, fill="#FFB547", anchor="lm")
    d.text((W // 2, H // 2 + 40), "H30NG test 1920x1200", font=fs, fill="white", anchor="mm")
    d.text((W - 40, H - 40), "bottom-right", font=fs, fill="#FF9B9B", anchor="rb")
    return im


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src", nargs="?")
    ap.add_argument("-o", "--out", required=True)
    ap.add_argument("--fit", choices=["contain", "cover"], default="contain")
    ap.add_argument("--bg", default="#000000")
    ap.add_argument("--fps", type=int, default=10)
    ap.add_argument("--test-pattern", action="store_true")
    a = ap.parse_args()
    if a.test_pattern:
        frames = [test_pattern()]
    elif a.src and os.path.isdir(a.src):
        frames = [fit(Image.open(os.path.join(a.src, n)), a.fit, a.bg) for n in sorted(os.listdir(a.src))]
    elif a.src:
        src = Image.open(a.src)
        frames = [fit(fr.copy(), a.fit, a.bg) for fr in ImageSequence.Iterator(src)]
    else:
        ap.error("give an image, GIF or folder, or --test-pattern")
    os.makedirs(a.out, exist_ok=True)
    open(os.path.join(a.out, "logo.bmp"), "wb").write(logo_bmp(frames[0]))
    open(os.path.join(a.out, "bootanimation.zip"), "wb").write(boot_zip(frames, a.fps))
    frames[0].save(os.path.join(a.out, "preview.png"))
    print(f"{len(frames)} frame(s) -> {a.out}/logo.bmp, bootanimation.zip, preview.png")


if __name__ == "__main__":
    main()
