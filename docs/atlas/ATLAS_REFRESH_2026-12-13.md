# MIB Atlas — public source refresh, 13 December 2026

Review cutoff: 13 Dec 2026, Europe/Berlin. Public GitHub repository-name searches since 6 Dec (MHI2, MHI2Q, MIB2, MST2, MH2P, CarPlay cluster), selected README/source-tree review and release checks. Incorporates the 25-record 6 Dec discovery batch, preserving the later filter popup fix. Seven additional repository records, not seven independently validated implementations. 12 native wireless research entries; historical 56 curated profiles and 22 capabilities remain unchanged. No independent vehicle testing or builds.

## New repository records

| Repository | Category | Target | Evidence and limits |
|---|---|---|---|
| [chrzanowy/mhi2-wireless-carplay](https://github.com/chrzanowy/mhi2-wireless-carplay) | Native wireless | VW MHI2 MU1161/P4512 | GPL-3.0-or-later C receiver airplayd, wlcpd and Java HMI sources; author reports daily use and tests 29 Nov/4 Dec. Companion mhi2-aid-carplay required. Combined installer pending; 9 Dec audio-clock and voice-buffer changes untested. MU1440 not supported. |
| [binarybase/mhi2-myaudi-dsi](https://github.com/binarybase/mhi2-myaudi-dsi) | Vehicle data / DSI | Audi MHI2 K3663 / QNX 6.5 ARMv7 | MIT native C DSI probe and JSON daemon without Java HMI; author reports read-only car test 19 Nov. Decoding/daemon require external DSI schema. Daemon also includes command functions, not read-only in all modes; no verified MU1440 port. |
| [brutalnoise/audi-mib2-ds1-gauge](https://github.com/brutalnoise/audi-mib2-ds1-gauge) | Performance gauges | Audi C7.5 S6 MHI2 K3663 + Dyno Spectrum DS1 | Author reports target-car testing; MMI gauges for boost, lambda, temperatures, knock and performance estimates from external DS1. Screens shown use simulated data; boot modification is firmware-specific. |
| [YsfYlmzTech/Qibla-Compass-Audi-A3-MHI2](https://github.com/YsfYlmzTech/Qibla-Compass-Audi-A3-MHI2) | OEM navigation / HMI | Audi A3 8V P5089/MU1326 | Author reports factory Qibla compass activation on exact target; installer package, no verified full implementation source or other trains. |
| [Bpm4Life/LEON-LAB](https://github.com/Bpm4Life/LEON-LAB) | Audio / BAP / emulation | SEAT Leon 5F P4708/MU1409 | Offline Python research toolkit; operator-reported five-band EQ and dataset recovery on 9 Dec; analog cluster navigation host PoC only, QNX boot partial. No on-unit implementation or universal support inferred. |
| [Hayumss/Android-Auto-Polo-6](https://github.com/Hayumss/Android-Auto-Polo-6) | Projection package | VW Polo AW MST2 P0478T/P0480T | RQL/Toolbox package adapted from CarPlay version; author explicitly has not tested Android Auto. Not independent receiver source. |
| [luanqibazao0123-bot/touareg-iccoa](https://github.com/luanqibazao0123-bot/touareg-iccoa) | Native ICCOA projection | VW Touareg CR7 MH2P/QNX 6.6 Tegra K1 | C11 and Java OSGi project for wired ICCOA CarLink (not Android Auto). Author vehicle demo for main display, hardware decoding and audio; cluster extension shown in demo is not included in public package. |

## Release and source updates

- [LuKa MHI2Q-2026-12-06](https://github.com/luka-dev/mib2q-carplay-rgi/releases/tag/MHI2Q-2026-12-06): Native factory Bluetooth/Wi-Fi release. Public Rust bootstrap and C integration source; factory AirPlay 210.81 retained, not an independent receiver. US P5087 capture 4 Dec, P5145/P5152 owner connection reports. CN adapter and calls/mic, multi-phone and cable takeover gates remain separate.
- [MIB Cluster Map v1.2.20](https://github.com/MacsInSpace/mib-cluster-map/releases/tag/v1.2.20): 11 Dec: even-sized CarPlay display negotiation fixes Audi 1440×455 windows; K3346 and these new fixes await vehicle validation. v1.2.19 expands AA to 20 more firmware trains (not car-tested); v1.2.18 adds author-tested AA HUD arrows on one K3663 A6.
- [Delphi MST2 v0.0.6](https://github.com/tetesh/mst2-delphi-mod/releases/tag/v0.0.6): 11 Dec prerelease: author explicitly warns not to install due to identified bugs. v0.0.4 adds FFmpeg 6.1.5/NEON, video optimizations and experimental AID12. No new vehicle acceptance inferred.
- [MH2P/PCM5 v1282](https://github.com/fifthBro/mh2p-cluster/releases/tag/v1282): 11 Dec: Porsche layouts, native map menu mode switching and Cayenne view controls; Audi experimental, long-drive freezes remain, no-VC/Q3 black-screen limitations.
- [CatPlay v0.39.0](https://github.com/catplay-labs/catplay/releases/tag/v0.39.0): 12 Dec: V821B Bluetooth UART firmware adjustment; v0.38.0 overlay keyframe and session/view handling changes. External dongle only; no new independent vehicle acceptance.
- [MIB Settings](https://github.com/MacsInSpace/mib-settings): Read-only settings page car-tested on VW Golf P4521_2 on 8 Dec; later scrolling and GEM toggle changes await retest; saving and HOME tile not yet demonstrated.
- [Car Assistant 0.8.1 Beta](https://github.com/Matze89x/ha-car-assistant/blob/main/carassistant/CHANGELOG.md): Changelog now lists plugin settings designer, individual door/window API channels and backup selection. Backend only; no new native MIB collector verified.
- [ContiTool v2.3.0-rc27](https://github.com/perkthefox/mqb_contitool/releases/tag/v2.3.0-rc27): 11 Dec preview; author still recommends stable v2.2.1a for daily J533 work. No universal ECU support or expanded independent acceptance.
- [MHI2Q-EVO](https://github.com/mlb-evo/mhi2q-evo): Pushed 11 Dec; README remains experimental, P5092 only, many features host/emulation-tested. No tagged release or new full vehicle acceptance established.
- [Omonob v3.2](https://github.com/omonob/VW-MHI2-Wireless-Carplay-Maps/releases/tag/v3.2): Latest tagged release unchanged; no new complete receiver source established in this review.

## Other reviewed projects

Latest observed tags remain chrzanowy/mhi2-aid-carplay v2.0.0, kamgurgul/mib2q-carplay v1.5, nadeem2626/mib2-wireless-carplay v1.0, tomasz-twardzicki/MHI2-Carplay-Maps MU1367-v1.6.7-e, MIBFlow v1.0.3, korhojoa/mib2-extenders v0.2.0, webbug-dev/mst2-cluster-nav-android-auto v1.2. Perk MST2 cluster-nav v1.1.1 is visible; v1.1.0 remains withdrawn. The Touareg cockpit-nav website is public but its linked implementation repository returned 404; not counted as a separate implementation. Other new fork search results were not scored without a distinct contribution audit. No fresh private community export or exhaustive per-fork review; no changes to historical scores or lineage claims.

## Priority for classic MHI2

The new chrzanowy repository contains first-party airplayd/src C files, Bluetooth bridge, wlcpd and HMI source, unlike stock-AirPlay reuse in LuKa's MHI2Q integration. It is an exact MU1161 implementation with companion dependencies, not a direct MU1440 install. The binarybase DSI probe offers a separate native vehicle-data reference. Source availability is not a license or compatibility clearance.
