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
for input in "$LSD_JAR" "$OEM_ACTIVATOR_SOURCE" "$OEM_WIDGET_FACTORY_SOURCE" "$REGISTRY_JSON" ${OEM_FUEL_WARNING_SOURCE:+"$OEM_FUEL_WARNING_SOURCE"} ${OEM_PHONE_BATTERY_BINDING_SOURCE:+"$OEM_PHONE_BATTERY_BINDING_SOURCE"} ${OEM_PHONE_BATTERY_SUPPORT_SOURCE:+"$OEM_PHONE_BATTERY_SUPPORT_SOURCE"} ${OEM_WLAN_MAIN_SOURCE:+"$OEM_WLAN_MAIN_SOURCE"} ${OEM_NETWORKING_SOURCE:+"$OEM_NETWORKING_SOURCE"} ${OEM_EVENT_DISPATCHER_SOURCE:+"$OEM_EVENT_DISPATCHER_SOURCE"} ${OEM_PHONE_SETTER_SOURCE:+"$OEM_PHONE_SETTER_SOURCE"}; do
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
mkdir -p "$OUT"
python3 "$MODULE/generate_catalog.py" --registry "$REGISTRY_JSON" --menu "$MODULE/menu-definition.json" --out-dir "$OUT/catalog"
python3 "$MODULE/prepare_oem_sources.py" \
  --activator "$OEM_ACTIVATOR_SOURCE" \
  --widget-factory "$OEM_WIDGET_FACTORY_SOURCE" \
  ${OEM_FUEL_WARNING_SOURCE:+--fuel-warning "$OEM_FUEL_WARNING_SOURCE"} \
  ${OEM_WLAN_MAIN_SOURCE:+--wlan-main "$OEM_WLAN_MAIN_SOURCE"} \
  ${OEM_NETWORKING_SOURCE:+--networking "$OEM_NETWORKING_SOURCE"} \
  ${OEM_EVENT_DISPATCHER_SOURCE:+--event-dispatcher "$OEM_EVENT_DISPATCHER_SOURCE"} \
  ${OEM_PHONE_SETTER_SOURCE:+--phone-setter "$OEM_PHONE_SETTER_SOURCE"} \
  ${OEM_PHONE_BATTERY_BINDING_SOURCE:+--phone-battery-binding "$OEM_PHONE_BATTERY_BINDING_SOURCE"} \
  ${OEM_PHONE_BATTERY_SUPPORT_SOURCE:+--phone-battery-support "$OEM_PHONE_BATTERY_SUPPORT_SOURCE"} \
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
WLAN_CLASS=de/vw/mib/asl/internal/connectivity/StateWLANMain
if [ -n "${OEM_WLAN_MAIN_SOURCE:-}" ]; then
  # only the outer class is overridden (StateWLANMain$1/$Reset stay stock in lsd.jar)
  EXTRA_SOURCES+=("$OUT/oem-source/$WLAN_CLASS.java")
  EXTRA_CLASSES+=("$WLAN_CLASS.class")
else
  echo "WLAN_SIM_GATE=NOT_WIRED (OEM_WLAN_MAIN_SOURCE not set; the stock WLAN menu forces the hotspot role with a SIM)"
fi
# Popup filter (MibrPopupGate). Both inputs are optional and independent; without them the stock popups stay.
# TargetASLNetworking has stock inner classes ($NadListener, $Reset with a synthetic constructor): only the outer class is
# overridden, the compile-only stubs in oem-stubs/ let javac accept those constructors and are never put into the jar.
NET_CLASS=de/vw/mib/asl/internal/connectivity/TargetASLNetworking
DISPATCHER_CLASS=de/vw/mib/event/internal/dispatcher/SystemEventDispatcherImpl
STUB_SOURCES=()
if [ -n "${OEM_NETWORKING_SOURCE:-}" ]; then
  EXTRA_SOURCES+=("$OUT/oem-source/$NET_CLASS.java")
  EXTRA_CLASSES+=("$NET_CLASS.class")
  mapfile -t STUB_SOURCES < <(find "$MODULE/oem-stubs/de/vw/mib/asl/internal/connectivity" -type f -name '*.java' -print | sort)
