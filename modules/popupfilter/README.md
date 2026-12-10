# popup filter (Skoda MU1440, beta10)

> **DEPRECATED, NO EFFECT (owner decision 2026-12-10).** The OEM HMI class overrides this section describes (`TargetASLNetworking`, `SystemEventDispatcherImpl`, `TargetASLPhoneSetter`) were dropped
> permanently: they lost the SIM/LTE state in the car. The jar is built without them, the switches below have no effect and no menu or
> configurator row any more. The registry entries stay (marked `deprecated`) only so that stored values and the migration list stay valid.
> The text below is kept as history.

Stock popups of the MU1440 HMI that the user can switch off or answer automatically. Everything defaults to the stock
behaviour; a missing, unreadable or damaged switch file, an unknown value and any exception also mean "stock".

| Switch (broker verb) | File below `/mnt/app/root/mibr/config/features/` | Values (first = default) | Effect |
|---|---|---|---|
| `popup_internet` (`POPUP_INTERNET`) | `popup-internet.conf` | `ask`, `allow`, `deny` | The data request ("Internet access") is answered like the yes/no button of the popup, also after a restart. `ask` = stock question. |
| `popup_sim_inserted` | `popup-sim-inserted.conf` | `show`, `hide` | Question after a new SIM was inserted (data only or phone too). `hide`: the HMI event 576 is dropped. |
| `popup_sim_dataonly` | `popup-sim-dataonly.conf` | `show`, `hide` | Notice "SIM data only" while CarPlay / Android Auto is connected (event 1410020). Only the display is suppressed. |
| `popup_sim_sap` | `popup-sim-sap.conf` | `show`, `hide` | Notice "SAP downgrade" (event 1410022). Only the display is suppressed. |

File format = every MIBR durable switch: line 1 magic (`MIBR_POPUP_INTERNET/1`, `MIBR_POPUP_SIM_INSERTED/1`,
`MIBR_POPUP_SIM_DATAONLY/1`, `MIBR_POPUP_SIM_SAP/1`), line 2 `revision=N`, line 3 `value=X`. The broker is the only writer,
the HMI reads the file directly (`de.mibr.hmi.MibrPopupGate`, re-read every 30 s or when the file changed). No boot script,
no supervisor hook: the switch files persist on flash and the gate reads them from the first request on.
State changes are logged to `/tmp/mibr-popup-gate.log` (64 KB at most).

## Where the gate acts (pinned lsd.jar sha256 57dc5e93..., P4526)

- `TargetASLNetworking.dsiDataConfigurationUpdateDataRequest` (OEM override, only this method differs): the sender of
  HMI event 15 asks the gate first; allow = `confirmInternetConnection = true; acceptDataRequest(100, true); onInternetBlockedByUserChanged(false)`,
  deny = `false / acceptDataRequest(100, false) / onInternetBlockedByUserChanged(true)`, exactly the two handlers of the popup buttons.
- `SystemEventDispatcherImpl.onSystemEvent` (OEM override): for the three SIM/NAD popup events only, `MibrPopupGate.dropEvent(id)`
  decides; true = the event is not queued, the popup never opens. No state waits for an answer (see README of the research folder).

Both OEM classes are private build inputs (`OEM_NETWORKING_SOURCE`, `OEM_EVENT_DISPATCHER_SOURCE`, see
`modules/menu/source/build.sh`); without them the jar builds without the filter and the stock popups stay.
`TargetASLNetworking` keeps its stock inner classes; `modules/menu/source/oem-stubs` are compile-only stubs that are never shipped.

## Rollback

All four switches to their defaults (or delete the files) = stock behaviour at once (re-read within 30 s). Removing the two
OEM classes from the HMI jar removes the filter completely.
