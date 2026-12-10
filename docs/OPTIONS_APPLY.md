# Options apply path and receipt (beta9)

One path for every change of `options.conf`:

1. The writer (menu HMI, configurator) builds the complete `MIBR_OPTIONS/1` text (key=value lines, last line `crc32=hhhhhhhh`)
   and puts it into the RAM request `/tmp/mibr-traffic-options.new` (atomic rename).
2. `mibr-telemetry.ksh` (supervisor) waits until the request stayed unchanged for 10 s (debounce, unchanged), then
   `apply_options`: header check, then `opts_validate` from `mibr-options.lib.sh`, which checks every line against the
   table `mibr-options.tab.sh` (generated from `modules/*/menu.registry.json`, `generate_catalog.py --blocks`):
   known key, valid value (enum / numeric range / token), crc32 line present and well formed, size limit.
3. Valid: SD assure, `mkdir -p` of the directory, copy to `options.conf.tmp`, `mv` over `options.conf`
   (atomic), request removed, note `OPTIONS_WRITTEN`, then the optional module hook
   (`$MIBR_ROOT/modules/connect/bin/connect-apply.ksh apply`, only if the file exists), then `mibmqtt` restart as before.
   Invalid: request removed, nothing written, note `OPTIONS_REQUEST_REJECTED bad=<keys>`.
4. Receipt `/tmp/mibr-options.ack` (RAM, atomic tmp+mv, written only when it changes):

```
MIBR_OPTIONS_ACK/1
generation=N          counts up per new receipt
result=OK|REJECTED|SD_FAIL
request_crc=hhhhhhhh  crc32 line of the request this receipt belongs to
keys=a,b,c            keys of the request
bad=x,y               only with REJECTED: offending keys (header, crc32-missing, size, table, <key>)
```

The HMI (`MibrTrafficOptions.ack()`) shows pending / applied / rejected / SD card not writable behind the traffic
rows by comparing `request_crc` with the crc of its own last request.

For the telemetry thread: the only change in the supervisor is `apply_options` (validation, ack, hook) and the
`. mibr-options.lib.sh` line near the top. Without the lib file the old behaviour is unchanged (no validation, no ack).
The crc32 value is not recomputed in ksh (no crc tool on the unit): the format is checked, the writers compute it.
Unknown keys reject the whole request, so a new options key must first appear in a module registry.