else
  echo "POPUP_INTERNET_GATE=NOT_WIRED (OEM_NETWORKING_SOURCE not set; the stock internet access popup always asks)"
fi
if [ -n "${OEM_EVENT_DISPATCHER_SOURCE:-}" ]; then
  EXTRA_SOURCES+=("$OUT/oem-source/$DISPATCHER_CLASS.java")
  EXTRA_CLASSES+=("$DISPATCHER_CLASS.class")
else
  echo "POPUP_SIM_GATE=NOT_WIRED (OEM_EVENT_DISPATCHER_SOURCE not set; the stock SIM/NAD popups always show)"
fi
# SIM mode on CarPlay (beta10.2, MibrPopupGate.keepSimMode): TargetASLPhoneSetter, same stub rule (inner classes $1, $Reset, $ValetParkingListenerBT stay stock).
PHONE_SETTER_CLASS=de/vw/mib/asl/internal/phone/TargetASLPhoneSetter
if [ -n "${OEM_PHONE_SETTER_SOURCE:-}" ]; then
  EXTRA_SOURCES+=("$OUT/oem-source/$PHONE_SETTER_CLASS.java")
  EXTRA_CLASSES+=("$PHONE_SETTER_CLASS.class")
  mapfile -t PHONE_STUBS < <(find "$MODULE/oem-stubs/de/vw/mib/asl/internal/phone" -type f -name '*.java' -print | sort)
  STUB_SOURCES+=("${PHONE_STUBS[@]}")
else
  echo "SIM_MODE_ON_CARPLAY=NOT_WIRED (OEM_PHONE_SETTER_SOURCE not set; CarPlay connect always writes the SIM data-only flag and shows its notice)"
fi
# Phone battery in the cluster: both patched OEM files are needed together (the stage is created by the
# binding, the support flag announces it); one without the other would announce a function that is missing.
BAT_DIR=de/vw/mib/bap/mqbab2/telephone/functions/carplay
if [ -n "${OEM_PHONE_BATTERY_BINDING_SOURCE:-}" ] && [ -n "${OEM_PHONE_BATTERY_SUPPORT_SOURCE:-}" ]; then
  EXTRA_SOURCES+=("$OUT/oem-source/$BAT_DIR/TelephoneBindingFactoryCarPlay.java" "$OUT/oem-source/$BAT_DIR/MobileServiceSupportCarPlay.java")
  EXTRA_CLASSES+=("$BAT_DIR/TelephoneBindingFactoryCarPlay.class" "$BAT_DIR/MobileServiceSupportCarPlay.class")
elif [ -n "${OEM_PHONE_BATTERY_BINDING_SOURCE:-}${OEM_PHONE_BATTERY_SUPPORT_SOURCE:-}" ]; then
  echo "ERROR: set both OEM_PHONE_BATTERY_BINDING_SOURCE and OEM_PHONE_BATTERY_SUPPORT_SOURCE or neither" >&2; exit 23
else
  echo "PHONE_BATTERY=NOT_WIRED (OEM_PHONE_BATTERY_*_SOURCE not set; no iPhone battery in the cluster)"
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
  ${EXTRA_SOURCES[@]+"${EXTRA_SOURCES[@]}"} \
  ${STUB_SOURCES[@]+"${STUB_SOURCES[@]}"}
(
  cd "$OUT/classes"
  "$J9_HOME/bin/jar" cf "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar" \
    de/mibr/hmi mib/mu1440/vehiclespeed \
    generated/de/vw/mib/global/view/internal \
    de/vw/mib/cio/internal/Activator.class \
    ${EXTRA_CLASSES[@]+"${EXTRA_CLASSES[@]}"}
)
python3 "$MODULE/verify_class_major.py" "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar" --major 46
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$OUT/MIBR-HMI-CarPlay-Settings-Home.jar"
fi
echo "OEM_MENU_J9_BUILD_PASS (profile menu JAR; OEM build inputs remain private)"
