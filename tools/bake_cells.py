"""Bake nested surface samples from the shipped portrait with the standard library."""

import math
from pathlib import Path
import random
import struct

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
COUNT = 24576
STEP = 0.027


def triangles():
    raw = (ASSETS / "portrait.mesh").read_bytes()
    vertices, indices = struct.unpack_from("<II", raw)
    end = 8 + vertices * 64
    assert end + indices * 2 == len(raw)
    points = list(struct.iter_unpack("<16f", raw[8:end]))
    for ids in struct.iter_unpack("<3H", raw[end:]):
        a, b, c = (points[i] for i in ids)
        if a[-1] in (-1, 1):  # Background and corneas stay smooth.
            continue
        yield ids, a, b, c


def samples(ids, a, b, c):
    # Rasterize in the dominant plane. Barycentric weights keep the
    # cell attached to its triangle during eyelid and jaw movement.
    u = [b[i] - a[i] for i in range(3)]
    v = [c[i] - a[i] for i in range(3)]
    det = [u[i] * v[j] - u[j] * v[i] for i, j in [(1, 2), (2, 0), (0, 1)]]
    axis = max(range(3), key=lambda k: abs(det[k]))
    if abs(det[axis]) < 1e-9:
        return
    i, j = (axis + 1) % 3, (axis + 2) % 3

    def grid(d):
        limits = (a[d], b[d], c[d])
        return range(math.ceil(min(limits) / STEP), math.floor(max(limits) / STEP) + 1)

    for col in grid(i):
        for row in grid(j):
            dx, dy = col * STEP - a[i], row * STEP - a[j]
            s = (dx * v[j] - dy * v[i]) / det[axis]
            t = (dy * u[i] - dx * u[j]) / det[axis]
            if min(s, t, 1 - s - t) < -1e-7:
                continue
            x, y, z = [a[k] + s * u[k] + t * v[k] for k in range(3)]
            if y < -3.34 or abs(x) > 1.86:
                continue
            if z > .95 and a[-1] == 0:
                if abs(y + 1.035) < .104 and abs(abs(x) - .29) < .202:
                    continue
                if abs(y + 1.613) < .116 and abs(x) < .242:
                    continue
            cell = tuple(round(q / STEP) for q in (x, y, z))
            weight = round(255 * s)
            other = min(255 - weight, round(255 * t))
            yield cell, struct.pack("<3H2B", *ids, weight, other)


def bake():
    cells = {}
    for triangle in triangles():
        cells.update(samples(*triangle))
    # Each lower tier is a spatially distributed prefix of the next.
    order = list(cells)
    random.Random(281).shuffle(order)
    selected = []
    for spacing in (4, 2, 1):
        seen = set()
        for key in order:
            bucket = tuple(i // spacing for i in key)
            if bucket in seen:
                continue
            seen.add(bucket)
            if key in cells:
                selected.append(cells.pop(key))
    if len(selected) < COUNT:
        raise ValueError(f"Only {len(selected)} surface samples")
    return b"".join(selected[:COUNT])


if __name__ == "__main__":
    (ASSETS / "portrait.cells").write_bytes(bake())
