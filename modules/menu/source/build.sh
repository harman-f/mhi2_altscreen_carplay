#!/usr/bin/env bash
set -euo pipefail

MODULE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd -- "$MODULE/../../.." && pwd)"
: "${J9_HOME:?Set J9_HOME to the IBM J9 SDK that targets class-file major 46}"
: "${LSD_JAR:?Set LSD_JAR to the locally held exact MU1440 lsd.jar}"
: "${OEM_ACTIVATOR_SOURCE:?Set OEM_ACTIVATOR_SOURCE to a locally extracted source file}"
: "${OEM_WIDGET_FACTORY_SOURCE:?Set OEM_WIDGET_FACTORY_SOURCE to a locally extracted source file}"
: "${OUT:?Set OUT to a local build directory outside public Git}"
PROFILE="${PROFILE:-skoda-mu1440-p4526}"
REGISTRY_JSON="${REGISTRY_JSON:-$REPO/settings/registry.json}"

for executable in "$J9_HOME/bin/javac" "$J9_HOME/bin/jar"; do
  test -x "$executable" || { echo "J9_EXECUTABLE_MISSING=$executable" >&2; exit 21; }
done
for input in "$LSD_JAR" "$OEM_ACTIVATOR_SOURCE" "$OEM_WIDGET_FACTORY_SOURCE" "$REGISTRY_JSON" ${OEM_FUEL_WARNING_SOURCE:+"$OEM_FUEL_WARNING_SOURCE"}; do
  test -s "$input" || { echo "BUILD_INPUT_MISSING=$input" >&2; exit 22; }
done
# The API lsd.jar is a build input pinned per firmware profile (profile.json hmi.api_jar_sha256).
# A different reconstruction compiles but may not match the unit's runtime classes, so refuse it.
EXPECTED_API_JAR=$(python3 -c 'import json,sys; print((json.load(open(sys.argv[1])).get("hmi") or {}).get("api_jar_sha256") or "")' \
  "$MODULE/../../profiles/$PROFILE/profile.json")
[ -n "$EXPECTED_API_JAR" ] || { echo "ERROR: profile $PROFILE has no hmi.api_jar_sha256" >&2; exit 1; }
ACTUAL_API_JAR=$(sha256sum "$LSD_JAR" | awk '{print $1}')
[ "$ACTUAL_API_JAR" = "$EXPECTED_API_JAR" ] || {
  echo "ERROR: LSD_JAR sha256 $ACTUAL_API_JAR does not match $PROFILE api_jar_sha256 $EXPECTED_API_JAR" >&2; exit 1; }
echo "API_JAR=PASS profile=$PROFILE sha256=$ACTUAL_API_JAR"
# OWNER DECISION 2026-12-10: the six OEM HMI class overrides (StateWLANMain, TargetASLNetworking, SystemEventDispatcherImpl,
# TargetASLPhoneSetter, TelephoneBindingFactoryCarPlay, MobileServiceSupportCarPlay) are dropped permanently (they lost the SIM/LTE
# state in the car). The jar carries only de.mibr.*, the CIO Activator, the WidgetFactoryImpl and, for Skoda, the fuel popup gate.
# The inputs of those six classes no longer exist; setting one is an error instead of being silently ignored.
for dropped in OEM_ASM_CLASSES_DIR OEM_WLAN_MAIN_SOURCE OEM_NETWORKING_SOURCE OEM_EVENT_DISPATCHER_SOURCE OEM_PHONE_SETTER_SOURCE \
    OEM_PHONE_BATTERY_BINDING_SOURCE OEM_PHONE_BATTERY_SUPPORT_SOURCE; do
  [ -z "${!dropped:-}" ] || { echo "ERROR: $dropped is no longer supported (the six OEM class overrides were dropped, see modules/menu/source/README.md)" >&2; exit 24; }
done
# Optional gate input: the exact OEM class jar (lsd.jxe through jxe2jar). It is pinned per profile and only used by the gates below.
if [ -n "${OEM_LUKA_JAR:-}" ]; then
  EXPECTED_PIN=$(python3 -c 'import json,sys; print((json.load(open(sys.argv[1])).get("hmi") or {}).get("oem_classes_pin_sha256") or "")' \
    "$MODULE/../../profiles/$PROFILE/profile.json")
  [ -n "$EXPECTED_PIN" ] || { echo "ERROR: profile $PROFILE has no hmi.oem_classes_pin_sha256" >&2; exit 24; }
  python3 "$MODULE/oem-asm/oem_jar_pin.py" "$OEM_LUKA_JAR" --expect "$EXPECTED_PIN" || exit 24
fi
mkdir -p "$OUT"
python3 "$MODULE/generate_catalog.py" --registry "$REGISTRY_JSON" --menu "$MODULE/menu-definition.json" --out-dir "$OUT/catalog"
python3 "$MODULE/prepare_oem_sources.py" \
  --activator "$OEM_ACTIVATOR_SOURCE" \
  --widget-factory "$OEM_WIDGET_FACTORY_SOURCE" \
  ${OEM_FUEL_WARNING_SOURCE:+--fuel-warning "$OEM_FUEL_WARNING_SOURCE"} \
  --out-dir "$OUT/oem-source" \
  --profile "$PROFILE"
