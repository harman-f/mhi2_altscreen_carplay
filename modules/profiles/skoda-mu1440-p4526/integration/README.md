# skoda-mu1440-p4526 / integration

Firmware-specific J9 classpath/loader, Type-111 PF ingress configuration, QNX startup and rollback overlays. Exact original lsd.jxe SHA-256 selects an adapter; do not substitute a train name or JXE file size.

This directory is part of the **same three-profile beta release**. Final system tests remain pending for the common beta; an empty directory is not a built adapter or target-side installation evidence.

## OEM files changed by transform (variants.list)

`variants.list` lists the stock files the installer rewrites with a pinned transform (no OEM bytes are shipped; stock bytes are verified first and the result hash is checked; uninstall restores the stock backup):

- `/mnt/system/etc/usblauncher_otg.lua` via `lua-rgi.awk` (RGI mm-ipod hook)
- `/mnt/system/etc/eso/production/smartphone_integrator.json` via `si-carplay.awk` (CarPlay environment)
- `/mnt/system/etc/mm/iap2.cfg` via `iap2-vehicle.awk` (announces PASCD vehicle speed and the VehicleStatus component with IDs 1235/1236 in the CarPlay Identify; engine type defaults to gas and can be changed later with `mibr-engine.ksh`)
