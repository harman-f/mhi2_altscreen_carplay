# MIBR-NavIgnore.jar with OEM integer ids (2026-12-10)

Replaces vehicle-tested-2026-09-27/MIBR-NavIgnore.jar (sha256 b065bab0e1c58f8439a3bdd73d2d4cb6060cbac1c943e5b425425eb453c94b34).

The old jar was built through a converter that byte-swapped every CONSTANT_Integer (for example ldc 1400025 became a different value), so
RequestHandler and CarPlayModeHandling used datapool/property ids that do not exist on the unit. This jar is the same classes with the 11
swapped CONSTANT_Integer entries repaired in place (modules/menu/source/oem-asm/oem_id_repair.py); nothing else changed.

Proof: modules/menu/source/oem-asm/oem_const_gate.py against the exact OEM classes (MU1440 P4526 lsd.jxe a55d9cfb..., LuKa jxe2jar 0399e20,
content pin in profiles/skoda-mu1440-p4526/profile.json) reports no deviation outside navignore-allowlist.json (the 7 methods of the real patch).
Not byte-derived from the OEM classes (the patch is a code removal in recompiled classes): the semantics are those of the vehicle-tested jar.

sha256 MIBR-NavIgnore.jar = 6712b8de227b78950752386e8e45b1a2bd5d1887edee10ed238a9083867af609
Rebuild: oem-asm/make_jars.py (fixed entry order, manifest, timestamps).
