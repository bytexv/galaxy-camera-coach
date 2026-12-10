#!/usr/bin/env python3
"""Verify an exported Stillpoint file and receipt offline with Python 3 and OpenSSL."""
import argparse
import base64
import hashlib
import hmac
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HEADER = b"Stillpoint capture receipt v1\n"
SIGNATURE = b"Signature-ECDSA-SHA256: "


def read_receipt(path):
    with path.open("rb") as source:
        text = source.read(8193)
    if len(text) > 8192 or not text.startswith(HEADER) or not text.endswith(b"\n"):
        raise ValueError("Unrecognized receipt")
    lines = text[len(HEADER):].splitlines(keepends=True)
    if not lines or not lines[-1].startswith(SIGNATURE) or b"\r" in text:
        raise ValueError("Invalid signature field")
    fields = {}
    for line in lines[:-1]:
        name, sep, value = line[:-1].partition(b": ")
        if not sep or not re.fullmatch(rb"[A-Za-z0-9-]{1,40}", name) or name in fields:
            raise ValueError("Invalid or duplicate field")
        fields[name] = value
    key = base64.b64decode(fields[b"Signer-SPKI-DER"], validate=True)
    sig = base64.b64decode(lines[-1][len(SIGNATURE):-1], validate=True)
    return fields, key, sig, HEADER + b"".join(lines[:-1])


def verify(args):
    fields, der, sig, payload = read_receipt(args.receipt)
    fingerprint = hashlib.sha256(der).hexdigest()
    if args.trusted_key_sha256 and not hmac.compare_digest(args.trusted_key_sha256.lower(), fingerprint):
        raise ValueError("Signing key differs from trusted fingerprint")
    with tempfile.TemporaryDirectory() as temp:
        key, signature = Path(temp) / "key.der", Path(temp) / "sig.der"
        key.write_bytes(der)
        signature.write_bytes(sig)
        # Convert SPKI to PEM for OpenSSL/LibreSSL compatibility.
        pem = Path(temp) / "key.pem"
        subprocess.run(["openssl", "ec", "-pubin", "-inform", "DER", "-in", str(key),
                        "-pubout", "-out", str(pem)], capture_output=True, check=True)
        checked = subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(pem),
                                  "-signature", str(signature)], input=payload, capture_output=True)
        if checked.returncode:
            raise ValueError("Receipt signature check failed")
    digest = hashlib.sha256()
    size = 0
    with args.media.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
            size += len(chunk)
    if str(size).encode() != fields[b"Bytes"] or digest.hexdigest().encode() != fields[b"SHA-256"]:
        raise ValueError("File bytes differ from receipt")
    kind = fields.get(b"Origin")
    if kind not in (b"camera-original", b"editor-derivative"):
        raise ValueError("Unknown receipt origin")
    print("File and signature match")
    print("Recorded origin:", kind.decode("ascii"))
    print("SHA-256:", digest.hexdigest())
    print("Signing key SHA-256:", fingerprint)
    if not args.trusted_key_sha256:
        print("Compare this fingerprint with a trusted copy from the capturing installation.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("media", type=Path)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--trusted-key-sha256", metavar="HEX",
                        help="require this independently obtained signing key fingerprint")
    args = parser.parse_args()
    try:
        verify(args)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError) as exc:
        print("Verification failed:", exc, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
