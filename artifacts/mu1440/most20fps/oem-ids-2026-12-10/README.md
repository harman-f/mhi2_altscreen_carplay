# MIBR-Most20FPS.jar from the exact OEM class (2026-12-10)

Replaces vehicle-tested-2026-09-29/MIBR-Most20FPS.jar (sha256 dbd45609fe4ba69948d39e9e649b224484f680f6aa7934b68c261a4d360ea5bb), whose
ChangeDataRateSequence carried byte-swapped integer ids (updateNavigationMap, getIdentifier, static init).

This jar holds the OEM class ChangeDataRateSequence (MU1440 P4526 lsd.jxe a55d9cfb..., LuKa jxe2jar 0399e20) with exactly one change made by
modules/menu/source/oem-asm/OemAsmPatch.java (set most20): _stepChangeDataRate requests data rate 20 instead of 10. The self check proves all
other methods and members are identical to the OEM class; the constant gate reports only that change (most20-allowlist.json).

sha256 MIBR-Most20FPS.jar = caf81eaa19bf896029b696c1c339b3686f4120de2622ce86daf011a4f2141892
