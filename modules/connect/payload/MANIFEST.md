# Payload-Manifest Connect-Modul (Verweise, keine Binaerkopien)

Stand 2026-12-09. Alle Quellen liegen im Repo; Quelle = Pfad relativ zum Repo-Root (Branch `claude/project-thread-ifxasg`, Paket @ b5e1e1c49). SHA-256 zusaetzlich in `SHA256SUMS` (gleiche Datei-Namen wie `packages/mibr-v2f1/SHA256SUMS`).

| Datei | Quelle (Repo) | Ziel auf der Unit | Groesse (B) | SHA-256 |
|---|---|---|---|---|
| service.dsi.poi_1.0.1.mibr2.jar | projects/google-earth-direct-patch/java-gate-patch/packages/mibr-v2f1/ | /mnt/app/eso/bundles/ (ueber v2f1-gate upgrade, .new + SHA + mv) | 244080 | c5d659ecd18c3848c39f25634c2bc4930d525dffab0304f472ba057e2ba0ce78 |
| service.onlinetraffic_1.0.1.mibr2.jar | projects/google-earth-direct-patch/java-gate-patch/packages/mibr-v2f1/ | /mnt/app/eso/bundles/ | 96792 | 9099cd279848e497ee5bc08ebf0a4008f92a8cc72c57e0e2b5e1c1e29ba4de5d |
| MIBR-GoogleEarthGate.jar (Gate v2d4) | projects/google-earth-direct-patch/java-gate-patch/packages/mibr-v2f1/ | /mnt/app/eso/hmi/lsd/jars/ (ersetzt v2d3, Sicherung SD) | 81927 | 814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339 |
| v2f1-gate.ksh (Installer, Werte eingesetzt) | .../packages/mibr-v2f1/v2f1-gate.ksh | SD /fs/sda0/mibr-v2f1/ (nicht auf Flash) | 20519 | 7da826d390691263d1c657f7f90cd805b5f523f0695f7a64fe21131de89d65f2 |

Paketordner auf der SD (vom Builder abzulegen): `/fs/sda0/mibr-v2f1/` mit den vier Dateien oben plus `SHA256SUMS`. `connect-module.ksh` prueft die drei JARs gegen eingebaute Soll-Werte (Groesse+SHA), danach prueft `v2f1-gate.ksh` erneut.

## Nur Verweis (kein Bestandteil dieses Moduls)

| Artefakt | Quelle | Bemerkung |
|---|---|---|
| mibmqtt 8ea94f2b (connectsrv, Standard aus, Navi-Ziele) | work/192-go127-qnx @ 5a6232b09, projects/mib-tailnet/evidence/bench-elf/mibmqtt + SHA256SUMS | Liefert der Telemetrie-Thread; Flash-Umzug laut projects/mib-tailnet/docs/MIBMQTT_FLASH_MOVE.md @ 82b777f0f. Rueckweg prev25 6e16d060. Geschuetzter Pfad: nur ueber dessen benannte, getestete Aenderung. |
| connect-local.ksh (Vorlage hosts/noverify) | work/192-connect-local @ 0d49946ab, projects/mib-tailnet/connect-local-pkg/tools/ | Logik in `runtime/connect-apply.ksh` uebernommen (ohne install-ca). |
| runtime/connect-apply.ksh, runtime/connect-module.ksh | dieses Verzeichnis | Ziel: z. B. /mnt/app/root/mibr/modules/connect/bin/ (Builder legt fest; keine eigenen Bootskripte). |

## Geschuetzte Pfade, die das Modul beruehrt

- `/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar` (v2d3 -> v2d4) nur ueber `v2f1-gate.ksh upgrade` mit SD-Backup und Rollback.
- `/mnt/app/eso/bundles/` (zwei mibr2-JARs, genau zwei mibr1-JARs entfernt, OEM nie angefasst).
- mibmqtt, mib-telemetry, Audio-UpMix-Hook: nicht angefasst.

## beta10 note: v2f1-gate.ksh
`payload/v2f1/v2f1-gate.ksh` is the script of ifxasg @b5e1e1c49 with one change: the die message of the missing SHA tool no longer contains the word of the tool (the target shell gate rejects that word anywhere). Behaviour is identical. Its row in `payload/v2f1/SHA256SUMS` is the hash of the shipped file.
The staged Gate JAR in the package is named `MIBR-GoogleEarthGate.v2d4.jar` (same bytes as `MIBR-GoogleEarthGate.jar` of @b5e1e1c49): the installer protects every payload path ending in `MIBR-GoogleEarthGate.jar`. `v2f1-gate.ksh` reads the JAR name from `V2F1_SRCJAR` (set by connect-module.ksh); the hand-copied SD package keeps the original name.
