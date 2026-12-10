#!/usr/bin/env python3
"""Fail if a tracked text file contains a secret or an internal address.

Secrets, tailnet data and internal addresses never live in the repository; they
are placeholders (<NAME>, ${NAME}, CHANGE_ME) that are configured on the unit/SD.
Known OEM/documentation facts are listed with a reason in tools/secrets-allowlist.txt.

Output: path:line:rule   Exit code 1 on findings.
"""
from __future__ import annotations

import fnmatch
import ipaddress
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ALLOWLIST = Path(__file__).with_name("secrets-allowlist.txt")

IPV4 = re.compile(r"(?<![\w.])(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})(?![\w])(?!\.\d)")
TS_V6 = re.compile(r"fd7a:115c:a1e0:[0-9a-f:]*", re.I)
TS_NAME = re.compile(r"[A-Za-z0-9-]+\.ts\.net\b")
TSKEY = re.compile(r"tskey-[A-Za-z0-9_-]{6,}")
GOOGLE = re.compile(r"AIza[0-9A-Za-z_-]{35}")
HERE = re.compile(r"""(?i)\bapi_?key\b["']?\s*[:=]\s*["']?([A-Za-z0-9_-]{30,})""")
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", re.I)
UUID_CTX = re.compile(r"(?i)tankerkoenig|api_?key")
ASSIGN = re.compile(
    r"""(?i)\b(password|passwd|mqtt_pass(?:word)?|authkey|auth_key)\b["']?\s*[:=]\s*(["']?)([^\s"',;)}\]]+)""")
PRIVKEY = re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")

PLACEHOLDER = re.compile(r"^(<[A-Za-z0-9_ .-]+>|\$\{[A-Za-z0-9_]+\}|\$[A-Za-z_][A-Za-z0-9_]*|CHANGE_ME\w*|)$")
DOC_NETS = [ipaddress.ip_network(n) for n in ("192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24")]
TAILNET4 = ipaddress.ip_network("100.64.0.0/10")
PRIVATE = [ipaddress.ip_network(n) for n in ("192.168.0.0/16", "10.0.0.0/8", "172.16.0.0/12")]
BINARY_SUFFIXES = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".jar", ".so", ".zip", ".avcc", ".res", ".mcf",
                   ".ico", ".bin", ".gz", ".7z", ".pdf", ".class", ".ttf", ".woff", ".woff2"}


def load_allowlist():
    rules = []
    if not ALLOWLIST.exists():
        return rules
    for n, line in enumerate(ALLOWLIST.read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("|", 2)]
        if len(parts) != 3 or not all(parts):
            raise SystemExit("%s:%d: need 'path-glob | regex | reason'" % (ALLOWLIST.name, n))
        rules.append((parts[0], re.compile(parts[1]), parts[2]))
    return rules


def classify_ip(text):
    try:
        ip = ipaddress.ip_address(text)
    except ValueError:
        return None
    if ip.is_loopback or ip == ipaddress.ip_address("0.0.0.0"):
        return None
    if any(ip in n for n in DOC_NETS):
        return None
    if ip in TAILNET4:
        return "tailscale-ipv4"
    if any(ip in n for n in PRIVATE):
        return "private-lan-ip"
    return None


def scan_line(line):
    hits = []
    for m in IPV4.finditer(line):
        rule = classify_ip(m.group(1))
        if rule:
            hits.append(rule)
    if TS_V6.search(line):
        hits.append("tailscale-ipv6")
    if TS_NAME.search(line):
        hits.append("tailscale-name")
    if TSKEY.search(line):
        hits.append("tailscale-authkey")
    if GOOGLE.search(line):
        hits.append("google-api-key")
    for m in HERE.finditer(line):
        if not PLACEHOLDER.match(m.group(1)):
            hits.append("api-key-value")
    if UUID_CTX.search(line) and UUID.search(line):
        hits.append("uuid-near-apikey")
    for m in ASSIGN.finditer(line):
        val = m.group(3)
        if PLACEHOLDER.match(val) or val.startswith(("$", "<", "%", "{", "[", "(", "`")) or val in ("null", "true", "false", "None"):
            continue
        if not m.group(2) and not re.search(r"\d|[A-Z].*[a-z]|[a-z].*[A-Z]", val):
            continue  # bare lowercase word, e.g. prose "password=required"
        hits.append("secret-assignment")
    if PRIVKEY.search(line):
        hits.append("private-key")
    return hits


def tracked_files(root):
    out = subprocess.run(["git", "ls-files", "-z"], cwd=root, check=True, capture_output=True).stdout
    return [p for p in out.decode("utf-8").split("\0") if p]


def scan(root=ROOT, files=None, rules=None):
    rules = load_allowlist() if rules is None else rules
    findings = []
    for rel in files if files is not None else tracked_files(root):
        p = Path(root) / rel
        if p.suffix.lower() in BINARY_SUFFIXES or not p.is_file() or p.is_symlink():
            continue
        data = p.read_bytes()
        if b"\0" in data[:8192]:
            continue
        for n, line in enumerate(data.decode("utf-8", "replace").splitlines(), 1):
            for rule in scan_line(line):
                if any(fnmatch.fnmatch(rel, g) and rx.search(line) for g, rx, _ in rules):
                    continue
                findings.append((rel, n, rule))
    return findings


def self_test():
    cases = {
        "a=192.168.20.10": ["private-lan-ip"], "x 10.1.2.3": ["private-lan-ip"],
        "172.20.0.1": ["private-lan-ip"], "172.32.0.1": [], "100.100.1.2": ["tailscale-ipv4"],
        "100.63.0.1": [], "127.0.0.1 0.0.0.0 192.0.2.5 198.51.100.7 203.0.113.9": [],
        "fd7a:115c:a1e0::1": ["tailscale-ipv6"], "box.tail1234.ts.net": ["tailscale-name"],
        "tskey-auth-abc123def456": ["tailscale-authkey"], "mqtt_password=<MQTT_PASSWORD>": [],
        "password=${PW}": [], "password=CHANGE_ME": [], "mqtt_pass=hunter2x": ["secret-assignment"],
        '"authkey": "abc123XYZ"': ["secret-assignment"], "-----" + "BEGIN RSA PRIVATE" + " KEY-----": ["private-key"],
        "AIza" + "A" * 35: ["google-api-key"], "tankerkoenig 12345678-1234-1234-1234-123456789abc": ["uuid-near-apikey"],
        "apiKey=" + "a" * 40: ["api-key-value"], "apiKey=<HERE_API_KEY>": [],
        "version 1.2.3.4.5": [],
    }
    bad = [(k, scan_line(k), v) for k, v in cases.items() if scan_line(k) != v]
    for b in bad:
        print("SELFTEST FAIL: %r got %r want %r" % b, file=sys.stderr)
    if bad:
        return 1
    print("self-test ok (%d cases)" % len(cases))
    return 0


def main(argv):
    if "--self-test" in argv:
        rc = self_test()
        if rc or len(argv) == 1:
            return rc
    findings = scan()
    for rel, n, rule in findings:
        print("%s:%d:%s" % (rel, n, rule))
    if findings:
        print("%d finding(s); use <PLACEHOLDER> values or add a justified entry to tools/secrets-allowlist.txt" % len(findings),
              file=sys.stderr)
        return 1
    print("no secrets or internal addresses found")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
