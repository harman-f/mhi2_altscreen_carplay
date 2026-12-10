# Acknowledgements

This project exists because a lot of useful MIB2/MHI2 work was published before it.

## Luka / luka-dev

Special thanks to **Luka (`luka-dev`)** for substantial public groundwork around CarPlay/RGI,
MIB2 Java/JXE work and the QNX 6.5 ARMv7 toolchain.

Public projects used directly or as architectural references include:

- https://github.com/luka-dev/mib2q-carplay-rgi
- https://github.com/luka-dev/qnx65-armv7-toolchain
- https://github.com/luka-dev/jxe2jar

Several project decisions became much easier once those pieces were available publicly:

- treating route-guidance metadata separately from full-screen video;
- using small, focused native hooks rather than replacing more of the stack than necessary;
- reconstructing IBM J9/JXE Java in a reproducible way;
- building project-owned QNX/ARM components with a public toolchain;
- showing the phone battery level in the instrument cluster (Luka did a similar cluster battery display for Audi).

## Wireless CarPlay (in progress)

The native wireless CarPlay module for the MU1440 builds on public work of others. Special thanks to **Luka (`luka-dev`)**:
the wireless/AirPlay approach (iAP2 session daemon, hook structure, route guidance over the wireless link) follows
[luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi); the build environment is
[luka-dev/qnx65-armv7-toolchain](https://github.com/luka-dev/qnx65-armv7-toolchain) and Java/JXE reconstruction uses
[luka-dev/jxe2jar](https://github.com/luka-dev/jxe2jar). As in that project, the pairing part is built from an SDK that is not
published; this repository therefore contains no sources or binaries for it (see
[the module description](docs/installation/WIRELESS_NATIVE_MODULE.md)).

| Component | Author / project | License | Where it is used |
| --- | --- | --- | --- |
| Route-guidance TLV parser (`rgd_tlv.c/.h`, three framework headers), verbatim at commit `df73e061a29c4d996550716987f42a9243daa09a` | luka-dev, [mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi) | GPL-3.0 (upstream `LICENSE` is included beside the files) | Vendored in `modules/navigation/source/third_party/luka-rgd`; compiled into the route-guidance helper |
| Wireless/AirPlay architecture, RGI wire layout, iAP2 session design | luka-dev, mib2q-carplay-rgi | GPL-3.0 | Design reference; the daemon and hook of the unpublished payload are built from it and are **not** in this repository |
| QNX 6.5 ARMv7 toolchain | luka-dev, [qnx65-armv7-toolchain](https://github.com/luka-dev/qnx65-armv7-toolchain) | Mixed (several third-party components); not vendored | External build dependency |
| JXE to JAR reconstruction | luka-dev, [jxe2jar](https://github.com/luka-dev/jxe2jar) | See upstream; not vendored | External tool for local builds |
| iAP2 link layer and control session machine reference | f-io, LIVI (`iap2-link`, `iap2-csm`) | GPL-3.0-or-later | Reference of the unpublished payload build; no source from it is in this repository |
| `stb_image.h` v2.34, `stb_image_write.h` v1.19 | Sean Barrett, [nothings/stb](https://github.com/nothings/stb) | MIT or public domain (Unlicense), see end of each file | Vendored unmodified in `modules/navigation/source/third_party/stb`; cover decoding and encoding |
| `mlb-evo` / `mhi2q-evo` | EVO community projects | Check the upstream repository | Design reference only; not included here |

Apple SDK material (AccessorySDK/AirPlay, MFi), FDK-AAC and OEM firmware are **not** part of this repository and are not redistributed.
GPL-3.0 code taken from luka-dev is distributed here under its own GPL-3.0 terms; each file keeps its upstream notice. The upstream
files carry no "or later" grant, so binaries that link them are distributed under GPL-3.0 (compatible with this project's
GPL-3.0-or-later license).

The CarPlay UpMix hook (`modules/audio`) builds on Luka's hook framework and SCENE-based stereo upmix in
`mib2q-carplay-rgi` (GPL-3.0-or-later), pinned at commit `a63d54741839c7d30d32dd4e149f693856bcb0db`.

### Native wireless CarPlay on the MU1440 (beta10.3 state)

This port is based on the work of **Luka (`luka-dev`)** first and foremost: the wireless/AirPlay structure of the hook, the anchor points
in the MU1440 system programs that the hook and the call-site patches use, the route-guidance (RGI) layout and the way the OEM classes are
reconstructed (`jxe2jar`) all come from his public work in [luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi)
(GPL-3.0). The MU1440 anchor points, the native WCP session and the Java menu integration were then adapted and verified for this unit.
Further sources, each with its license, are listed in the table above (luka-dev, f-io / LIVI, yety-ua, Sean Barrett) and below.

Third-party audio decoders (APAC from luka-dev, FDK-AAC) are used **only by reference to the upstream project at a pinned version**, never
copied. No decoder source or binary is part of this repository (FDK-AAC and the Apple SDK material are not redistributed here).

The six OEM HMI class overrides of the earlier beta10.3 builds (`StateWLANMain`, `TargetASLNetworking`, `SystemEventDispatcherImpl`,
`TargetASLPhoneSetter`, `TelephoneBindingFactoryCarPlay`, `MobileServiceSupportCarPlay`) were removed again by the maintainer's decision of
2026-12-10; the build gates (`oem_const_gate`, `oem_id_gate`) stay.

## yety-ua

Thanks to **yety-ua** for [mhi2-k3346-carplay-audio-upmix](https://github.com/yety-ua/mhi2-k3346-carplay-audio-upmix)
(GPL-3.0-or-later), pinned at `feb077310a10ce9aef357ebb6467c549eca972ee`: the NVIDIA PCM sink, the QSA shim and the
stock-bridge approach that make the upmix reachable on a unit whose amplifier is fed through `libnvaudio` instead of QSA.
The CarPlay UpMix hook in `modules/audio` adapts these parts with changes.

## OneB1t

Thanks to **OneB1t** and contributors to:

https://github.com/OneB1t/VcMOSTRenderMqb

That work provided important public evidence and implementation context for the MQB Virtual Cockpit /
MOST rendering path.

## Public MHI2Q AltScreen / mirror work

The following public projects have been useful comparators:

- https://github.com/Lanye-z/MHI2Q-CarPlay-MMI-Mirror
- [yuedizhibo/MHI2Q-CarPlay-AltScreen](https://github.com/yuedizhibo/MHI2Q-CarPlay-AltScreen) — owner: yuedizhibo; separate Audi MHI2Q comparison

Their value here is primarily architectural and comparative: control-plane vocabulary, hook roles,
recovery structure and secondary-display behavior.

This project does not claim those implementations as its own and does not copy proprietary payloads
from commercial solutions.


## omonob/MHI2-Carplay-Maps (owner: omonob/QCDWJ) MU1440 AltScreen work

Thanks to the public [omonob/MHI2-Carplay-Maps](https://github.com/omonob/MHI2-Carplay-Maps) project.

Its MU1440/790/791 work has been a useful behavioral comparator for:

- secondary-display negotiation/profile choices;
- complete-AU/source-timestamp handling;
- keyframe request policy;
- MPEG-TS/MOST transport structure;
- routing/session lifecycle.

The project uses those observations as comparative evidence and reimplements behavior independently rather than
redistributing opaque/proprietary payloads.

## Steering-wheel and HMI prior art

Thanks to [y-batsianouski/mib2-voicecontrol-button-patch](https://github.com/y-batsianouski/mib2-voicecontrol-button-patch)
for a public MIB2 hardkey/listener implementation that provided a strong lead for the exact MU1440 ASL input audit.

Thanks also to [jilleb/mib2-toolbox](https://github.com/jilleb/mib2-toolbox) and other public MIB2 HMI work for
useful Java/bootclasspath/menu/runtime precedent. Exact-target MU1440 claims in this repository remain independently
gated and are not inferred solely from those projects.

## Wider MIB community

Additional public MIB2/JXE/HMI work from projects such as:

- `chefranov/mhi2-au37x-carplay`
- `JeniCzech92/lsdtool`
- `grajen3/mib2-lsd-patching`
- `adi961/mib2-android-auto-vc`

has helped reduce duplicated reverse engineering.

## AI-assisted engineering

AI-assisted tooling, including ChatGPT, has been used for:

- reverse-engineering hypothesis generation;
- source/binary comparison;
- code review;
- build/debug workflow design;
- test-plan construction;
- documentation.

AI output is not treated as evidence by itself. Claims in this repository are expected to trace back
to vehicle observations, binary evidence, reproducible builds or clearly identified prior art.

## lprot / MIB-Tools and public key-mapping contributors

Thanks to [lprot/MIB-Tools](https://github.com/lprot/MIB-Tools) and contributors to the original [MIB STD2 head-unit button-mapping discussion](https://github.com/olli991/mib-std2-pq-zr-toolbox/issues/7), including mrfixpl, for publishing a useful configuration-manager decoder and raw key-name cross-check. Its platform/firmware scope is different from our exact MU1440 unit: these numbers are credited as **public comparative prior art**, not represented as our own physical measurements.

## Input-map contributors welcome

The [public physical key/encoder table](docs/testing/MU1440_MFW_RAW_KEY_MAPPING.md) credits previous public implementation leads separately from our reference-vehicle observations and invites compatible-platform owners to share missing VIEW/Assist and head-unit button mappings. Upstream names here refer only to identified public repositories; this is not a list of private research sources, commercial payload suppliers or implied endorsements.

## Future contributors

If you provide a useful trace, target hash, patch, reverse-engineering finding or test result, please
add enough provenance that future maintainers can understand where it came from.

The goal is for credit and technical lineage to remain visible rather than disappearing into a
binary package.
