"""Byte-order repair of CONSTANT_Integer entries (old-converter jars): swap entry v -> swap(v) when swap(v) is an Integer
constant of the same-name OEM class and v is not. Everything else is left byte-identical. Prints what was done."""
import sys, zipfile, struct
import os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import oem_const_gate as g

def sw(v):
    r = int.from_bytes((v & 0xFFFFFFFF).to_bytes(4, 'big'), 'little'); return r - (1 << 32) if r >= 1 << 31 else r

def cp_int_offsets(d):
    n = struct.unpack_from('>H', d, 8)[0]; p = 10; i = 1; out = []
    while i < n:
        t = d[p]
        if t == 1: p += 3 + struct.unpack_from('>H', d, p + 1)[0]
        elif t == 3: out.append(p + 1); p += 5
        elif t in (4,): p += 5
        elif t in (5, 6): p += 9; i += 1
        elif t in (7, 8, 16, 19, 20): p += 3
        elif t in (9, 10, 11, 12, 17, 18): p += 5
        elif t == 15: p += 4
        else: raise ValueError('cp tag %d' % t)
        i += 1
    return out

def repair(cls_bytes, oem_bytes):
    ocp, _ = g.parse_class(oem_bytes)
    oi = {v for (k, v) in ocp if k == 'i'}
    d = bytearray(cls_bytes); log = []
    for off in cp_int_offsets(cls_bytes):
        v = struct.unpack_from('>i', d, off)[0]
        if v not in oi and sw(v) in oi:
            struct.pack_into('>i', d, off, sw(v)); log.append((v, sw(v)))
        elif v not in oi:
            log.append((v, None))
    return bytes(d), log

if __name__ == '__main__':
    src, oem, out = sys.argv[1:4]
    zo = zipfile.ZipFile(oem); zs = zipfile.ZipFile(src); zw = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED)
    for i in zs.infolist():
        b = zs.read(i.filename)
        if i.filename.endswith('.class'):
            nb, log = repair(b, zo.read(i.filename))
            sw_n = sum(1 for a, c in log if c is not None); keep = [a for a, c in log if c is None]
            print(i.filename, 'swapped', sw_n, 'kept-not-in-OEM', keep)
            b = nb
        zw.writestr(i, b)
    zw.close()
