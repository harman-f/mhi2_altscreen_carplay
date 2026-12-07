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

## Build

```sh
QNX_TARGET=/path/to/qnx6 IAP2_LIB=/path/to/libiap2client.so.1 ./build.sh /tmp/rgi-out
```

The output's `SHA256SUMS` covers only the two files actually built. A passing compile
does not prove the fixed MU1440 driver offsets, runtime preload, HMI integration,
vehicle behavior, or a complete installation/rollback path. Those require separate
exact-target evidence.

## Wireless input

`mibr-rgi` has a second, optional input for wireless CarPlay: a RAM file `/dev/shmem/mibr-rgi.wireless` written by
the wireless CarPlay daemon (not part of this repository). It carries binary frames (magic `RGD1`, big-endian
`msgid` u16, `len` u32, then the complete iAP2 control message; format in `src/common/mibr_rgi_sink.h`). The
daemon mirrors 0x5201/0x5202/0x5204 of its Wi-Fi iAP2 session there and sends 0x5200/0x5203 itself, driven by the
same `/dev/shmem/mibr-rgi.want` file as the wired path. 0x5200/0x5203 frames are session markers that clear the
state. The frames feed the same parser and snapshot (`/dev/shmem/mibr-rgi.guidance`), so the HMI side is
unchanged. Without that file the helper behaves exactly as before. Host tests: `tests/run_host_tests.sh`.

`mibr-rgi --sink` is the way the wireless CarPlay runtime runs the helper in a wireless-only session (no mm-ipod parent): wireless
input only, no wired iAP2 start, ended by SIGTERM or by removing `features/rgi.on`. Exactly one helper writes the snapshot, the
pid in `/dev/shmem/mibr-rgi.owner`: a wired helper always takes the file over at its start and removes it at its end; a sink
helper stays idle while another live process owns it and claims it again, from the current end of the sink, when that process
is gone.
