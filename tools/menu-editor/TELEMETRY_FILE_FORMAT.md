# MIBR telemetry files

Format v0, experimental. The configurator's "Telemetrie / Telemetry" tab writes these files. The unit-side consumer is not part of this release yet; nothing on the unit reads them today.

Signal candidates come from static analysis of the target firmware's vehicle data interfaces; values are unverified on hardware. `telemetry-catalog.json` (schema `mibr-telemetry-catalog/1`) lists them, all with `status: "candidate"`. The same JSON is embedded in the configurator page; a test keeps both identical.

## Folder

SD card root, extracted from `mibr-telemetry.zip`:

```text
mibr-telemetry/
  telemetry.json       settings, no secrets
  mqtt_password        MQTT password, exact bytes, no trailing newline
  tailscale_authkey    only if entered; one-time key
```

Paths on the unit (SD 1): `/net/mmx/fs/sda0/mibr-telemetry/...`. The unit creates `state/` and `logs/` itself.

## telemetry.json (schema 0)

UTF-8, LF line ends, fields in this order.

| Field | Value |
| --- | --- |
| `schema` | `0` |
| `vehicle_id` | slug `[a-z0-9_-]`, at most 32, default `mib` |
| `vehicle_name` | display name, default `MIB` |
| `tailnet_hostname` | DNS label; default `mib-<vehicle_id>` |
| `control_url` | optional `http(s)://` URL of a Headscale control server, else `""` |
| `state_dir` | `/net/mmx/fs/sda0/mibr-telemetry/state` |
| `authkey_file` | `/net/mmx/fs/sda0/mibr-telemetry/tailscale_authkey` |
| `broker` | MQTT broker `host:port` (port 1..65535), required, e.g. `100.64.0.10:1883` |
| `mqtt_user` | default `mib-car` |
| `mqtt_password_file` | `/net/mmx/fs/sda0/mibr-telemetry/mqtt_password` |
| `topic_prefix` | default `mib` |
| `discovery_prefix` | Home Assistant discovery prefix, default `homeassistant` |
| `mock_interval_s` | seconds, 5..3600, default 30 |
| `tsnet_log_file` | `/net/mmx/fs/sda0/mibr-telemetry/logs/tsnet.log` |
| `mock` | `true`: synthetic values instead of vehicle data; default `true` |
| `signals` | `[{key, enabled, interval_s}]`, one entry per catalog key in catalog order; `interval_s` 5..3600 |

Catalog defaults: enabled with 30 s are `fuel_level`, `range`, `odometer`, `speed`, `outside_temperature`, `consumption_long_term`, `ignition`, `locked`, `position`. `engine_speed`, `boost_pressure` and the two accelerations are off at 5 s. Everything else is off at 60 s.

## Secrets

- The MQTT password and the Tailscale auth key are typed into password fields and kept in memory only. They are not written to the project file, the browser backup, or the shared cloud document the editor syncs the menu through. After a reload they must be entered again.
- They appear only in the exported ZIP, as separate files. The ZIP is therefore sensitive: do not share it.
- The auth key is one-time. The unit is expected to delete `tailscale_authkey` after enrollment.
- A project file that contains secret fields has them dropped on load.

## Project file

`mibr-project/1` gets an optional top-level `telemetry` object: the non-secret settings above (`vehicle_id`, `vehicle_name`, `tailnet_hostname` (`""` = default), `control_url`, `broker`, `mqtt_user`, `topic_prefix`, `discovery_prefix`, `mock`, `interval_s`, `signals`) plus `version: 0`. Project files without it load with the defaults; unknown signal keys are ignored. Schema and version of the project stay `mibr-project/1` / `1`.

## Switches in options.conf

Three unit switches live with the other system options (tab "View-Konfigurator", card "Systemoptionen") and are exported to `mibr-config/options.conf`, not to `telemetry.json`. The telemetry service reads them at start and they override the matching `telemetry.json` values:

- `telemetry_enabled=on|off`: start the service from the SD card.
- `telemetry_ssh=on|off`: SSH forwarding over the tailnet (`ssh_forward.enabled`).
- `telemetry_uplink=lte_first|wlan_first|lte_only|wlan_only|system` (`uplink.mode`): which connection the telemetry service itself uses. `lte_first` (default) prefers LTE and falls back to the WLAN client after repeated failed health checks, returning once LTE has been stable for a while; `*_only` has no fallback; `system` follows the default route. Other unit services are not affected.

## Later

Non-secret fields may become remotely configurable over MQTT. Credentials stay on the SD card.
