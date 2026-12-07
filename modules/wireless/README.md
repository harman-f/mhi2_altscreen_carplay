# wireless module (native, skeleton)

Optional module for native wireless CarPlay on the MU1440. Everything here is off by default: without the feature marker
(`config/features/mibr-wireless.enabled`) the unit behaves exactly as before, and an install never switches the module on.

**Status: skeleton.** The menu pages, the control script contract, the option files, the policy file, "forget" and the log
copy are implemented and host-tested. The runtime itself (patched btstack copy, wireless daemon, HMI hook preload) is not
shipped yet; its start order is written down in `runtime/mibr-wireless.ksh` (`start_runtime`) behind marked TODOs, and the
script reports only the capabilities that exist (`policy,forget,logs`).

Layout:

- `runtime/mibr-wireless.ksh` - control script (`on|off|status|boot|reconcile|start|start-bg|stop|disconnect|forget|set|collect-logs|selftest`).
- `runtime/mibr-wireless-btstack.ksh` - exec target of the `btstack` entry in `connectivity.json` (installed through the
  profile's connectivity variant row); fails safe to the stock program.
- `modules/profiles/skoda-mu1440-p4526/integration/connectivity-btstack.awk` - the one-line transform behind that row.
- Menu pages: `modules/menu/source/java/de/mibr/hmi/MibrWirelessMenu.java`, `MibrWirelessStatus.java`; catalog rows in
  `tools/menu-editor/function-catalog.json`.
- Broker: durable switches `wireless`, `wireless_usb`, `wireless_auto`, `wireless_keys`, `wireless_padmode`,
  `wireless_speed`, `wireless_internet`, `wireless_debug` (`modules/broker/source/mibr-control/mibr_durable_switch.c`) and
  the fixed-verb `WIRELESS_CTL` operation (`collect-logs`, `disconnect`, `forget`).
- Installer: optional-module mechanics in `installer/mibr-install.ksh` (variant continuity, `off` on uninstall, lsd.sh jar-list gate).

Host tests: `tests/wireless/`, `tests/installer/test_wireless_module.py`, `modules/menu/source/tests/MibrWirelessMenuTest.java`.
See `runtime/README.md` for the file contract and `docs/installation/WIRELESS_NATIVE_MODULE.md` for the user-facing description.
