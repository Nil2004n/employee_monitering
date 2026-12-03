#!/usr/bin/env python3
"""LOCAL DEMO ONLY. Writes a synthetic PNG for every object name in storage.objects (bucket evidence) into <dir>. Pure standard library; the images are
plain patterns with the word SYNTHETIC, no real screen content. Usage: mkobjects.py <host-socket-dir> <objects-dir>"""
import os, re, struct, subprocess, sys, zlib, hashlib
sock, out = sys.argv[1], sys.argv[2]
names = subprocess.run(["psql", "-X", "-q", "-At", "-h", sock, "-U", "postgres", "-d", "postgres", "-c", "select name from storage.objects where bucket_id='evidence'"], capture_output=True, text=True, check=True).stdout.split()
FONT = {"S": ["01111", "10000", "01110", "00001", "11110"], "Y": ["10001", "01010", "00100", "00100", "00100"], "N": ["10001", "11001", "10101", "10011", "10001"], "T": ["11111", "00100", "00100", "00100", "00100"],
        "H": ["10001", "10001", "11111", "10001", "10001"], "E": ["11111", "10000", "11110", "10000", "11111"], "I": ["11111", "00100", "00100", "00100", "11111"], "C": ["01111", "10000", "10000", "10000", "01111"]}
def png(name):
    w, h = 320, 180; seed = hashlib.sha256(name.encode()).digest(); base = (60 + seed[0] % 120, 60 + seed[1] % 120, 90 + seed[2] % 120)
    px = [[(min(255, base[0] + y // 3), min(255, base[1] + x // 4), base[2]) for x in range(w)] for y in range(h)]
    for y in range(h):
        for x in range(w):
            if (x + y) % 48 < 4: px[y][x] = (255, 255, 255)
            if x < 3 or y < 3 or x >= w - 3 or y >= h - 3: px[y][x] = (20, 20, 30)
    x0, y0, sc = 22, 76, 4
    for ci, ch in enumerate("SYNTHETIC"):
        for ry, row in enumerate(FONT[ch]):
            for rx, bit in enumerate(row):
                if bit == "1":
                    for dy in range(sc):
                        for dx in range(sc): px[y0 + ry * sc + dy][x0 + ci * 6 * sc + rx * sc + dx] = (255, 255, 255)
    raw = b"".join(b"\x00" + b"".join(bytes(c) for c in row) for row in px)
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
for n in names:
    if not re.fullmatch(r"[0-9a-f-]{36}/[0-9a-f-]{36}/[0-9a-f-]{36}\.png", n): continue
    path = os.path.join(out, n); os.makedirs(os.path.dirname(path), exist_ok=True); open(path, "wb").write(png(n))
print(f"{len(names)} synthetic images", file=sys.stderr)
