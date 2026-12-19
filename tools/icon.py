import sys, numpy as np
from PIL import Image, ImageFilter, ImageChops, ImageDraw
root = sys.argv[1]
src = Image.open('/root/.local/share/carrender/cabin-render.png').convert('RGBA').rotate(90, expand=True)
A = np.array(src.getchannel('A')) > 60
# solid: every column filled from its top to its bottom (closes the notches at nose and tail), then
# every row from its left to its right
for x in range(A.shape[1]):
    ys = np.nonzero(A[:, x])[0]
    if len(ys): A[ys[0]:ys[-1] + 1, x] = True
for y in range(A.shape[0]):
    xs = np.nonzero(A[y])[0]
    if len(xs): A[y, xs[0]:xs[-1] + 1] = True
a = Image.fromarray((A * 255).astype(np.uint8)); a = a.crop(a.getbbox())

def icon(P, full):
    Z = 4; N = P * Z
    vis = N if full else N * 72 / 108
    c = N / 2
    lw = vis * 0.042
    img = Image.new('L', (N, N), 0); d = ImageDraw.Draw(img)
    rr = vis / 2 - lw * 0.5 - vis * 0.02
    d.ellipse((c - rr, c - rr, c + rr, c + rr), outline=255, width=int(lw * 0.8))
    ch = int(vis * 0.64); cw = int(a.width * ch / a.height)
    m = a.resize((cw, ch), Image.LANCZOS).filter(ImageFilter.GaussianBlur(ch / 300)).point(lambda v: 255 if v > 128 else 0)
    edge = ImageChops.subtract(m, m.filter(ImageFilter.MinFilter(int(lw) | 1)))
    img.paste(255, (int(c - cw / 2), int(c - ch / 2)), edge)
    th = ch * 0.16; sw = lw * 0.75; gapw = th * 0.30; foot = th * 0.42
    x0 = c - (sw + gapw + sw + foot) / 2; y0 = c - th / 2
    d.rectangle((x0, y0, x0 + sw, y0 + th), fill=255)
    lx = x0 + sw + gapw
    d.rectangle((lx, y0, lx + sw, y0 + th), fill=255)
    d.rectangle((lx, y0 + th - sw, lx + sw + foot, y0 + th), fill=255)
    out = img.resize((P, P), Image.LANCZOS)
    rgba = Image.new('RGBA', (P, P), (255, 255, 255, 255)); rgba.putalpha(out)
    if full:
        bg = Image.new('RGBA', (P, P), (0, 0, 0, 0))
        disc = Image.new('L', (P, P), 0); ImageDraw.Draw(disc).ellipse((0, 0, P - 1, P - 1), fill=255)
        bg.paste((0, 0, 0, 255), (0, 0), disc); bg.alpha_composite(rgba); return bg
    return rgba

for name, px in (('xxxhdpi', 432), ('xxhdpi', 324), ('xhdpi', 216), ('hdpi', 162), ('mdpi', 108)):
    dd = f'{root}/app/src/main/res/mipmap-{name}'
    icon(px, False).save(f'{dd}/ic_launcher_fg.png')
    icon(px * 4 // 9 * 2, True).save(f'{dd}/ic_launcher.png')
fg = icon(432, False); P = 432; v = int(P * 72 / 108); o = (P - v) // 2
view = Image.new('RGBA', (P, P), (0, 0, 0, 255)); view.alpha_composite(fg); view = view.crop((o, o, o + v, o + v))
mask = Image.new('L', (v, v), 0); ImageDraw.Draw(mask).ellipse((0, 0, v - 1, v - 1), fill=255)
big = Image.new('RGBA', (v + 40, v + 40), (60, 60, 60, 255)); big.paste(view, (20, 20), mask)
small = big.resize((96, 96), Image.LANCZOS)
sheet = Image.new('RGBA', (v + 40 + 130, v + 40), (60, 60, 60, 255)); sheet.paste(big, (0, 0)); sheet.paste(small, (v + 60, 20))
sheet.save('/tmp/claude-0/s/605216166519/scratchpad/icon-preview.png')
