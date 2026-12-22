"""Makes the soft light the car stands in: floor.png (a faintly lit floor, dark right under the car), beams.png (the
headlights on the ground) and tails.png (the taillights'). Smooth and small, with a little noise so dark steps don't band.
  python3 lights.py CAR.png OUTDIR [lamp y,y] [tail x,y x,y]     positions in the 1500 x 700 picture, front to the right"""
import sys, numpy as np
from PIL import Image, ImageFilter
CAR, OUT = sys.argv[1:3]
LAMPS = [float(v) for v in (sys.argv[3] if len(sys.argv) > 3 else "105,595").split(",")]
TAILS = [tuple(map(float, a.split(","))) for a in (sys.argv[4:] or ["30,150", "30,550"])]
rng = np.random.default_rng(5)
def grid(x0, y0, x1, y1, s): return np.meshgrid(np.arange(x0, x1, 1 / s) + .5 / s, np.arange(y0, y1, 1 / s) + .5 / s)
def smooth(a, b, x): t = np.clip((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t)
def save(name, a, rgb):
    v = np.clip(a * 255 + (rng.random(a.shape) - .5) * 1.0 * (a > 0.002), 0, 255).round().astype(np.uint8)
    im = np.zeros(a.shape + (4,), np.uint8); im[..., :3] = rgb; im[..., 3] = v; Image.fromarray(im).save(f"{OUT}/{name}.png", optimize=True)
# the floor: x -250..1750, y -300..1000, at half size
X, Y = grid(-250, -300, 1750, 1000, .5)
car = Image.new("L", (1000, 650), 0); car.paste(Image.open(CAR).convert("RGBA").getchannel("A").resize((750, 350), Image.LANCZOS), (125, 150))
near = np.asarray(car.filter(ImageFilter.GaussianBlur(9)), float) / 255; wide = np.asarray(car.filter(ImageFilter.GaussianBlur(26)), float) / 255
r = np.hypot((X - 750) / 1000, (Y - 350) / 650)
save("floor", .20 * (1 - smooth(.35, 1.0, r)) * (1 - .8 * np.clip(near * 1.2, 0, 1)) * (1 - .55 * wide), (150, 166, 190))
# a lamp's light on the ground: soft-edged, spreading and fading with distance
def pool(d, o, start, spread, reach): s = start + spread * np.maximum(d, 0); return np.exp(-(o / s) ** 2) * (start / s) ** .55 * smooth(-30, 40, d) * (1 - smooth(0, reach, d)) ** 1.5
X, Y = grid(1360, -300, 2060, 1000, .5)
b = 0
for y in LAMPS:
    out = -1 if y < 350 else 1; d = X - 1440
    b = b + .62 * pool(d, Y - y + out * .06 * d, 70, .40, 620) + .22 * pool(d, Y - y - out * .3 * d, 40, .5, 420)
save("beams", 1 - np.exp(-b * .8), (226, 239, 255))
X, Y = grid(-420, -200, 120, 900, .5)
b = 0
for x, y in TAILS: d = x - X; b = b + .75 * pool(d, Y - y - (-1 if y < 350 else 1) * .08 * d, 72, .34, 400)
save("tails", 1 - np.exp(-b * .8), (255, 34, 48))
