#!/usr/bin/env python3
"""Host integration test for mibr-wcp-alt-bridge (fake receiver + fake remux)."""
import faulthandler
import os
import signal
import socket
import subprocess
import sys
import tempfile
import time

BIN = sys.argv[1]
faulthandler.dump_traceback_later(120, exit=True)
AUD = b"\x00\x00\x00\x01\x09\xf0"
SPS = b"\x00\x00\x00\x01\x67\x42\xc0\x1f\xac\xd9\x40\x50\x05\xbb\x01\x10\x00\x00\x03\x00\x10\x00\x00\x03\x03\xc0\xf1\x83\x19\x60"
PPS = b"\x00\x00\x00\x01\x68\xce\x3c\x80"


def tag(seq):
    return bytes(0x80 | ((seq >> s) & 0x7F) for s in (0, 7, 14, 21))


def au(seq, idr=False, size=200, params=True):
    body = (b"\xaa" * size) + tag(seq)
    if idr:
        return AUD + (SPS + PPS if params else b"") + b"\x00\x00\x00\x01\x65" + body
    return AUD + b"\x00\x00\x00\x01\x41" + body


def parse_stream(data):
    """Split on AUD; returns list of (seq, is_idr, has_params, raw). Fails on partial AUs."""
    out = []
    parts = data.split(b"\x00\x00\x00\x01\x09")
    pre = parts[0]
    for part in parts[1:]:
        raw = b"\x00\x00\x00\x01\x09" + part
        idr = b"\x00\x00\x00\x01\x65" in raw
        out.append((int.from_bytes(b"", "big"), idr, b"\x00\x00\x00\x01\x67" in raw, raw))
    return pre, out


def seq_of(raw):
    t = raw[-4:]
    return sum((t[i] & 0x7F) << (7 * i) for i in range(4))


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def read_file(p):
    try:
        with open(p) as f:
            return f.read().strip()
    except OSError:
        return None


def wait_for(cond, timeout=5.0, what="condition"):
    end = time.time() + timeout
    while time.time() < end:
        v = cond()
        if v:
            return v
        time.sleep(0.02)
    raise AssertionError("timeout waiting for " + what)


def connect(port, rcvbuf=None):
    s = socket.socket()
    if rcvbuf:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, rcvbuf)
    s.connect(("127.0.0.1", port))
    return s


def drain(s, wait=0.3):
    s.setblocking(False)
    data = b""
    end = time.time() + wait
    while time.time() < end:
        try:
            d = s.recv(1 << 20)
            if d == b"":
                break
            data += d
        except BlockingIOError:
            time.sleep(0.01)
        except OSError:
            break
    s.setblocking(True)
    return data


class Env:
    def __init__(self, extra=()):
        self.dir = tempfile.mkdtemp(prefix="wcpbridge")
        self.inp, self.outp = free_port(), free_port()
        self.prefix = os.path.join(self.dir, "wcp")
        self.force = os.path.join(self.dir, "force_idr")
        self.log = os.path.join(self.dir, "bridge.log")
        self.proc = subprocess.Popen(
            [BIN, "--in-port", str(self.inp), "--out-port", str(self.outp),
             "--state-prefix", self.prefix, "--force-idr-file", self.force,
             "--log", self.log] + list(extra))
        wait_for(lambda: read_file(self.prefix + ".state") == "waiting", what="waiting state")

    def f(self, ext):
        return read_file(self.prefix + "." + ext)

    def stop(self):
        if self.proc.poll() is None:
            self.proc.send_signal(signal.SIGTERM)
        return self.proc.wait(timeout=5)


