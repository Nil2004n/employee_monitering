#!/usr/bin/env python3
"""Writes users.json (salt + PBKDF2 hash, read by the gateway) and passwords.json (mode 0600, read by the tests only).
Synthetic local accounts; passwords are random per run. Usage: mkusers.py <outdir>"""
import hashlib, json, os, secrets, sys
out = sys.argv[1]
USERS = [("maya@example.test", "00000000-0000-4000-8000-0000000000d1"), ("eli@example.test", "00000000-0000-4000-8000-0000000000d2"),
         ("ana@example.test", "00000000-0000-4000-8000-0000000000d3"), ("sam@example.test", "00000000-0000-4000-8000-0000000000d4"),
         ("olive@example.test", "00000000-0000-4000-8000-0000000000d5"), ("nina@example.test", "00000000-0000-4000-8000-0000000000d6"),
         ("newt@example.test", "00000000-0000-4000-8000-0000000000d7")]
users, pw = [], {}
for email, uid in USERS:
    p = secrets.token_urlsafe(12); salt = os.urandom(16)
    users.append({"email": email, "id": uid, "salt": salt.hex(), "hash": hashlib.pbkdf2_hmac("sha256", p.encode(), salt, 100_000).hex()})
    pw[email] = p
open(os.path.join(out, "users.json"), "w").write(json.dumps(users))
fd = os.open(os.path.join(out, "passwords.json"), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
os.write(fd, json.dumps(pw, indent=1).encode()); os.close(fd)