FUEL_CLASS=de/vw/mib/asl/internal/navigation/poi/onboard/fuelwarning/PoiTargetFuelWarning
EXTRA_SOURCES=()
EXTRA_CLASSES=()
if [ -n "${OEM_FUEL_WARNING_SOURCE:-}" ]; then
  EXTRA_SOURCES+=("$OUT/oem-source/$FUEL_CLASS.java")
  EXTRA_CLASSES+=("$FUEL_CLASS.class")
else
  echo "FUEL_POPUP_GATE=NOT_WIRED (OEM_FUEL_WARNING_SOURCE not set; the stock fuel popup always shows)"
fi
mkdir -p "$OUT/classes"
# The committed MibrSettingsCatalog/MibrMenuDefinition are the production menu snapshot and are
# compiled from java/. The generator output in $OUT/catalog is a check only: compiling both gives
# "duplicate class". The settings catalog must be identical to its generated form; the authored menu
# definition is a superset of the legacy projection (cockpit arrows, safe areas, version page).
cmp -s "$OUT/catalog/MibrSettingsCatalog.java" "$MODULE/java/de/mibr/hmi/MibrSettingsCatalog.java" || {
  echo "ERROR: committed MibrSettingsCatalog.java drifts from settings/registry.json (regenerate)" >&2; exit 1; }
# One JAR per profile: the generated binding names the adapter; its source dirs join the build.
python3 "$MODULE/generate_profile_binding.py" --profile "$PROFILE" --out-dir "$OUT/profile"
mapfile -t ADAPTER_DIRS < <(python3 "$MODULE/generate_profile_binding.py" --profile "$PROFILE" --print-source-dirs)
mapfile -t SOURCES < <(find "$MODULE/java/de/mibr/hmi" "$MODULE/java/mib/mu1440/vehiclespeed" ${ADAPTER_DIRS[@]+"${ADAPTER_DIRS[@]}"} -type f -name '*.java' -print | sort)
"$J9_HOME/bin/javac" -encoding UTF-8 -source 1.2 -target 1.2 \
  -cp "$LSD_JAR" -d "$OUT/classes" \
  "${SOURCES[@]}" \
  "$OUT/profile/de/mibr/hmi/MibrProfileBinding.java" \
  "$OUT/oem-source/de/vw/mib/cio/internal/Activator.java" \
  "$OUT/oem-source/generated/de/vw/mib/global/view/internal/WidgetFactoryImpl.java" \
  ${EXTRA_SOURCES[@]+"${EXTRA_SOURCES[@]}"}
(
  cd "$OUT/classes"
  "$J9_HOME/bin/jar" cf "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar" \
    de/mibr/hmi mib/mu1440/vehiclespeed \
    generated/de/vw/mib/global/view/internal \
    de/vw/mib/cio/internal/Activator.class \
    ${EXTRA_CLASSES[@]+"${EXTRA_CLASSES[@]}"}
)
python3 "$MODULE/verify_class_major.py" "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar" --major 46
# the six dropped OEM overrides must not be in the jar (belt and braces, independent of the gates)
if "$J9_HOME/bin/jar" tf "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar" | grep -E '(^|/)(StateWLANMain|TargetASLNetworking|SystemEventDispatcherImpl|TargetASLPhoneSetter|TelephoneBindingFactoryCarPlay|MobileServiceSupportCarPlay)(\$[^/]*)?\.class$'; then
  echo "ERROR: a dropped OEM override class is in the jar" >&2; exit 27
fi
# build gates (a FAIL aborts the build): integer/long constants of every same-name class against the exact OEM jar, and swapped ids in de.mibr.*
if [ -n "${OEM_LUKA_JAR:-}" ]; then
  python3 "$MODULE/oem-asm/oem_const_gate.py" --oem "$OEM_LUKA_JAR" --mibr "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar"     --allowlist "$MODULE/oem-asm/allowlist.json" --report "$OUT/oem-const-gate.json" || { echo "OEM_CONST_GATE=FAIL" >&2; exit 25; }
  python3 "$MODULE/oem-asm/oem_id_gate.py" --oem "$OEM_LUKA_JAR" --mibr "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar"     --allowlist "$MODULE/oem-asm/id-allowlist.json" || { echo "OEM_ID_GATE=FAIL" >&2; exit 26; }
  echo "OEM_CONST_GATE=PASS OEM_ID_GATE=PASS"
else
  echo "OEM_CONST_GATE=NOT_RUN (OEM_LUKA_JAR not set)"
fi
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar"
fi
echo "OEM_MENU_J9_BUILD_PASS (profile menu JAR; OEM build inputs remain private)"
