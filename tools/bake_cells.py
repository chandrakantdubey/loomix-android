"""Build the articulated hologram and its nested surface samples with Python 3."""

import math
from pathlib import Path
import random
import struct

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
COUNT = 24576
STEP = 0.023
HEAD, RECEIVER, NECK, BODY, SHOULDER, COLLAR = range(6)


def normal(a, b, c, d):
    u = [x - y for x, y in zip(a, b)]
    v = [x - y for x, y in zip(c, d)]
    n = [u[i] * v[j] - u[j] * v[i] for i, j in [(1, 2), (2, 0), (0, 1)]]
    length = math.hypot(*n)
    return [x / length for x in n]


def build_mesh():
    # Rest coordinates are relative to the neck pivot. The region selects the joint
    # and material in both the surface and instanced vertex programs.
    vertices = [(x, y, 0, 0, 0, 1, -1) for x, y in [(-1, -1), (1, -1), (1, 1), (-1, 1)]]
    faces = [(0, 1, 2), (0, 2, 3)]

    def loft(region, profile, transform=lambda x, y, z: (x, y, z), segments=80):
        # Horizontal rings, from bottom to top. Entries are height, radii and depth offset.
        rings = []
        for y, rx, rz, dz in profile:
            rings.append([transform(rx * math.sin(angle), y, dz + rz * math.cos(angle))
                          for angle in (math.tau * i / segments for i in range(segments))])
        start = len(vertices)
        for row, ring in enumerate(rings):
            first = start + row * segments
            for i, point in enumerate(ring):
                j = (i + 1) % segments
                n = normal(ring[j], ring[i - 1], rings[min(row + 1, len(rings) - 1)][i],
                           rings[max(0, row - 1)][i])
                vertices.append((*point, *n, region))
                if row:
                    a, b = first + i, first + j
                    faces.extend([(a - segments, b - segments, a), (a, b - segments, b)])

    loft(HEAD, [
        (-.53, .01, .01, .23), (-.52, .21, .28, .22), (-.47, .39, .48, .18),
        (-.35, .59, .66, .13), (-.18, .74, .79, .08), (.02, .85, .885, .045),
        (.26, .93, .945, .015), (.49, .97, .97, 0), (.73, .98, .975, -.01),
        (.91, .96, .95, -.02), (1.08, .91, .90, -.03), (1.24, .82, .81, -.04),
        (1.38, .68, .68, -.045), (1.49, .50, .52, -.05), (1.566, .29, .31, -.05),
        (1.595, .12, .14, -.05), (1.60, .005, .005, -.05),
    ], segments=112)
    for side in (-1, 1):
        loft(RECEIVER, [
            (.80, .28, .28, 0), (.94, .36, .36, 0), (1.005, .365, .365, 0),
            (1.054, .32, .32, 0), (1.071, .28, .28, 0), (1.078, .215, .215, 0),
            (1.079, .17, .17, 0), (1.06, .14, .14, 0), (1.061, .001, .001, 0),
        ], lambda x, y, z: (side * y, .41 - side * x, z - .04), 64)
        loft(SHOULDER, [
            (-1.96, .54, .45, 0), (-1.72, .59, .50, 0), (-1.47, .59, .49, 0),
            (-1.32, .54, .45, 0), (-1.19, .44, .39, 0), (-1.13, .32, .31, 0),
            (-1.10, .15, .19, 0), (-1.09, .01, .01, 0),
        ], lambda x, y, z: (side * 1.26 + x, y - .30 * side * x, z - .12), 64)

    loft(NECK, [(-1.22, .44, .40, -.1), (-.82, .35, .35, -.1),
                (-.62, .35, .35, -.1), (-.27, .45, .46, -.1)])
    loft(BODY, [(-2.08, 1.36, .62, 0), (-1.66, 1.42, .64, 0),
                (-1.39, 1.35, .61, 0), (-1.18, 1.18, .56, -.03),
                (-1.04, .92, .52, -.05), (-.93, .56, .44, -.075)])
    loft(COLLAR, [(-1.20, .71, .56, -.04), (-1.12, .73, .60, -.04),
                  (-.87, .59, .51, -.07), (-.835, .57, .50, -.07), (-.84, .40, .37, -.07)],
         lambda x, y, z: (x, y - .27 * z, z))

    mesh = bytearray(struct.pack("<II", len(vertices), len(faces) * 3))
    for vertex in vertices:
        mesh.extend(struct.pack("<7f", *vertex))
    for face in faces:
        mesh.extend(struct.pack("<3H", *face))
    return mesh


def triangles(raw):
    vertices, indices = struct.unpack_from("<II", raw)
    end = 8 + vertices * 28
    assert end + indices * 2 == len(raw)
    points = list(struct.iter_unpack("<7f", raw[8:end]))
    for ids in struct.iter_unpack("<3H", raw[end:]):
        a, b, c = (points[i] for i in ids)
        if a[-1] in (-1, RECEIVER, NECK, COLLAR):
            continue
        yield ids, a, b, c


def samples(ids, a, b, c):
    # Rasterize in the dominant plane. Barycentric weights keep the
    # cell attached to its triangle during joint motion.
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
            # Keep the visor and its luminous rim clear of attached cells.
            if a[-1] == HEAD and z > .26 and (x / .85) ** 4 + ((y - .475 - .16 * x * x) / .716) ** 4 < 1.12:
                continue
            cell = tuple(round(q / STEP) for q in (x, y, z))
            weight = round(255 * s)
            other = min(255 - weight, round(255 * t))
            yield cell, struct.pack("<3H2B", *ids, weight, other)


def bake(mesh):
    cells = {}
    for triangle in triangles(mesh):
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
    model = build_mesh()
    cells = bake(model)
    (ASSETS / "portrait.mesh").write_bytes(model)
    (ASSETS / "portrait.cells").write_bytes(cells)
