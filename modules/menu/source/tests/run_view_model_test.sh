#!/usr/bin/env bash
set -euo pipefail

MODULE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(cd -- "$MODULE/../../.." && pwd)"
OUT="${OUT:-$(mktemp -d)}"
JAVAC="${JAVAC:-javac}"
JAVA="${JAVA:-java}"

mkdir -p "$OUT/generated" "$OUT/classes"
python3 "$MODULE/generate_catalog.py" \
  --registry "$REPO/settings/registry.json" \
  --menu "$MODULE/menu-definition.json" \
  --out-dir "$OUT/generated"
"$JAVAC" -encoding UTF-8 -d "$OUT/classes" \
  "$MODULE/java/de/mibr/hmi/MibrI18n.java" \
  "$MODULE/java/de/mibr/hmi/MibrEngineState.java" \
  "$MODULE/java/de/mibr/hmi/MibrWirelessStatus.java"   "$MODULE/java/de/mibr/hmi/MibrWirelessMenu.java" \
  "$MODULE/java/de/mibr/hmi/MibrBootGuardStatus.java" \
  "$MODULE/java/de/mibr/hmi/MibrElementSpec.java" \
  "$MODULE/java/de/mibr/hmi/MibrElementTree.java" \
  "$MODULE/java/de/mibr/hmi/MibrElementEngine.java" \
  "$MODULE/java/de/mibr/hmi/MibrCanonicalElementMenu.java" \
  "$MODULE/java/de/mibr/hmi/MibrDurableSwitch.java" \
  "$MODULE/java/de/mibr/hmi/MibrViewProfile.java" \
  "$MODULE/java/de/mibr/hmi/MibrPlatformDefaults.java" \
  "$MODULE/java/de/mibr/hmi/MibrSafeArea.java" \
  "$MODULE/java/de/mibr/hmi/MibrScalingState.java" \
  "$MODULE/java/de/mibr/hmi/MibrVersionInfo.java" \
  "$MODULE/java/de/mibr/hmi/MibrMenuCatalog.java" \
  "$MODULE/java/de/mibr/hmi/MibrMenuFunctions.java" \
  "$MODULE/java/de/mibr/hmi/MibrMenuLayout.java" \
  "$MODULE/java/de/mibr/hmi/MibrExpert.java" \
  "$MODULE/java/de/mibr/hmi/MibrCalibration.java" \
  "$MODULE/java/de/mibr/hmi/MibrDraftChoiceModel.java" \
  "$MODULE/java/de/mibr/hmi/MibrPopupEditorModel.java" \
  "$MODULE/java/de/mibr/hmi/MibrVdataDiag.java" \
  "$MODULE/java/de/mibr/hmi/MibrVehicleValues.java" "$MODULE/tests/MibrVehicleValuesTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrRgiManeuvers.java" "$MODULE/java/de/mibr/hmi/MibrRgiGuidance.java" \
  "$MODULE/java/de/mibr/hmi/MibrRgiSnapshot.java" \
  "$MODULE/java/de/mibr/hmi/MibrFuelPopupGate.java" \
  "$MODULE/java/de/mibr/hmi/MibrConnectMenu.java" \
  "$MODULE/java/de/mibr/hmi/MibrPhoneBattery.java" \
  "$MODULE/java/de/mibr/hmi/MibrCarPlayMenuModel.java" \
  "$MODULE/java/de/mibr/hmi/MibrV3Protocol.java" \
  "$MODULE/java/de/mibr/hmi/MibrV3Client.java" \
  "$MODULE/java/de/mibr/hmi/MibrV3Session.java" \
  "$MODULE/java/de/mibr/hmi/MibrViewState.java" \
  "$MODULE/java/de/mibr/hmi/MibrComfortState.java" "$MODULE/tests/MibrComfortStateTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrDsiTap.java" "$MODULE/tests/MibrDsiTapTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrInputCore.java" "$MODULE/java/de/mibr/hmi/MibrInputInjector.java" "$MODULE/tests/MibrInputInjectorTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrAuxHeaterState.java" "$MODULE/tests/MibrAuxHeaterStateTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrAuxHeaterPlanLogic.java" "$MODULE/tests/MibrAuxHeaterPlanLogicTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrDropdownFrame.java" \
  "$OUT/generated/MibrSettingsCatalog.java" \
  "$OUT/generated/MibrMenuDefinition.java" \
  "$MODULE/tests/MibrViewStateTest.java" \
  "$MODULE/tests/MibrCanonicalElementMenuTest.java" \
  "$MODULE/tests/MibrCarPlayMenuModelTest.java" \
  "$MODULE/tests/MibrConnectMenuTest.java" \
  "$MODULE/tests/MibrV3BindingTest.java" \
  "$MODULE/tests/MibrV3BusyTest.java" \
  "$MODULE/tests/MibrV3QueueTest.java" \
  "$MODULE/tests/MibrV3DurableRefreshTest.java" \
  "$MODULE/java/de/mibr/hmi/MibrPhoneTypeRule.java" "$MODULE/tests/MibrPhoneTypeRuleTest.java" \
  "$MODULE/tests/MibrV3ShowTest.java" \
  "$MODULE/tests/MibrDurableRevisionTest.java" \
  "$MODULE/tests/MibrDropdownFrameTest.java" \
  "$MODULE/tests/MibrMenuRestoredNoticeTest.java" "$MODULE/tests/MibrMenuLayoutTest.java" "$MODULE/tests/MibrMenuMoveTest.java"   "$MODULE/tests/MibrSafeSliderTest.java"   "$MODULE/tests/MibrSafeRevisionTest.java" \
  "$MODULE/tests/MibrWirelessMenuTest.java" "$MODULE/tests/MibrGoogleEarthRowTest.java" "$MODULE/tests/MibrScalingBindingTest.java" "$MODULE/tests/MibrZoomSliderTest.java" "$MODULE/tests/MibrAdvancedOptionsTest.java" "$MODULE/tests/MibrFuelPopupGateTest.java" "$MODULE/java/de/mibr/hmi/MibrWlanSimGate.java" "$MODULE/tests/MibrWlanSimGateTest.java" "$MODULE/java/de/mibr/hmi/MibrPopupGate.java" "$MODULE/tests/MibrPopupGateTest.java" "$MODULE/java/de/mibr/hmi/MibrTrafficStatus.java" "$MODULE/java/de/mibr/hmi/MibrTrafficOptions.java" "$MODULE/tests/MibrTrafficOptionsTest.java" "$MODULE/tests/MibrTrafficStatusTest.java" "$MODULE/java/de/mibr/hmi/MibrSmJournalLog.java" "$MODULE/java/de/mibr/hmi/MibrSmJournalSink.java" "$MODULE/tests/MibrSmJournalLogTest.java" "$MODULE/java/de/mibr/hmi/MibrI18nTable.java" "$MODULE/java/de/mibr/hmi/MibrBlockTable.java" "$MODULE/java/de/mibr/hmi/MibrStatusBlock.java" "$MODULE/tests/MibrMenuBlocksTest.java" "$MODULE/tests/MibrPhoneBatteryTest.java" "$MODULE/java/de/mibr/hmi/MibrArrowJumpRule.java" "$MODULE/tests/MibrArrowJumpRuleTest.java"
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrViewStateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrComfortStateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrVehicleValuesTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrAuxHeaterStateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrDsiTapTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrInputInjectorTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrAuxHeaterPlanLogicTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrCanonicalElementMenuTest
"$JAVA" -Dmibr.menu.standard="$(cd "$MODULE/../../.." && pwd)/tools/menu-editor/standard-menu.txt" \
  -cp "$OUT/classes" de.mibr.hmi.MibrCarPlayMenuModelTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrV3BindingTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrV3BusyTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrV3QueueTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrV3DurableRefreshTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrPhoneTypeRuleTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrV3ShowTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrDurableRevisionTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrDropdownFrameTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrMenuRestoredNoticeTest
