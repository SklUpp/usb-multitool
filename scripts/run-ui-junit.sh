#!/usr/bin/env sh
# Run the pure-UI JUnit suites on host without Gradle.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
OUT="${TMPDIR:-${PREFIX:-/tmp}/tmp}/usb-ui-junit-$$"
mkdir -p "$OUT"
cleanup() { rm -rf "$OUT"; }
trap cleanup EXIT

# Host jars are discovered from the environment (KOTLIN_HOME / kotlinc location /
# PREFIX / the Gradle cache) rather than fixed install paths, so the same script
# runs on a Termux host and in CI. Highest version wins (sort -V), deterministically,
# independent of cache mtime; no hash segments needed.
PREFIX_ROOT="${PREFIX:-}"
HOME_ROOT="${HOME:-}"
GRADLE_MODULES="$HOME_ROOT/.gradle/caches/modules-2/files-2.1"
KOTLIN_LIB=""
[ -n "${KOTLIN_HOME:-}" ] && KOTLIN_LIB="$KOTLIN_HOME/lib"
KOTLIN_ROOT=""
if KOTLINC_BIN=$(command -v kotlinc 2>/dev/null); then
  KOTLIN_ROOT=$(dirname "$(dirname "$KOTLINC_BIN")")
fi
# Space-separated search roots; only non-empty bases contribute, so no bare "/lib" appears.
KOTLIN_LIB_ROOTS=""
[ -n "$KOTLIN_LIB" ] && KOTLIN_LIB_ROOTS="$KOTLIN_LIB_ROOTS $KOTLIN_LIB"
[ -n "$KOTLIN_ROOT" ] && KOTLIN_LIB_ROOTS="$KOTLIN_LIB_ROOTS $KOTLIN_ROOT/lib $KOTLIN_ROOT/opt/kotlin/lib"
[ -n "$PREFIX_ROOT" ] && KOTLIN_LIB_ROOTS="$KOTLIN_LIB_ROOTS $PREFIX_ROOT/opt/kotlin/lib"

