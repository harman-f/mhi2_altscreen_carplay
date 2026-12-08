# Third-party notices, prior art and attribution

This project is independent research. The repository's GPL-3.0-or-later license applies to original project material unless otherwise stated; it does **not** relicense third-party software, firmware, Apple components, OEM binaries or commercial implementations.

## Attribution policy

### MU1440 source-only modules

The R38 GEN2/vehicle-data adapters, canonical settings core, source-time parity worker, R49 supervisor, R50 owner and its publication safety correction, R46 MIBR/3 controller, and R48 OEM-menu adapter are independently authored project source under GPL-3.0-or-later. Original public reference source is identified by commit `324b4f249883bb707e0d0a8995b2b6b5fe23be25` where applicable. The four flat-color scroll images have [separate first-party provenance](modules/menu/source/assets/scroll/README.md).

IBM J9, original firmware/JAR APIs, locally prepared OEM class bodies, and OEM tile/skin artwork are external inputs and retain their owners' rights. They are not redistributed or relicensed here. The Java build's target-derived output remains local. This source publication includes no proprietary DirectVCPolicy source bodies. The P1 boot probe is independently authored and published as source under `modules/menu/source/extender-p1`; it ships no OEM class and needs the unit's own `lsd.jar` only as a local compile input. See [source scope and exclusions](docs/build/MU1440_R50_SOURCE.md).

We try to distinguish three cases.

### 1. Open-source upstream work

Open-source projects that materially informed the implementation should be credited with:

- project/author;
- original repository;
- exact commit/tag where relevant;
- original license;
- what was learned or reused.

If code is actually incorporated, its license obligations must be followed.

### 2. Public technical prior art

Public forum posts, write-ups, videos, logs, diagrams and other published observations may be cited as prior art. Citation does not imply that the original author endorses this project.

### 3. Proprietary / leaked / commercial implementations

Where a proprietary, leaked or commercial binary has been examined for interoperability research:

- it is treated as **evidence/prior art**, not as project source;
- this repository should not claim authorship of it;
- unclear authorship should not be "filled in" by guesswork;
- the original package should not be mirrored merely because it was available elsewhere;
- findings should be re-expressed as independent observations, architecture notes, tests or clean implementation work.

A useful attribution pattern is:

> Comparative research was informed by an independently obtained third-party implementation. The original binary/code is not distributed by this project. Observations are documented only to understand protocol, lifecycle or compatibility behavior.

## Known upstream / prior art

### OneB1t — VcMOSTRenderMqb

Project: `OneB1t/VcMOSTRenderMqb`

Role in this research: important prior art for the MQB QNX/EGL -> DMDT/MOST -> Virtual Cockpit output path.

License observed upstream: The Unlicense / public domain dedication.

### MIB Toolbox

Project: `jilleb/mib2-toolbox` and the wider MIB Toolbox community.

Role in this research: tooling, platform knowledge and open MIB2 engineering practice.

License observed upstream: MIT for the referenced repository.

### M.I.B. / More Incredible Bash community

The wider M.I.B. community has provided substantial open knowledge around MHI2 access, tooling, firmware structure and recovery. Relevant exact references will be added as public documentation is curated.

### Luka — qnx65-armv7-toolchain

Project: `luka-dev/qnx65-armv7-toolchain`

Role in this repository: provides the public QNX 6.5 ARMv7 rebuild environment used by the
independent `direct-ts-remux` validation workflow.

Pinned commit used by this project:

```text
56a66557245af14077678cd28a83ce3a337d9e2d
```

The upstream tree contains multiple third-party/toolchain components with their own licenses. No
single root-project license is assumed here because none was found at the repository root during the
current review. This project therefore treats the toolchain repository as an external build
dependency and does not relicense or vendor it.

### Luka / CarPlay-RGI work

Project: `luka-dev/mib2q-carplay-rgi`

Repository:

https://github.com/luka-dev/mib2q-carplay-rgi

Luka's prior work around CarPlay, route-guidance information and cluster integration has materially
influenced the direction of this project.

Apart from the file subset below, the project is treated as **public prior art**: no further code is
copied into this repository without a file-by-file license review. The subset that is vendored
(`modules/navigation/source/third_party/luka-rgd`, see "Route Guidance TLV parser" below) is
GPL-3.0 upstream code and is distributed under that license, which is compatible with this repository's
GPL-3.0-or-later license. The wireless/AirPlay approach of the optional wireless module follows this project;
its daemon, hook and pairing parts are built from an unpublished SDK and are not part of this repository.

### Lanye — MHI2Q CarPlay / MMI Mirror

Project: `Lanye-z/MHI2Q-CarPlay-MMI-Mirror`

Repository:

https://github.com/Lanye-z/MHI2Q-CarPlay-MMI-Mirror

Role: public comparator for MHI2Q hook structure, cluster/MMI presentation, recovery and Luka-derived
RGI/HMI architecture.

Root license observed upstream: MIT.

No Lanye code is currently required by the MU1440 runtime.

### yuedizhibo/MHI2Q-CarPlay-AltScreen (owner: yuedizhibo)

Project: `yuedizhibo/MHI2Q-CarPlay-AltScreen`

Repository:

https://github.com/yuedizhibo/MHI2Q-CarPlay-AltScreen

Role: important public comparator for AltScreen/Type-111 lifecycle, PlatformControl command
classification and secondary-screen implementation structure.

Root license observed upstream: **PolyForm Noncommercial License 1.0.0**.

Because that license is materially different from this repository's GPL-3.0-or-later licensing,
yuedizhibo/MHI2Q-CarPlay-AltScreen source/binaries are treated as **comparative research/prior art only**. They must not be copied
into project-owned GPL source merely because they are publicly visible.

