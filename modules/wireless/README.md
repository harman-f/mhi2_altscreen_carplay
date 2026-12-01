# wireless module

Optional add-on pieces for feeding a wireless CarPlay receiver's secondary
(alt-screen, stream 111) video into the existing MIBR DIRECT pipeline. Everything
here is off by default; without the feature marker the CarPlay module behaves
exactly as before.

## Bridge: `mibr-wcp-alt-bridge`

Source: `bridge/mibr_wcp_alt_bridge.c` (C99/POSIX, one `poll()` loop, QNX 6.5 safe).
Build: `tools/build_wcp_alt_bridge.sh` (QNX 6.5 ARMv7 toolchain image; CI builds it
in `build-mu1440-source.yml` and checks ARM/EABI5 and that only libc/libsocket are
needed). Host test: `tools/test_wcp_alt_bridge_host.sh`.

```
receiver --connect--> 127.0.0.1:<in-port, 9997>   bridge   127.0.0.1:<out-port, 19822> <--connect-- direct-ts-remux
```

- Input: exactly one client (a new one replaces the old one), raw Annex-B H.264.
  An access unit starts with an AUD (`00 00 00 01 09`). SPS/PPS are cached, an IDR
  is an AU containing NAL type 5. Input is always drained. A last AU without a
  following AUD is flushed after `--idle-flush-ms` (default 40) of silence.
- Output: exactly one client. Nothing is sent until a fresh SPS+PPS+IDR exists
  (cached SPS/PPS are inserted behind the AUD of an IDR that lacks them). On attach
  an IDR is requested: byte `K` on the input connection plus creation of
  `--force-idr-file` (default `/dev/shmem/alt_force_idr`). Requests are rate limited
  to one per 500 ms and retried every second while waiting for an IDR.
- Overflow: the AU queue is bounded (32 AUs and `--max-queue-bytes`, default 1 MiB).
  When full, queued AUs are dropped (a partially written AU is completed first),
  everything is discarded until the next IDR, and a new IDR is requested.
- Stream bytes are forwarded unchanged; pacing/retiming stays with direct-ts-remux.

### State contract (default prefix `/tmp/mibr-wcp-alt111`, `--state-prefix`)

| file | content |
| --- | --- |
| `.state` | `stopped`, `waiting` (listening / no input video) or `streaming` (first complete IDR seen) |
| `.heartbeat` | monotonic milliseconds as text, written atomically (tmp + rename), at most 4 Hz; first write on the first IDR, forced write for the first AU after the output client attached; removed when the input disconnects |
| `.port` | output port |
| `.pid` | bridge process id (lets a consumer detect a stale `streaming` state after a crash) |

On SIGTERM the bridge closes its sockets, removes heartbeat/port/pid and writes
`stopped`. SIGPIPE is ignored.

Options: `--in-port`, `--out-port`, `--state-prefix`, `--max-queue-bytes`,
`--force-idr-file`, `--idle-flush-ms`, `--log FILE` (default stderr).

### Source selection in the DIRECT supervisor

`modules/carplay/runtime/auto-direct/direct_ts_auto_supervisor.sh` keeps its
existing GEN2 source. Only if the marker
`config/features/mibr-wireless-alt111.enabled` exists, GEN2 is not `streaming`, and
the bridge reports `streaming` with a heartbeat file, a live `.pid` and a numeric
`.port`, the next DIRECT session reads from `tcp://127.0.0.1:<port>` instead of the
GEN2 tee. The choice is made between sessions and stays latched while a remux
runs; there is never more than one remux/isoTX2 writer. GEN2 has priority when
both sources stream. Host test: `tests/wcp_alt_supervisor_source_host.sh`.

Known limits: the supervisor still requires the CarPlay stack health check
(`smartphone_integrator` and `dio_manager` running); the sender decides frame rate
and geometry (no safe-area or zoom negotiation on this path).
