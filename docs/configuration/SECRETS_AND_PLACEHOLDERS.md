# Secrets and placeholders

Rule: **no key, password, Tailscale datum or internal address is ever committed.** Source, tests, documentation and templates contain only placeholders. Real values are entered on the SD card (or the unit) by the owner.

## Placeholder convention

`<NAME>`, `${NAME}` or `CHANGE_ME` mean "not configured". Tests and documentation that need an address use the documentation ranges 192.0.2.0/24, 198.51.100.0/24 or 203.0.113.0/24. `tools/check_secrets_placeholders.py` enforces this for every tracked text file (Tailscale 100.64.0.0/10 and fd7a:115c:a1e0::/48, `*.ts.net`, `tskey-`, private LAN ranges, Google/HERE keys, `password=`-style assignments, private keys). Known OEM facts (for example the modem link placeholder address of the unit) are listed with a reason in `tools/secrets-allowlist.txt`; real secrets or home/office addresses are never allowlisted. The scanner runs in `tools/audit_public_repo.py` and in the publication audit workflow.

## Where which value lives

| Value | Template in the repo | Real location on the SD card | Used by |
|---|---|---|---|
| MQTT broker (tailnet / LAN), user | `sd/mib-telemetry/telemetry.json.example`, `sd/mibr-config/secrets.conf.example` | `/fs/sda0/mib-telemetry/telemetry.json` (today), `/fs/sda0/mibr-config/secrets.conf` (target) | mibmqtt |
| MQTT password | file reference `mqtt_password_file` | `/fs/sda0/mib-telemetry/mqtt-password` (today), `mqtt_password` in secrets.conf (target) | mibmqtt |
| Tailscale auth key, control URL | file reference `authkey_file`, `control_url` | `/fs/sda0/mib-telemetry/authkey` (today), `tailscale_authkey` / `tailscale_control_url` (target) | mibmqtt (tsnet) |
| HERE API key | `traffic.key_file` | `/fs/sda0/mibr/here_api_key` (today), `here_api_key` (target) | live traffic |
| Google Maps key | `streetview.key_file` | `/fs/sda0/mibr/google_maps_api_key` (today), `google_maps_api_key` (target) | Street View |
| Tankerkoenig key | none | `tankerkoenig_api_key` in `/fs/sda0/mibr-config/options.conf` (today), secrets.conf (target) | fuel prices |
| Connect owner PIN | none | `connect_pin` in options.conf (today), secrets.conf (target) | Connect wizard |

Never in the repository, in release ZIPs, in logs, in status files, or over MQTT (mibmqtt does not publish them and they are not remotely configurable).

## Entering them on the SD card

1. Copy `sd/mibr-config/secrets.conf.example` to `mibr-config/secrets.conf` on the SD card; copy `sd/mib-telemetry/telemetry.json.example` to `mib-telemetry/telemetry.json`.
2. Replace every `<PLACEHOLDER>`. Passwords and the auth key go into the single-line files named by `mqtt_password_file` and `authkey_file`, not into the JSON.
3. Keep the card physically yours: the files are plain text. Remove the one-time auth key file after the unit has joined the tailnet if the key was single-use.
4. Never paste the filled files into issues, chats or pull requests.

`secrets.conf` has the header `MIBR_SECRETS/1` and `key=value` lines. The options grammar has no comment lines, so the file stays comment-free; see `sd/mibr-config/secrets.conf.README`.

## Transition and proposed read order

mibmqtt (separate repository) does **not** read `secrets.conf` yet. Today it uses `telemetry.json` with file references, plus `tankerkoenig_api_key` and `connect_pin` from `options.conf`. Proposed order once mibmqtt learns the file, highest priority first:

1. `secrets.conf` (new, secrets only)
2. `options.conf` (legacy keys, still honoured)
3. `telemetry.json` and its file references (legacy)

A value found in a higher source wins; a placeholder or empty value counts as unset and falls through. The menu/configurator must never write secrets into `options.conf` (it is generated from the HMI and exported) once secrets.conf is read.
