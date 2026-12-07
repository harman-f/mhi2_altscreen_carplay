# wireless module (native)

Optional module for native wireless CarPlay on the MU1440. Everything here is off by default: without the feature marker
(`config/features/mibr-wireless.enabled`) the unit behaves exactly as before, and an install never switches the module on.

**Status: shell runtime implemented, payload delivered separately.** The menu pages, the control script contract, the option
files, the policy file, "forget", the log copy and the payload verification / start / stop logic are host-tested. The
binaries (owner chain, daemon, autoconf helper, hook, patched btstack) are not in this repository; without them the module stays stock.
See `docs/installation/WIRELESS_NATIVE_MODULE.md` ("Payload layout").

Layout:

- `runtime/mibr-wireless.ksh` - control script (`on|off|enable|disable|status|boot|reconcile|start|start-bg|stop|disconnect|forget|reset-identity|set|collect-logs|selftest`).
- `runtime/mibr-wireless-si.ksh` - exec target of the `smartphone_integrator` entry in `framework.json` (profile variant row,
  transform `framework-si.awk`); execs the stock SI unless every hash matches, then the module's `si_startup` (adapter +
  patched SI copy below `addons/wireless/si/`). The runtime asks it (`--decide`) whether SI mode or the standalone chain runs.
- `runtime/mibr-wireless-btstack.ksh` - exec target of the `btstack` entry in `connectivity.json` (installed through the
  profile's connectivity variant row); fails safe to the stock program.
- `modules/profiles/skoda-mu1440-p4526/integration/connectivity-btstack.awk` - the one-line transform behind that row.
- `modules/profiles/skoda-mu1440-p4526/integration/framework-si.awk` - the one-line transform of the SI launch entry.
- `runtime/mibr-wireless-pf.awk` - transform (`add` / `remove`) that builds the `uap0` firewall allowances from the stock pf profile; loaded live (never written to /etc) and re-applied by the `pf-watch` job of `mibr-wireless.ksh` (see `docs/installation/WIRELESS_NATIVE_MODULE.md`, "Firewall").
- Menu pages: `modules/menu/source/java/de/mibr/hmi/MibrWirelessMenu.java`, `MibrWirelessStatus.java`; catalog rows in
  `tools/menu-editor/function-catalog.json`.
- Broker: durable switches `wireless`, `wireless_usb`, `wireless_auto`, `wireless_keys`, `wireless_padmode`,
  `wireless_speed`, `wireless_internet`, `wireless_debug` (`modules/broker/source/mibr-control/mibr_durable_switch.c`) and
  the fixed-verb `WIRELESS_CTL` operation (`collect-logs`, `disconnect`, `forget`).
- Installer: optional-module mechanics in `installer/mibr-install.ksh` (variant continuity, `off` on uninstall, lsd.sh jar-list gate).

Host tests: `tests/wireless/`, `tests/installer/test_wireless_module.py`, `modules/menu/source/tests/MibrWirelessMenuTest.java`.
See `runtime/README.md` for the file contract and `docs/installation/WIRELESS_NATIVE_MODULE.md` for the user-facing description.
