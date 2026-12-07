# MU1440 Route Guidance source build

This directory builds two QNX ARM outputs: `libmibr_rgi_ipod.so` and `mibr-rgi`.
The `mm-ipod` launcher wrapper is published separately as `../runtime/mm-ipod-rgi.sh`; this directory contains no installer or deployable kit.
The output manifest covers only these two artifacts.

## Inputs

- `QNX_TARGET`: QNX 6.5 ARMv7 target sysroot.
- `IAP2_LIB`: caller-supplied, locally obtained MU1440 `libiap2client.so.1`.
  The build requires SHA-256 `c33021b21c5656886e64964efcf806fddb4259027c3c1ed396522e7a44adfdea`.
  Firmware library bytes are not included here. The hash is the identity of the
  previously analyzed MU1440 input, not a license to redistribute it.
- That exact library has a `DT_NEEDED` dependency on `libstrm.so.1`, which is supplied
  by the target firmware, not by the public QNX toolchain. The link leaves shared-library
  references unresolved for runtime resolution; this does not package or validate
  `libstrm.so.1`.
- Clang and LLD compatible with the source's QNX 6.5 ABI settings.
- Host `sha256sum` and `awk` for the input identity check and output manifest.

The RGD TLV parser is vendored from GPL-3.0 upstream source; see
[`third_party/luka-rgd/UPSTREAM.md`](third_party/luka-rgd/UPSTREAM.md).

The now-playing cover is decoded and re-encoded with the vendored public-domain stb headers
(`third_party/stb`, see its `UPSTREAM.md`).

## Wired calls, now playing and cover (mibr-rgi)

Besides route guidance the helper reads the stock iAP2 driver's PPS objects
`/ramdisk/pps/iap2/telephony` and `/ramdisk/pps/iap2/nowplaying` (text, `Key::value` lines; they
exist only while a phone is connected, a missing object means "no session") every ~300 ms and writes
`/dev/shmem/mibr-call.state`, `/dev/shmem/mibr-np.state` and `/dev/shmem/mibr-np-cover-<crc32>.png`
(format v1, `key=value`, one write, last line `end=1`). The unit holds no cover file, only the
artwork transfer identifier and size, so the image bytes are fetched through `libiap2client`
(`iap2_filexfer_read`, fallback `iap2_nowplay_getartwork`; return semantics unverified, return
codes are logged) whenever the identifier, title or album changes. The HMI command file
`/dev/shmem/mibr-call.cmd` (`seq=<n> cmd=accept|end|swap id=<uuid>`) is polled and sent as
AcceptCall/EndCall/SwapCalls control messages (ids still to be verified against a capture). The
parts follow the HMI switches `features/carplay-calls-cockpit.conf` and
`features/carplay-cover-cockpit.conf` (default on, `value=off` disables). Host tests:
`sh tests/run_mibr_media_test.sh`.

## Build

```sh
QNX_TARGET=/path/to/qnx6 IAP2_LIB=/path/to/libiap2client.so.1 ./build.sh /tmp/rgi-out
```

The output's `SHA256SUMS` covers only the two files actually built. A passing compile
does not prove the fixed MU1440 driver offsets, runtime preload, HMI integration,
vehicle behavior, or a complete installation/rollback path. Those require separate
exact-target evidence.