find_jar() {
  name="$1"
  shift
  found=""
  for root in "$@"; do
    [ -n "$root" ] && [ -d "$root" ] || continue
    cand=$(find "$root" -type f -name "$name" ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null \
      | while IFS= read -r p; do
          case "$p" in
            */transforms/*|*/transformed/*) continue ;;
          esac
          printf '%s\n' "$p"
        done | LC_ALL=C sort -V | tail -n 1)
    if [ -n "$cand" ] && [ -f "$cand" ]; then
      found="$cand"
      break
    fi
  done
  printf '%s' "$found"
}

STDLIB=$(find_jar 'kotlin-stdlib.jar' $KOTLIN_LIB_ROOTS)
[ -n "$STDLIB" ] || STDLIB=$(find_jar 'kotlin-stdlib-[0-9]*.jar' \
  "$GRADLE_MODULES/org.jetbrains.kotlin/kotlin-stdlib")
JDK7=$(find_jar 'kotlin-stdlib-jdk7.jar' $KOTLIN_LIB_ROOTS)
JDK8=$(find_jar 'kotlin-stdlib-jdk8.jar' $KOTLIN_LIB_ROOTS)
COROUTINES=""
for root in $KOTLIN_LIB_ROOTS; do
  if [ -n "$root" ] && [ -f "$root/kotlinx-coroutines-core-jvm.jar" ]; then
    COROUTINES="$root/kotlinx-coroutines-core-jvm.jar"
    break
  fi
done
[ -n "$COROUTINES" ] || COROUTINES=$(find_jar 'kotlinx-coroutines-core-jvm-*.jar' \
  "$GRADLE_MODULES/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm" $KOTLIN_LIB_ROOTS)
JUNIT=$(find_jar 'junit-4*.jar' "$PREFIX_ROOT/tmp" \
  "$GRADLE_MODULES/junit/junit")
HAMCREST=$(find_jar 'hamcrest-core-*.jar' "$PREFIX_ROOT/tmp" \
  "$GRADLE_MODULES/org.hamcrest/hamcrest-core")

# Fail with one sentence instead of a page of unresolved-reference errors when the host jars
# are not installed in this environment.
for entry in \
  "STDLIB:$STDLIB" \
  "COROUTINES:$COROUTINES" \
  "JUNIT:$JUNIT" \
  "HAMCREST:$HAMCREST"
do
  label=${entry%%:*}
  path=${entry#*:}
  if [ -z "$path" ] || [ ! -f "$path" ]; then
    echo "run-ui-junit: missing $label (searched KOTLIN_HOME / kotlinc lib / PREFIX tmp / Gradle cache)" >&2
    exit 1
  fi
done

# jdk7/jdk8 are only present in older stdlib layouts; add them when found.
CP="$STDLIB"
[ -n "$JDK7" ] && CP="$CP:$JDK7"
[ -n "$JDK8" ] && CP="$CP:$JDK8"
CP="$CP:$COROUTINES:$JUNIT:$HAMCREST"

# Every suite that must run here; a missing file is a merge error, not a silent skip.
for suite in \
  FormatPickerTest \
  PartitionRenameUiTest \
  PartitionRepairUiTest \
  SchemeInitUiTest \
  ConfirmationTest \
  BackupFolderUiTest \
  BackupFolderLaunchTest \
  RestoreInspectionTest \
  OperationProgressMapperTest \
  StringResourceParityTest \
  ShellLogBehaviorTest \
  ShellPanelBehaviorTest \
  FilesystemUsageUiTest \
  FilesScreenModelTest \
  RawRangeUiStateTest \
  AutounattendPathTest \
  AutounattendReloadUiTest \
  VentoyUiStateTest \
  VentoySettingsUiTest \
  FilePreviewTest \
  VentoyPluginSectionsUiTest \
  PhoneImportUiTest \
  FilesPickUiTest \
  UiEffectTypingTest \
  ServiceOperationMappingTest \
  TargetDiskLayoutEditorTest \
  UiStateHostCheckTest \
  DiagnosticsReducerTransitionsTest \
  AppUiStateDefaultsTest
do
  test -f "$ROOT/app/src/test/kotlin/usb/ui/$suite.kt" || {
    echo "run-ui-junit: missing app/src/test/kotlin/usb/ui/$suite.kt" >&2
    exit 1
  }
done

# Volume-label rules live in usb.fs, next to the native writers they mirror.
test -f "$ROOT/app/src/test/kotlin/usb/fs/VolumeLabelTest.kt" || {
  echo "run-ui-junit: missing app/src/test/kotlin/usb/fs/VolumeLabelTest.kt" >&2
  exit 1
}
test -f "$ROOT/app/src/test/kotlin/usb/ventoy/AutounattendTest.kt" || {
  echo "run-ui-junit: missing app/src/test/kotlin/usb/ventoy/AutounattendTest.kt" >&2
  exit 1
}
# Ownership/pin suites: pure JVM, they compile here without the Android SDK.
for suite in \
  "files/AttachmentStateTest.kt" \
  "device/UsbExclusiveClaimTest.kt" \
  "service/DiskControllerUsbClaimTest.kt"
do
  test -f "$ROOT/app/src/test/kotlin/usb/$suite" || {
    echo "run-ui-junit: missing app/src/test/kotlin/usb/$suite" >&2
    exit 1
  }
done

# FilesystemUsage.kt is owned by the measurement backend; add it when it exists so the suite
# does not break the moment it lands or before it does.
set -- \
  "$ROOT/app/src/main/kotlin/usb/FormatBytes.kt" \
  "$ROOT/app/src/main/kotlin/usb/diagnostics/ScanReport.kt" \
  "$ROOT/app/src/main/kotlin/usb/diagnostics/RescueMap.kt" \
  "$ROOT/app/src/main/kotlin/usb/diagnostics/BackupArchive.kt" \
  "$ROOT/app/src/main/kotlin/usb/operation/DiskOperation.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/GptCriticalBackup.kt" \
  "$ROOT/app/src/main/kotlin/usb/fs/FilesystemId.kt" \
  "$ROOT/app/src/main/kotlin/usb/fs/FormatCatalog.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/PartitionModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/PartitionClassification.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/BlockDevice.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/MbrTable.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/GptTable.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/PartitionTable.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/GptBackup.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/RawRangePlan.kt" \
  "$ROOT/app/src/main/kotlin/usb/image/RawWriteOutcome.kt" \
  "$ROOT/app/src/main/kotlin/usb/image/ImageFormat.kt" \
  "$ROOT/app/src/main/kotlin/usb/image/RawRangeProbe.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/WindowsTemplate.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/AutounattendModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/VentoyControlKeyCatalog.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/VentoyBundledControlKeyCatalog.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/VentoyModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/Autounattend.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/XmlPath.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/FolderPaths.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/RestoreInspectionModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/RestoreSourceInspector.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/UiModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/OperationModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/FilesPickModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/PartitionUiModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/VentoyModels.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/OperationProgressMapper.kt" \
  "$ROOT/app/src/main/kotlin/usb/service/OperationToken.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/OperationFailure.kt" \
  "$ROOT/app/src/main/kotlin/usb/operation/OperationFailureMarkers.kt" \
  "$ROOT/app/src/main/kotlin/usb/files/FilesOperationPolicy.kt" \
  "$ROOT/app/src/main/kotlin/usb/files/transfer/TransferContracts.kt" \
  "$ROOT/app/src/main/kotlin/usb/fs/BlockDeviceFatCallback.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/SmartTelemetry.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/SmartAttributeCatalog.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/TransferTuning.kt" \
  "$ROOT/app/src/main/kotlin/usb/partition/TableInitializer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ventoy/XmlText.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/DevicePresencePolicy.kt" \
  "$ROOT/app/src/main/kotlin/usb/diagnostics/DestructiveConfirmation.kt" \
  "$ROOT/app/src/main/kotlin/usb/operation/DestructiveConfirmation.kt" \
  "$ROOT/app/src/main/kotlin/usb/service/OperationSubmitter.kt" \
  "$ROOT/scripts/host-stubs/FilesExceptions.kt" \
  "$ROOT/scripts/host-stubs/ImageExceptions.kt" \
  "$ROOT/scripts/host-stubs/MultitoolExceptions.kt" \
  "$ROOT/scripts/host-stubs/RestorePathStub.kt" \
  "$ROOT/scripts/host-stubs/VentoyAssetsStub.kt" \
  "$ROOT/scripts/host-stubs/VentoyExceptions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/FilesPickTransitions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/PartitionTransitions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/RawTransitions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/RescueBackupTransitions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/VentoyTransitions.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/OperationReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/FilesReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/PartitionsReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/VentoyReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/PendingDecision.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/DiagnosticsReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/UiReducer.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/VentoyReleasePresentation.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/WindowsImportLaunchQueue.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/BackupFolderLaunch.kt" \
  "$ROOT/app/src/main/kotlin/usb/files/AttachmentState.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/UsbExclusiveClaim.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/BlockGeometry.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/BotTransport.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/BotConstants.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/ScsiCommand.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/DiskException.kt" \
  "$ROOT/app/src/main/kotlin/usb/device/UsbDisk.kt" \
  "$ROOT/app/src/main/kotlin/usb/service/OperationExecutor.kt" \
  "$ROOT/app/src/main/kotlin/usb/service/DiskController.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/FormatPickerTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/ReducerCompositionTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/PartitionRenameUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/PartitionRepairUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/SchemeInitUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/ConfirmationTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/OperationTestSupport.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/TestIntents.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/BackupFolderUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/BackupFolderLaunchTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/RestoreInspectionTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/partition/SyntheticGpt.kt" \
  "$ROOT/app/src/test/kotlin/usb/partition/DiskFixture.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/OperationProgressMapperTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/StringResourceParityTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/ShellLogBehaviorTest.kt" \
  "$ROOT/app/src/main/kotlin/usb/ui/ShellInteractionModels.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/ShellPanelBehaviorTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/RawRangeUiStateTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/FilesystemUsageUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/FilesScreenModelTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/AutounattendPathTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/AutounattendReloadUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/VentoyUiStateTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/FilePreviewTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/VentoyPluginSectionsUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/VentoySettingsUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/VentoyReleaseUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/PhoneImportUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/FilesPickUiTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/UiEffectTypingTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/ServiceOperationMappingTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/TargetDiskLayoutEditorTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/UiStateHostCheck.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/UiStateHostCheckTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/DiagnosticsReducerTransitionsTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ui/AppUiStateDefaultsTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/fs/VolumeLabelTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ventoy/AutounattendTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ventoy/FolderPathsTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/ventoy/XmlPathTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/device/FakeBotSession.kt" \
  "$ROOT/app/src/test/kotlin/usb/device/UsbExclusiveClaimTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/files/AttachmentStateTest.kt" \
  "$ROOT/app/src/test/kotlin/usb/service/DiskControllerUsbClaimTest.kt"
if [ -f "$ROOT/app/src/main/kotlin/usb/fs/FilesystemUsage.kt" ]; then
  set -- "$@" "$ROOT/app/src/main/kotlin/usb/fs/FilesystemUsage.kt"
fi
# UiReducer names FatFs absence codes (FR_NO_FILE/FR_NO_PATH); they live in usb.fs/FatFs.kt
# beside the native writers, so the host build needs that file and its collaborators.
for src in \
  "$ROOT/app/src/main/kotlin/usb/fs/UsbFsVolume.kt" \
  "$ROOT/app/src/main/kotlin/usb/fs/FatFs.kt"
do
  test -f "$src" || {
    echo "run-ui-junit: missing ${src#"$ROOT/"}" >&2
    exit 1
  }
  set -- "$@" "$src"
done
# Host-only typecheck stubs in $OUT (never in the repo). Android/Compose surface and pure
# helpers that live inside Compose files; exception types come from scripts/host-stubs.
{
  echo 'package androidx.compose.runtime'
  echo '@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)'
  echo 'annotation class Composable'
} > "$OUT/StubComposeRuntime.kt"
{
  echo 'package androidx.compose.ui'
  echo 'interface Modifier { companion object : Modifier }'
} > "$OUT/StubComposeModifier.kt"
{
  echo 'package androidx.compose.ui.unit'
  echo 'data class Dp(val value: Float)'
  echo 'val Int.dp: Dp get() = Dp(toFloat())'
} > "$OUT/StubComposeUnit.kt"
{
  echo 'package androidx.compose.ui.text.font'
  echo 'object FontWeight { val SemiBold: Any = Any() }'
} > "$OUT/StubComposeFontWeight.kt"
{
  echo 'package androidx.compose.ui.res'
  echo 'fun stringResource(id: Int, vararg args: Any?): String = ""'
} > "$OUT/StubComposeResources.kt"
{
  echo 'package androidx.compose.foundation.layout'
  echo 'import androidx.compose.runtime.Composable'
  echo 'import androidx.compose.ui.Modifier'
  echo 'import androidx.compose.ui.unit.Dp'
  echo 'object Arrangement {'
  echo '  class Vertical'
  echo '  fun spacedBy(space: Dp): Vertical = Vertical()'
  echo '}'
  echo '@Composable'
  echo 'fun Column('
  echo '  modifier: Modifier = Modifier,'
  echo '  verticalArrangement: Arrangement.Vertical? = null,'
  echo '  horizontalAlignment: Any? = null,'
  echo '  content: @Composable () -> Unit,'
  echo ') {}'
  echo 'fun Modifier.fillMaxWidth(): Modifier = this'
  echo 'fun Modifier.heightIn(min: Dp = Dp(0f), max: Dp = Dp(Float.MAX_VALUE)): Modifier = this'
} > "$OUT/StubComposeLayout.kt"
{
  echo 'package androidx.compose.material3'
  echo 'import androidx.compose.runtime.Composable'
  echo 'import androidx.compose.ui.Modifier'
  echo 'object MaterialTheme {'
  echo '  object typography { val bodySmall: Any = Any(); val labelSmall: Any = Any() }'
  echo '  object colorScheme {'
  echo '    val error: Any = Any(); val onSurface: Any = Any(); val onSurfaceVariant: Any = Any()'
  echo '  }'
  echo '}'
  echo '@Composable'
  echo 'fun Text('
  echo '  text: String,'
  echo '  modifier: Modifier = Modifier,'
  echo '  style: Any? = null,'
  echo '  fontWeight: Any? = null,'
  echo '  color: Any? = null,'
  echo '  maxLines: Int = Int.MAX_VALUE,'
  echo '  overflow: Any? = null,'
  echo ') {}'
  echo '@Composable'
  echo 'fun TextButton('
  echo '  onClick: () -> Unit,'
  echo '  modifier: Modifier = Modifier,'
  echo '  enabled: Boolean = true,'
  echo '  content: @Composable () -> Unit,'
  echo ') {}'
  echo '@Composable'
  echo 'fun LinearProgressIndicator(progress: () -> Float = { 0f }, modifier: Modifier = Modifier) {}'
} > "$OUT/StubComposeMaterial3.kt"
{
  echo 'package androidx.annotation'
  echo 'annotation class StringRes'
} > "$OUT/StubAndroidXAnnotation.kt"
{
  echo 'package android.os'
  echo 'class Bundle {'
  echo '  private val values = HashMap<String, Any?>()'
  echo '  fun getString(key: String): String? = values[key] as? String'
  echo '  fun getLong(key: String, defaultValue: Long): Long = values[key] as? Long ?: defaultValue'
  echo '  fun getBoolean(key: String, defaultValue: Boolean): Boolean ='
  echo '    values[key] as? Boolean ?: defaultValue'
  echo '  fun putString(key: String, value: String?) { values[key] = value }'
  echo '  fun putLong(key: String, value: Long) { values[key] = value }'
  echo '  fun putBoolean(key: String, value: Boolean) { values[key] = value }'
  echo '}'
} > "$OUT/StubAndroidBundle.kt"
{
  echo 'package usb.ui'
  echo 'import java.util.Locale'
  echo 'import usb.fs.FilesystemUsage'
  echo 'import usb.fs.FilesystemSpace'
  echo 'object LocalAppNumberLocale { val current: Locale = Locale.US }'
  echo 'fun normalizeProviderText(text: String): String = text'
  echo 'fun readScanSummary(outcome: ReadScanOutcome): String = ""'
  echo 'fun smartInspectionLines(outcome: SmartOutcome): List<String> = emptyList()'
  echo 'fun DestructiveAction.statusTitle(): String = ""'
  echo 'fun operationStateLabel(state: OperationState): String = ""'
  echo 'internal fun operationProgressFacts(metric: String?, speed: String?, eta: String?): String ='
  echo '  listOfNotNull(metric, speed, eta).filter { it.isNotEmpty() }.joinToString(", ")'
  echo 'internal fun AppUiState.filesystemSpace(partition: PartitionTab): FilesystemSpace? {'
  echo '  val snapshot = partitionUsageSnapshot(partition) ?: return null'
  echo '  return (snapshot.usage as? FilesystemUsage.Known)?.space'
  echo '}'
  echo 'internal fun partitionDisplayName(partition: PartitionTab): String ='
  echo '  partition.name.ifBlank { partition.id } +'
  echo '    partition.volumeLabel.orEmpty().trim().takeIf { it.isNotEmpty() }'
  echo '      ?.let { " ($it)" }.orEmpty()'
  echo 'internal fun FileEntry.toBatchItem(): FilesBatchItem ='
  echo '  FilesBatchItem(name = name, isDirectory = isDirectory, sizeBytes = sizeBytes)'
  echo 'internal fun filesBatchSelectionOrNull('
  echo '  state: AppUiState,'
  echo '  entries: List<FileEntry>,'
  echo '): FilesBatchSelection? {'
  echo '  val device = state.device ?: return null'
  echo '  val partition = state.selectedPartitionId?.let { id ->'
  echo '    state.filesVolumes.firstOrNull { it.id == id }'
  echo '  } ?: return null'
  echo '  if (entries.isEmpty()) return null'
  echo '  return FilesBatchSelection('
  echo '    directory = state.currentPath,'
  echo '    items = entries.map { it.toBatchItem() },'
  echo '    identity = device.identity,'
  echo '    attachGeneration = device.attachGeneration,'
  echo '    partitionId = partition.id,'
  echo '    startLba = partition.startLba,'
  echo '    sectorCount = partition.sectorCount,'
  echo '  )'
  echo '}'
} > "$OUT/StubUsbUiHelpers.kt"
{
  echo 'package usb.multitool'
  echo 'object R {'
  echo '  object string {'
  awk -F'"' '/<string name=/{print $2}' "$ROOT"/app/src/main/res/values/*.xml "$ROOT"/app/src/main/res/values-ru/*.xml |
    sort -u | awk '{printf "    const val %s = %d\n", $1, NR}'
  echo '  }'
  echo '}'
} > "$OUT/StubR.kt"
set -- "$@" \
  "$OUT/StubComposeRuntime.kt" \
  "$OUT/StubComposeModifier.kt" \
  "$OUT/StubComposeUnit.kt" \
  "$OUT/StubComposeFontWeight.kt" \
  "$OUT/StubComposeResources.kt" \
  "$OUT/StubComposeLayout.kt" \
  "$OUT/StubComposeMaterial3.kt" \
  "$OUT/StubAndroidXAnnotation.kt" \
  "$OUT/StubAndroidBundle.kt" \
  "$OUT/StubUsbUiHelpers.kt" \
  "$OUT/StubR.kt"

kotlinc -cp "$CP" -d "$OUT" "$@"

# Run from the module root so resource-parsing tests resolve app/src/main/res.
cd "$ROOT"
java -cp "$OUT:$CP" org.junit.runner.JUnitCore \
  usb.ui.FormatPickerTest \
  usb.ui.ReducerCompositionTest \
  usb.ui.PartitionRenameUiTest \
  usb.ui.PartitionRepairUiTest \
  usb.ui.SchemeInitUiTest \
  usb.ui.ConfirmationTest \
  usb.ui.UiStateMachineTest \
  usb.ui.BackupFolderUiTest \
  usb.ui.BackupFolderLaunchTest \
  usb.ui.RestoreInspectionTest \
  usb.ui.OperationProgressMapperTest \
  usb.ui.StringResourceParityTest \
  usb.ui.ShellLogBehaviorTest \
  usb.ui.ShellPanelBehaviorTest \
  usb.ui.RawRangeUiStateTest \
  usb.ui.FilesystemUsageUiTest \
  usb.ui.FilesScreenModelTest \
  usb.ui.AutounattendPathTest \
  usb.ui.AutounattendReloadUiTest \
  usb.ui.VentoyUiStateTest \
  usb.ui.VentoySettingsUiTest \
  usb.ui.FilePreviewTest \
  usb.ui.VentoyPluginSectionsUiTest \
  usb.ui.VentoyReleaseUiTest \
  usb.ui.PhoneImportUiTest \
  usb.ui.FilesPickUiTest \
  usb.ui.UiEffectTypingTest \
  usb.ui.ServiceOperationMappingTest \
  usb.ui.TargetDiskLayoutEditorTest \
  usb.ui.UiStateHostCheckTest \
  usb.ui.DiagnosticsReducerTransitionsTest \
  usb.ui.AppUiStateDefaultsTest \
  usb.fs.VolumeLabelTest \
  usb.ventoy.AutounattendTest \
  usb.ventoy.FolderPathsTest \
  usb.ventoy.XmlPathTest \
  usb.files.AttachmentStateTest \
  usb.device.UsbExclusiveClaimTest \
  usb.service.DiskControllerUsbClaimTest
