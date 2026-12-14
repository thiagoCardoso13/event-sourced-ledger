#!/usr/bin/env python3
"""Renders docs/demo.gif from the recorded run in docs/demo_run.json. Needs Pillow (macOS font path)."""
import json

from PIL import Image, ImageDraw, ImageFont

BIG = ImageFont.truetype("/System/Library/Fonts/Menlo.ttc", 26)
HUGE = ImageFont.truetype("/System/Library/Fonts/Menlo.ttc", 44)
FONT = ImageFont.truetype("/System/Library/Fonts/Menlo.ttc", 16)
W, H = 900, 506
BG, FG, DIM, BAD, OK, GRID = (26, 26, 25), (255, 255, 255), (195, 194, 183), (235, 104, 52), (76, 194, 122), (56, 56, 53)
FRAMES = 60
run = json.load(open("docs/demo_run.json"))
top_value = max(1, *(s["wrongAccounts"] for name in ("unordered", "ordered") for s in run[name]["samples"]))


def upto(samples, fraction):
    """The samples recorded in the first part of a run, both runs replayed over the same share of their time."""
    limit = samples[-1]["seconds"] * fraction
    return [s for s in samples if s["seconds"] <= limit] or samples[:1]


def frame(fraction, done=False):
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.text((30, 20), "Same deposits, same code. One lock apart.", font=BIG, fill=FG)
    d.text((30, 56), f"{run['accounts']} accounts, {run['clients']} clients, audit running during the load", font=FONT, fill=DIM)
    for x, name, title, colour in [(30, "unordered", "without the lock", BAD), (465, "ordered", "with the lock", OK)]:
        samples = run[name]["samples"]
        shown = upto(samples, fraction)
        d.text((x, 100), title, font=FONT, fill=FG)
        d.text((x, 124), str(shown[-1]["wrongAccounts"]), font=HUGE, fill=colour)
        d.text((x, 180), "accounts with a wrong balance", font=FONT, fill=DIM)
        d.text((x, 208), f"{shown[-1]['events']:,} events projected", font=FONT, fill=DIM)
        left, right, top, bottom = x, x + 405, 250, 420
        d.line((left, bottom, right, bottom), fill=GRID, width=1)
        xy = [(left + s["seconds"] / samples[-1]["seconds"] * (right - left),
               bottom - s["wrongAccounts"] / top_value * (bottom - top)) for s in shown]
        if len(xy) > 1:
            d.line(xy, fill=colour, width=3)
        if done:
            d.text((x, 434), f"{run[name]['load']['perSecond']:,} requests/s", font=FONT, fill=FG)
    footer = "No error was raised: only the audit, replaying every event, saw it." if done else "replay of a recorded run"
    d.text((30, 470), footer, font=FONT, fill=FG if done else DIM)
    return img


frames = [frame(i / FRAMES) for i in range(FRAMES + 1)] + [frame(1, done=True)]
frames[0].save("docs/demo.gif", save_all=True, append_images=frames[1:], duration=[100] * (FRAMES + 1) + [5000],
               loop=0, optimize=True)
frames[-1].resize((1200, 675), Image.LANCZOS).save("docs/demo-card.jpg", quality=90)
print(len(frames), "frames")
