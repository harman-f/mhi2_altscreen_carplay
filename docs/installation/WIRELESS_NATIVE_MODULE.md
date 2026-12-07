# Wireless CarPlay (Beta) - native module skeleton

This describes the optional wireless CarPlay module for the MU1440 as it exists in the source tree. It is a skeleton:
the menu and control contract exist and are host-tested, the wireless runtime itself is not shipped. It is **not tested
on a vehicle** and never enabled by an install.

## Menu

When the module is installed, the root menu shows **Wireless CarPlay (Beta)** with five pages:

- **Status** - overall state, connection phase (Bluetooth, iAP2, WLAN, session), connected iPhone, channel, last error.
- **Verbindung** - Wireless CarPlay on/off (default off, applies after a restart), USB CarPlay on/off, connect automatically,
  disconnect (only while connected), forget the remembered iPhone (tap twice).
- **Bedienung** - console keys open CarPlay, touchpad mode (cursor or D-pad), cursor speed.
- **Netzwerk** - internet for devices on the car WLAN.
- **Diagnose** - collect logs to the SD card, debug level.

Rows whose function the runtime does not report yet are hidden, and a page without a visible row is hidden too. With the
current skeleton only the status page, the connection page (switch, USB, automatic connect, forget) and the diagnostics
page (logs, debug level) are visible.

## Persistent state

Choices are broker switches under `config/features/` (`wireless*.conf`). Everything the module keeps lives in
`/mnt/persist/mibr/wireless/` (small files only; backups and logs go to the SD card or `/tmp`, never to internal flash):

| path | content |
| --- | --- |
| `policy.conf` | the menu policy, rendered from the broker switches before the module starts |
| `identity.bin` | the accessory pairing identity (owned by the daemon, never copied into logs) |
| `peers/peer-<hex40>` | one file per paired iPhone, owned by the hook (several iPhones are supported; the most recently used one, `last_used=bt:<MAC>` in `policy.conf`, is tried first) |

The directory is created by the shell runtime as root with mode 0700 (the hook only tightens it). "Forget remembered iPhone" removes `peers/peer-*` (one or all) and clears `last_used`; `identity.bin` is deleted only by the explicit SSH verb `mibr-wireless.ksh reset-identity`.

## Switching off

`mibr-wireless.ksh off` (SSH), the menu switch plus a restart, or the MIBR kill switch. Uninstalling the package runs `off`
first and removes the module's files, the connectivity variant and the lsd.sh gate.

See `modules/wireless/runtime/README.md` for the file contract.