"$JAVA" -Dmibr.menu.standard="$REPO/tools/menu-editor/standard-menu.txt" -cp "$OUT/classes" de.mibr.hmi.MibrMenuLayoutTest
"$JAVA" -Dmibr.menu.standard="$REPO/tools/menu-editor/standard-menu.txt" -cp "$OUT/classes" de.mibr.hmi.MibrSafeSliderTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrSafeRevisionTest
"$JAVA" -Dmibr.menu.standard="$REPO/tools/menu-editor/standard-menu.txt" -cp "$OUT/classes" de.mibr.hmi.MibrZoomSliderTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrScalingBindingTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrAdvancedOptionsTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrWirelessMenuTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrGoogleEarthRowTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrFuelPopupGateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrWlanSimGateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrPopupGateTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrTrafficStatusTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrTrafficOptionsTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrConnectMenuTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrSmJournalLogTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrMenuBlocksTest
"$JAVA" -Dmibr.menu.standard="$REPO/tools/menu-editor/standard-menu.txt" -Dmibr.menu.catalog10="$MODULE/tests/fixtures/standard-menu-catalog10.txt" -cp "$OUT/classes" de.mibr.hmi.MibrMenuMoveTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrPhoneBatteryTest
"$JAVA" -cp "$OUT/classes" de.mibr.hmi.MibrArrowJumpRuleTest