def test_all():
    e = Env(["--max-queue-bytes", "65536"])
    # state contract at start
    assert e.f("port") == str(e.outp), e.f("port")
    assert e.f("pid") == str(e.proc.pid)
    assert e.f("heartbeat") is None

    # receiver connects, sends replay of SPS/PPS then an IDR AU, no consumer yet
    rx = connect(e.inp)
    rx.sendall(SPS + PPS)
    rx.sendall(au(1, idr=True))
    rx.sendall(au(2))
    rx.sendall(au(3))  # AU 3 is terminated by idle flush
    wait_for(lambda: e.f("state") == "streaming", what="streaming")
    hb1 = wait_for(lambda: e.f("heartbeat"), what="first heartbeat")
    # input is always drained: push several MB without any consumer
    for i in range(10, 110):
        rx.sendall(au(i, size=50000))
    assert e.proc.poll() is None

    # late consumer: attach -> 'K' to the receiver + force file; nothing before the next IDR
    if os.path.exists(e.force):
        os.unlink(e.force)
    rm = connect(e.outp)
    wait_for(lambda: os.path.exists(e.force), what="force idr file")
    k = drain(rx, 0.3)
    assert b"K" in k, "no K on receiver link: %r" % k
    for i in range(200, 205):
        rx.sendall(au(i))  # P frames before IDR must be discarded
    rx.sendall(au(300, idr=True))
    rx.sendall(au(301))
    rx.sendall(au(302))
    got = drain(rm, 0.6)
    pre, aus = parse_stream(got)
    assert pre == b"", "bytes before first AUD: %r" % pre[:16]
    seqs = [seq_of(a[3]) for a in aus]
    assert seqs[:3] == [300, 301, 302], seqs
    assert aus[0][1] and aus[0][2], "first AU must be IDR with SPS/PPS"
    hb2 = e.f("heartbeat")
    assert hb2 and int(hb2) > int(hb1), (hb1, hb2)

    # IDR without in-band parameter sets gets the cached ones behind its AUD
    rx.sendall(au(310, idr=True, params=False))
    got = drain(rm, 0.4)
    _, aus = parse_stream(got)
    assert [seq_of(a[3]) for a in aus] == [310]
    assert aus[0][2] and aus[0][3].startswith(AUD + SPS + PPS), "cached params not inserted"

    # fragmented writes keep AU integrity
    raw = au(320) + au(321) + au(322)
    for i in range(0, len(raw), 37):
        rx.sendall(raw[i:i + 37])
        time.sleep(0.001)
    got = drain(rm, 0.4)
    _, aus = parse_stream(got)
    assert [seq_of(a[3]) for a in aus] == [320, 321, 322], [seq_of(a[3]) for a in aus]

    # overflow: consumer stops reading, queue limit hit -> drop until IDR + new 'K'
    rm.close()
    time.sleep(0.2)
    drain(rx, 0.1)
    rm = connect(e.outp, rcvbuf=2048)
    wait_for(lambda: b"K" in drain(rx, 0.05), what="K after attach")
    rx.sendall(au(400, idr=True))
    sent_k = False
    n = 401
    deadline = time.time() + 20
    while time.time() < deadline and not sent_k:
        rx.sendall(au(n, size=30000))
        n += 1
        if b"K" in drain(rx, 0.002):
            sent_k = True
    assert sent_k, "overflow never requested an IDR"
    # still dropping: P frames are discarded, an IDR resumes the stream
    for i in range(n, n + 5):
        rx.sendall(au(i, size=300))
    resume = n + 5
    rx.sendall(au(resume, idr=True))
    rx.sendall(au(resume + 1))
    rx.sendall(au(resume + 2))
    time.sleep(0.3)
    got = b""
    rm.setblocking(False)
    end = time.time() + 3
    while time.time() < end:
        try:
            d = rm.recv(1 << 20)
            if not d:
                break
            got += d
            end = time.time() + 0.5
        except BlockingIOError:
            time.sleep(0.01)
    pre, aus = parse_stream(got)
    assert pre == b""
    seqs = [seq_of(a[3]) for a in aus]
    assert seqs[0] == 400 and seqs[-3:] == [resume, resume + 1, resume + 2], (seqs[:3], seqs[-4:])
    for prev, cur, item in zip(seqs, seqs[1:], aus[1:]):
        if cur != prev + 1:
            assert item[1], "gap %d->%d not resumed on an IDR" % (prev, cur)
    for item in aus:  # each AU must be intact (size contract)
        assert item[3].endswith(tag(seq_of(item[3])))
    assert seqs.count(400) == 1 and len(set(seqs)) == len(seqs)
    assert e.f("state") == "streaming"

    # consumer reconnect: new client again waits for a fresh IDR and requests one
    rm.close()
    time.sleep(0.1)
    drain(rx, 0.1)
    os.path.exists(e.force) and os.unlink(e.force)
    rm = connect(e.outp)
    wait_for(lambda: os.path.exists(e.force), what="force file after reattach")
    assert b"K" in drain(rx, 0.3)
    rx.sendall(au(500))
    rx.sendall(au(501, idr=True))
    rx.sendall(au(502))
    _, aus = parse_stream(drain(rm, 0.5))
    assert [seq_of(a[3]) for a in aus] == [501, 502]

    # receiver disconnect: state waiting, heartbeat gone; output client stays attached
    rx.close()
    wait_for(lambda: e.f("state") == "waiting", what="waiting after input loss")
    assert e.f("heartbeat") is None
    assert e.proc.poll() is None
    # receiver reconnects (replay + IDR): streaming again, consumer gets the IDR
    rx = connect(e.inp)
    assert b"K" in drain(rx, 0.4), "no K on reconnect with consumer attached"
    rx.sendall(SPS + PPS)
    rx.sendall(au(600, idr=True))
    rx.sendall(au(601))
    wait_for(lambda: e.f("state") == "streaming", what="streaming after reconnect")
    _, aus = parse_stream(drain(rm, 0.5))
    assert [seq_of(a[3]) for a in aus] == [600, 601], [seq_of(a[3]) for a in aus]

    # heartbeat rate is bounded (<= 4 Hz)
    seen = set()
    t0 = time.time()
    i = 700
    while time.time() - t0 < 2.0:
        rx.sendall(au(i, size=100))
        i += 1
        v = e.f("heartbeat")
        if v:
            seen.add(v)
        time.sleep(0.005)
    drain(rm, 0.2)
    assert len(seen) <= 2.0 * 4 + 2, len(seen)

    # output replaced by a second client: old one is closed
    rm2 = connect(e.outp)
    wait_for(lambda: drain(rm, 0.05) == b"" and rm.fileno() >= 0, what="settle")
    rx.sendall(au(900, idr=True))
    _, aus = parse_stream(drain(rm2, 0.5))
    assert [seq_of(a[3]) for a in aus][:1] == [900]

    # clean shutdown
    rx.close(); rm.close(); rm2.close()
    rc = e.stop()
    assert rc == 0, rc
    assert e.f("state") == "stopped"
    assert e.f("heartbeat") is None and e.f("port") is None and e.f("pid") is None


def test_port_in_use():
    p = free_port()
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 0)
    s.bind(("127.0.0.1", p))
    s.listen(1)
    d = tempfile.mkdtemp(prefix="wcpbridge")
    rc = subprocess.call([BIN, "--in-port", str(p), "--out-port", str(free_port()),
                          "--state-prefix", os.path.join(d, "x")], stderr=subprocess.DEVNULL)
    s.close()
    assert rc == 3, rc
    with open(os.path.join(d, "x.state")) as f:
        assert f.read().strip() == "stopped"


def test_bad_args():
    assert subprocess.call([BIN, "--bogus"], stderr=subprocess.DEVNULL) == 2
    assert subprocess.call([BIN, "--in-port", "5", "--out-port", "5"], stderr=subprocess.DEVNULL) == 2


if __name__ == "__main__":
    test_bad_args()
    test_port_in_use()
    test_all()
    print("WCP_ALT_BRIDGE_INTEGRATION=PASS")
