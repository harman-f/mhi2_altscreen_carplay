# MIB Atlas — public source refresh, 24 December 2026

**Status: REFERENCE / public-source snapshot.** Review cutoff: **24 December 2026, Europe/Berlin**. Sources were checked via public GitHub repository metadata, releases, READMEs and selected source trees. Evidence is not an independent hardware test or full 22-feature rescore. [Interactive Atlas](../index.html) · [Previous review](ATLAS_REFRESH_2026-12-20.md) · [Maintenance rules](MAINTENANCE_RULES.md).

## Scope and inventory

| Surface | 20 Dec | 24 Dec | Notes |
| --- | ---: | ---: | --- |
| Historical curated comparison | 56 × 22 | 56 × 22 | 4 November 2026 baseline intact; 58 original candidates. |
| Native wireless research/integration | 14 | **16** | New devkapa and experimental CorsairCat native-on-HU integration. Not 16 independent receiver engines. |
| Additional discovery | 61 | **71** | 10 newly indexed public repositories; dates of creation and evidence differ. |
| Vehicle data, HA and tools | 47 | **52** | Five overlapping integration/tool references, not extra independent products. |
| Emulators and labs | 16 | 16 | No new evidence-scored emulator. |
| Source relationships | 44 | 44 | No fresh comprehensive fork comparison or new validated genealogy. |
| Filterable tables | 10 | 10 | Existing offline controls retained. |

This is a **targeted 21–24 December release and discovery pass**, not a fresh 152-repository exhaustive audit. Searches included MHI2, MIB2, MHI2Q, MST2, native wireless receivers, UI/HMI optimization, CarPlay/Android Auto, local QNX telemetry/Connect services and cockpit projects. Candidate forks and lookalike names were not counted as new implementations without independent technical evidence.

## What actually accelerates the native HMI?

**No validated general-purpose MIB2 OEM-HMI speed-up patch was found.** Existing contributions are subsystem-specific. Important distinctions:

| Project/source | Actual mechanism | Evidence boundary |
| --- | --- | --- |
| [CorsairCat PCM4 v0.7.11](https://github.com/CorsairCat/mhi2-pcm4-carplay-alt-cluster/releases/tag/v0.7.11) | Fix for an OEM “Loading Home” startup wait of 35–50 seconds after exiting the car with the CarPlay screen selected; show Home first, switch on phone connection. | Genuine HMI lifecycle/startup fix; **0.7.11 repair not yet vehicle-tested**. Porsche MHI2 PCM4, not Škoda MU1440. |
| [lindayi: decoder/MCD performance and recovery](https://github.com/lindayi/mib2-carplay-rgi-altscreen/blob/main/docs/upstream-baseline.md) | Stock decoder queue depth, MCD pacing and QNX priority, lazy EGL/shader warmup and a recovery option. | File-/firmware-guarded candidate for projection and cluster pipeline; public notes explicitly leave car acceptance of current performance patch open. Not a whole-HMI acceleration. |
| [LuKa frame rate/eGL](https://github.com/luka-dev/mib2q-carplay-rgi/blob/main/docs/altscreen-and-video/ALTSCREEN_FRAME_RATE.md) | EGL/Screen swap intervals, video timing and decoder/presentation path. | External screen/AltScreen pipeline; paper explicitly says earlier “phase lock” rationale was incorrect and asks for measured A/B. |
| [chrzanowy receiver](https://github.com/chrzanowy/mhi2-wireless-carplay) | Per-thread QNX scheduling, bounded queues and stale-frame dropping. | Wireless CarPlay receiver performance, not stock menu/UI speed. |
| [chefranov issue #19](https://github.com/chefranov/mhi2-au37x-carplay/issues/19) | OEM map rendering competes for graphics resources; cluster tile lag varies with map load/view/zoom. | Contributor observation and maintainer analysis; no published generic HMI fix. |
| [HightowerxXXx CarMenu Editor](https://github.com/HightowerxXXx/MHI2Q_CarMenu_Editor) and [tfourj MIB2-Patcher](https://github.com/tfourj/MIB2-Patcher) | Editing native car-menu assets and improving native control bindings/settings. | These are UI customization/function patches, **not measured global responsiveness improvements**. |

**Suggested MU1440 research methodology (not a modification claim):** profile J9/HMI CPU and GC, QNX scheduling/waits, dmdt/Screen/EGL/GPU contention, native navigation load, cold/warm startup and storage I/O. Use a read-only measurement baseline during OEM navigation, CarPlay centre-only, cluster video and no projection. Do not blanket-raise priorities or copy firmware-specific binary patches.

## 21–24 December: release and source changes

| Project | Latest checked version / publication | Scope and caveats |
| --- | --- | --- |
| [chrzanowy/mhi2-aid-carplay](https://github.com/chrzanowy/mhi2-aid-carplay/releases/tag/v2.2.3) | **v2.2.3**, 23 Dec | Stable combined installer, owner/author trial on precise **MU1161/P4512/AID791**. Wireless first connection, audio ducking, paused initial music improved. C receiver public; no general MU1440 port. |
| [tomasz-twardzicki/MHI2-Carplay-Maps](https://github.com/tomasz-twardzicki/MHI2-Carplay-Maps/releases/tag/MU1367-v1.7.1-e) | **MU1367-v1.7.1-e**, 21 Dec | Experimental open-receiver downstream, installation workflow based on tester feedback. New changes have host/emulator checks only; 18/19 Dec earlier drive does not validate revised installer. AID 791 only; not MU1440. |
| [congobg/Audi_WiFi_SmartPhone_AltScreen](https://github.com/congobg/Audi_WiFi_SmartPhone_AltScreen/releases/tag/5.8.2) | **5.8.2**, 22 Dec | Microphone one-way call correction, A3 black overlay and USB handover. Firmware-specific binary distribution, no full implementation source; mixed vehicle evidence. |
| [chefranov/mhi2-au37x-carplay](https://github.com/chefranov/mhi2-au37x-carplay/releases/tag/v1.2.14) | **v1.2.14**, 22 Dec | Wired takeover/deleted-phone handling. v1.2.13 recovery for some A3/Q2 trains was static/host checked but not car-tested. Native wireless remains opt-in beta and firmware-gated. |
| [MacsInSpace/mib-cluster-map](https://github.com/MacsInSpace/mib-cluster-map/releases/tag/v1.2.23) | **v1.2.23**, 22 Dec | Resumes cluster map after intermittent **1080p H.264 frames exceeding stock 512,000-byte decoder buffers**, by submitting smaller chunks. Contributor reports drive evidence; this is decoder robustness, not native menu speed. |
| [CorsairCat/mhi2-pcm4-carplay-alt-cluster](https://github.com/CorsairCat/mhi2-pcm4-carplay-alt-cluster/releases/tag/v0.7.11) | **v0.7.11**, 24 Dec | One universal PCM4 card with optional built-in wireless CarPlay across exact six firmware profiles; stock receiver/hooks with public GPL project code. Several earlier author car reports; EU MU1394 wireless untested, some CN boot/disconnect and JP pairing regressions open. Startup Home hang fix untested. |
| [tetesh/mst2-delphi-mod](https://github.com/tetesh/mst2-delphi-mod/releases/tag/v1.0.3) | **v1.0.3**, 21 Dec | Native-style HU settings page, switchable AID layout, recovery of late Java/HMI cleanup. Exact Delphi firmware acceptance applies; no generic performance upgrade. |
| [perkthefox/mqb_contitool](https://github.com/perkthefox/mqb_contitool/releases/tag/v2.3.0-rc55) | **v2.3.0-rc55**, 23 Dec | Diagnostic J533/FPK_E research preview and better recovery checks; the maintainer still recommends **v2.2.1a stable** for daily J533 work. Do not infer platform-wide hardware acceptance. |
| [LuKa MHI2Q](https://github.com/luka-dev/mib2q-carplay-rgi/releases/tag/MHI2Q-2026-12-19) | Tag still **19 Dec** (repacked installer uploaded 20 Dec) | No newer tagged release confirmed. QNX MHI2Q stock receiver integration with precise firmware gates; optional B&O J525 audio is not a Canton port. |
| [Omonob v3.2](https://github.com/omonob/VW-MHI2-Wireless-Carplay-Maps/releases/tag/v3.2) | Still **v3.2**, 17 Nov | No fresh complete receiver build source. Existing MU1440 user reports remain incomplete; unrelated open migration PR is not a new tagged release. |

Other previously reviewed CatPlay v0.40.0, fifthBro v1288 and their classifications are retained without invented new releases.

## Ten newly indexed repositories

| New record | Platform and evidence | Critical boundary |
| --- | --- | --- |
| [devkapa/mib2-wireless-carplay](https://github.com/devkapa/mib2-wireless-carplay) | Created **24 Dec 2026**; author reports native wireless CarPlay on a VW **MHI2_ER_VWG13_K4525/MU1367** with picture, audio, touch, Siri and vehicle controls. 477 source-tree entries, including own C/Java receiver/iAP2 code. | Three modified VW HMI classes omitted; no complete publicly buildable JAR or ready binaries; all own code **all rights reserved** until a licence is selected. Cluster route/call bindings host-only; no MU1440 port. |
| [simoneluconi/ha_mmi](https://github.com/simoneluconi/ha_mmi) | Created 21 Dec; GPL-3.0 native **QNX 6.5 DSITracer/HTTPS daemon** plus Home Assistant integration, OEM HMI page, notifications and optional SSH tunnel. Author one-car Audi **K3346** report. | Experimental target-specific HU→HA bridge, not a full service-list/MBB/Škoda Connect backend. Remote-command surface requires an independent security review before reuse. |
| [HightowerxXXx/MHI2Q_CarMenu_Editor](https://github.com/HightowerxXXx/MHI2Q_CarMenu_Editor) | Created 22 Dec; MIT browser-based offline CARMENU KZB viewer/editor. Author one Q5/P5092 car test for colour change. | Other menu replacements and other models PC-only. Visual design tool, not a CPU/GPU speed patch. |
| [TsvetomirGT/mst2-carplay-navigation-mfd](https://github.com/TsvetomirGT/mst2-carplay-navigation-mfd) | Created 22 Dec; Perk-derived MST2 PQ native cluster-guidance port. Author one Passat B7 **P0480T/H29.319.93** car report, Google Maps arrows. | Upstream-derived, firmware-gated, potentially destabilizing; Android Auto/Waze/other trains untested. |
| [TsvetomirGT/mst2-carplay-music-mfd](https://github.com/TsvetomirGT/mst2-carplay-music-mfd) | Created 22 Dec; MIT CarPlay title/artist/album on monochrome PQ MFA, author one P0480T car test. | H29.319.120 build-compatible but not car-tested; rebuild requires own OEM files. |
| [Unzensiert/mib2-delphi-carplay-cluster](https://github.com/Unzensiert/mib2-delphi-carplay-cluster) | Created 22 Dec; Delphi P0231D/MU0633 CarPlay media/call/guidance modifications, PC test sources. | **Explicitly no physical vehicle or bench-unit test.** Exact version, higher-risk preload interception. |
| [PaulMoore2018/Skoda-MIB2-Tools](https://github.com/PaulMoore2018/Skoda-MIB2-Tools) | Created 21 Dec; Škoda Octavia **MST2_EU_SK_ZR_P0480T**, one-car report for startup-drive-mode setting and black-themed OEM HMI. | Drive-mode utility/skin, no measured HMI acceleration and not Harman MU1440. |
| [Bpm4Life/mib2-carplay-enhanced](https://github.com/Bpm4Life/mib2-carplay-enhanced) | Created 21 Dec; H40/P4708/MU1409 analogue cluster CarPlay metadata/guidance research. | Documentation and host PoC only; no installable car-test source for new arrows. |
| [Bpm4Life/mib2-eq-tools](https://github.com/Bpm4Life/mib2-eq-tools) | Created 21 Dec; MIT five-band EQ read-only parser/host tests for SEAT P4708/MU1409. | Does not change the vehicle, amplifier tune or performance. |
| [tfourj/MIB2-Patcher](https://github.com/tfourj/MIB2-Patcher) | Modular native Audi MHI2 HMI/terminal-mode menu and hard-key fixes, exact K3663_1/MU1425 author tests. | Not a general UI speed tool. Other firmware profiles not necessarily car-accepted; no MU1440 support. |

Other new forks searched this round, including an audio 5.1 planning branch, were not counted as independent deployed solutions without such evidence. [li-shanglai/MHI2Q-CarPlay-AltScreen](https://github.com/li-shanglai/MHI2Q-CarPlay-AltScreen) references a claimed large CPU reduction after moving auxiliary colour conversion to GPU, but this is an MHI2Q projection fork and not independent evidence of faster factory menus or a general QNX speed patch.

## Connect/telemetry status

The closest previously identified on-HU service backend remains [binarybase/mhi2-here-online-traffic](https://github.com/binarybase/mhi2-here-online-traffic), with actual traffic/POI/relay claims but independent MBB service-list mode emulator-only. No additional public full multi-brand Connect replacement with demonstrated **MU1440** operation was established during this targeted pass.

The newly discovered [ha_mmi](https://github.com/simoneluconi/ha_mmi) is an important separate local telemetry direction: built-in DSI data, HTTPS to HA, and optional remote commands over LTE, rather than a manufacturer-cloud API. The single K3346 car test does not establish a native Škoda MU1440 build or authorization/security of its remote-control facilities.

## Method and compatibility

Source release, executable package, host simulation, author car report and independent vehicle acceptance are different levels. A github.com repository may contain full source, partial source that needs OEM classes, binaries only, or an unpublished licence. Treat these separately. Use the exact firmware/SoC/cluster before adapting any patch. No QNX binaries, OEM decompilation output, keys, private archives or screenshots were republished.

The Atlas page remains offline/self-contained, with 9 topic tabs and 10 functioning research filters. Historic 56 curated scores × 22 original features remain unchanged; this is a dated evidence extension only. CI, final PR and successful GitHub Pages deployment are separate publication gates recorded by their GitHub Actions links in the associated PR.
