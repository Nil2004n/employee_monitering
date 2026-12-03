#!/usr/bin/env python3
"""REHEARSAL ONLY. Writes, for the local mock gateway, users.json (salt + PBKDF2 hash) for the six synthetic identities, and a credentials
file in the harness format with RANDOM LOCAL passwords (mode 0600). These passwords exist only in a throwaway local directory and have no
relation to any hosted account. Usage: rehearsal_users.py <outdir>"""
import hashlib, json, os, secrets, sys
out = sys.argv[1]
ROLES = {"M": "d1", "E1": "d2", "E2": "d3", "X": "d4", "O": "d5", "N": "d6"}
EMAIL = {"M": "xyz-hub-m@example.com", "E1": "xyz-hub-e1@example.com", "E2": "xyz-hub-e2@example.com", "X": "xyz-hub-x@example.com", "O": "xyz-hub-o@example.com", "N": "xyz-hub-n@example.com"}
users, creds = [], {}
for r, suffix in ROLES.items():
    pw = secrets.token_urlsafe(24); salt = os.urandom(16)
    users.append({"email": EMAIL[r], "id": f"3a000000-0000-4000-8000-0000000000{suffix}", "salt": salt.hex(), "hash": hashlib.pbkdf2_hmac("sha256", pw.encode(), salt, 100_000).hex()})
    creds[r] = {"email": EMAIL[r], "password": pw}
open(os.path.join(out, "users.json"), "w").write(json.dumps(users))
fd = os.open(os.path.join(out, "creds.json"), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
os.write(fd, json.dumps(creds).encode()); os.close(fd); os.chmod(os.path.join(out, "creds.json"), 0o600)