## Apple / CarPlay reverse engineering

Research may document behavior observed in Apple CarPlay frameworks and AirPlay components, including symbols, state transitions, protocol roles, build identities and hashes.

Apple system binaries are not project-owned software and are not relicensed by this repository.

Where exact binaries are required for reproduction, prefer documenting:

- device/build;
- official source;
- SHA-256;
- extraction method/toolchain;
- resulting hash.

## Independence and trademarks

This is an independent community research and software project. It is **not** affiliated with, authorized, sponsored, endorsed, supported or maintained by Volkswagen AG, Volkswagen, Škoda Auto, SEAT, CUPRA, Audi, Harman International or Apple. These names, model identifiers and other trademarks are mentioned only for accurate identification of products, interoperability/compatibility discussion and attribution. All trademarks and logos remain the property of their respective owners. References to an OEM platform do not constitute OEM approval, maintenance or a manufacturer warranty. Original manufacturer software/firmware is not relicensed by the project's GPL license.

## Volkswagen Group / Harman firmware

OEM/Harman binaries and firmware remain the property of their respective rights holders.

This project may document:

- paths;
- component names;
- firmware identities;
- hashes;
- interfaces;
- observed runtime behavior;
- independent patches/tooling where redistribution is lawful.

Large firmware images are not intended to be mirrored in this repository.

## Corrections

If attribution is missing or wrong, please open a Discussion or Pull Request with the original source and, where possible, the applicable license.


## FFmpeg 6.1.5

`direct-ts-remux` statically links a minimal subset of FFmpeg 6.1.5.

Upstream: FFmpeg project

License for the enabled/default library subset: GNU Lesser General Public License v2.1 or later (LGPL-2.1-or-later). The public build does not enable FFmpeg's optional GPL or nonfree components.

Pinned source:

- release: `6.1.5`
- source archive (current build script and CI): `ffmpeg-6.1.5.tar.xz`
- SHA-256: `05fbe9db1f5452a3605bb1d9bf91da9d4bb08162891692e4f172b58c49109412`
- the historical run143 artifact was built from `ffmpeg-6.1.5.tar.gz`
  (SHA-256 `b8c8e926b948c14df1264cd0beac1c773df9170ac9cac97bdf1275cd3d385902`)

Enabled build surface for this project:

- H.264 demuxer
- H.264 parser
- MPEG-TS muxer
- file protocol
- TCP protocol
- libavformat
- libavcodec
- libavutil

Exact configuration is kept in `tools/build_direct_ts_remux.sh`.

FFmpeg remains copyright its respective contributors and is not relicensed by this project.

The repository now includes:

- `LICENSES/LGPL-2.1-or-later.txt`;
- exact FFmpeg source/version/hash information;
- the public build configuration in `tools/build_direct_ts_remux.sh`;
- the full project-side source needed to rebuild/relink the combined developer binary.

See `artifacts/mu1440/direct-ts-remux/vehicle-proven-run143/FFMPEG_SOURCE.md` for the source/rebuild
authority.


### MIB Toolbox — Most20FPS split

Upstream authority: `jilleb/mib2-toolbox@7ec3b7540d48acfebb5d331820b4ee55eff66772`.

The published `MIBR-Most20FPS.jar` is a deterministic one-class split of the upstream
`NavActiveIgnore.jar`, retaining only
`de/vw/mib/asl/internal/mostkombi/streamsink/usecases/ChangeDataRateSequence.class`.

Upstream repository license: MIT. The exact provenance, deterministic split rule, artifact hash and
vehicle validation are documented under `THIRD_PARTY/Most20FPS/`.

## Route Guidance TLV parser

The source subset under `modules/navigation/source/third_party/luka-rgd` comes from
[luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi), commit
`df73e061a29c4d996550716987f42a9243daa09a`. Its GPL-3.0 license and exact file
provenance are included in that directory. Firmware libraries required for local
linking are external inputs and are not redistributed by this source publication.

## Cover art image libraries

`modules/navigation/source/third_party/stb` contains unmodified `stb_image.h` (v2.34) and `stb_image_write.h` (v1.19) from
[nothings/stb](https://github.com/nothings/stb) by Sean Barrett, dual-licensed MIT or public domain. Provenance and hashes are in
that directory's `UPSTREAM.md`.

## Wireless CarPlay payload

The optional wireless module expects a payload (daemon, hook, patched OEM program copies) that is not part of this repository.
Apple SDK material, MFi data, FDK-AAC and OEM firmware are not redistributed here. Credits and licenses of the projects it builds
on are tabulated in [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md).

## CarPlay UpMix hook (modules/audio)

The hook in `modules/audio/source/upmix` is built from two public GPL-3.0-or-later sources, both pinned and neither
redistributed as a whole:

- [luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi), commit
  `a63d54741839c7d30d32dd4e149f693856bcb0db` (`hook/`, `tests/mocks/`; Copyright (c) 2026 LuKa (@LuKa_dev), GPL-3.0-or-later):
  fetched at build time by `tools/fetch_audio_upmix_upstream.sh` and patched, not stored in this repository.
- [yety-ua/mhi2-k3346-carplay-audio-upmix](https://github.com/yety-ua/mhi2-k3346-carplay-audio-upmix), commit
  `feb077310a10ce9aef357ebb6467c549eca972ee` (GPL-3.0-or-later): NVIDIA PCM sink, QSA shim and stock-bridge sources are
  included with changes, with their notices kept; see `modules/audio/NOTICE.md`.

No firmware file or binary is included; the stock `libairplay.so` appears only as a SHA-256 and code-anchor fingerprints.
