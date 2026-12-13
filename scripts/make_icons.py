"""Gera os ícones do Zipt (Windows .ico, PNGs e mipmaps do Android) a partir de art/zipt-source.webp."""
import os
from collections import deque
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
src = Image.open(os.path.join(ROOT, "art", "zipt-source.webp")).convert("RGBA")
w, h = src.size

# 1) Fundo branco ligado às bordas vira transparente (flood fill), com borda suavizada.
px = src.load()
def whiteness(p):
    return (min(p[0], p[1], p[2]) - 200) / 55.0  # 0 = colorido, 1 = branco

seen = bytearray(w * h)
q = deque([(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)])
alpha = Image.new("L", (w, h), 255)
ap = alpha.load()
while q:
    x, y = q.popleft()
    if x < 0 or y < 0 or x >= w or y >= h or seen[y * w + x]:
        continue
    seen[y * w + x] = 1
    wh = whiteness(px[x, y])
    if wh <= 0:
        continue
    ap[x, y] = int(255 * (1 - min(1.0, wh / 0.85)))
    if wh >= 0.6:
        q.extend(((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)))
icon = src.copy()
icon.putalpha(alpha)
bbox = icon.getchannel("A").getbbox()
cx, cy = (bbox[0] + bbox[2]) / 2, (bbox[1] + bbox[3]) / 2
side = max(bbox[2] - bbox[0], bbox[3] - bbox[1])
icon = icon.crop((int(cx - side / 2), int(cy - side / 2), int(cx + side / 2), int(cy + side / 2)))

def save(img, *parts):
    path = os.path.join(ROOT, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True)

big = icon.resize((1024, 1024), Image.LANCZOS)
save(big, "art", "zipt.png")
save(icon.resize((512, 512), Image.LANCZOS), "desktop", "src", "main", "resources", "zipt.png")
save(icon.resize((384, 384), Image.LANCZOS), "android", "src", "main", "assets", "zipt_logo.png")
big.save(os.path.join(ROOT, "art", "zipt.ico"), sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])

# 2) Android: legado (quadrado arredondado e redondo) + adaptativo (fundo gradiente + arte a 80/108).
res = os.path.join("android", "src", "main", "res")
dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
inner = 0.06  # recorte interno: tira o aro e os cantos para o ícone redondo
interior = icon.crop((int(side * inner), int(side * inner), int(side * (1 - inner)), int(side * (1 - inner))))
for d, k in dens.items():
    n = int(48 * k)
    save(icon.resize((n, n), Image.LANCZOS), res, f"mipmap-{d}", "ic_launcher.png")
    r = interior.resize((n * 4, n * 4), Image.LANCZOS)
    m = Image.new("L", r.size, 0)
    ImageDraw.Draw(m).ellipse((0, 0, r.size[0] - 1, r.size[1] - 1), fill=255)
    round_icon = Image.new("RGBA", r.size, (0, 0, 0, 0))
    round_icon.paste(r, (0, 0), m)
    save(round_icon.resize((n, n), Image.LANCZOS), res, f"mipmap-{d}", "ic_launcher_round.png")
    full = int(108 * k)
    art = int(80 * k)
    fg = Image.new("RGBA", (full, full), (0, 0, 0, 0))
    a = icon.resize((art, art), Image.LANCZOS)
    fg.alpha_composite(a, ((full - art) // 2, (full - art) // 2))
    save(fg, res, f"mipmap-{d}", "ic_launcher_foreground.png")

# 3) Prévia de máscaras (círculo e squircle) para conferência visual.
prev = Image.new("RGBA", (3 * 340, 340), (235, 238, 245, 255))
fg = Image.open(os.path.join(ROOT, res, "mipmap-xxxhdpi", "ic_launcher_foreground.png"))
bg = Image.new("RGBA", fg.size)
gd = ImageDraw.Draw(bg)
for i in range(fg.size[0]):
    t = i / fg.size[0]
    gd.line([(i, 0), (i, fg.size[1])], fill=(int(4 + 40 * t), int(40 - 30 * t), int(150 - 10 * t), 255))
comp = Image.alpha_composite(bg, fg)
vis = comp.crop((72, 72, 432 - 72, 432 - 72)).resize((288, 288), Image.LANCZOS)
for i, shape in enumerate(["circle", "squircle", "square"]):
    m = Image.new("L", vis.size, 0)
    dr = ImageDraw.Draw(m)
    if shape == "circle":
        dr.ellipse((0, 0, 287, 287), fill=255)
    elif shape == "squircle":
        dr.rounded_rectangle((0, 0, 287, 287), radius=90, fill=255)
    else:
        dr.rectangle((0, 0, 287, 287), fill=255)
    prev.paste(vis, (26 + i * 340, 26), m)
prev.save(os.environ.get("ZIPT_ICON_PREVIEW", os.path.join(ROOT, "build-icon-preview.png")))
print("ícones gerados", bbox)
