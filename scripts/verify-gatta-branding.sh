#!/usr/bin/env sh
set -eu

ROOT=${1:-$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)}
fail() { echo "FAIL: $1" >&2; exit 1; }
require_file_text() {
  file=$1 pattern=$2 label=$3
  grep -Fq "$pattern" "$file" || fail "$label"
  echo "OK: $label"
}

require_file_text "$ROOT/app/build.gradle.kts" 'namespace = "io.gatta.core"' 'GattaCore namespace'
require_file_text "$ROOT/app/build.gradle.kts" 'applicationId = "io.gatta.core"' 'GattaCore applicationId'
require_file_text "$ROOT/app/build.gradle.kts" '"GattaCore-v$it.apk"' 'GattaCore APK filename'
require_file_text "$ROOT/settings.gradle.kts" 'rootProject.name = "GattaCore"' 'GattaCore project name'
require_file_text "$ROOT/app/src/main/AndroidManifest.xml" '.GattaApp' 'GattaCore Application class'
require_file_text "$ROOT/app/src/main/AndroidManifest.xml" '@style/Theme.Gatta' 'GattaCore theme'
require_file_text "$ROOT/app/src/main/resources/META-INF/xposed/java_init.list" 'io.gatta.core.ModuleMain' 'GattaCore Xposed entry'
require_file_text "$ROOT/app/src/main/assets/gatta-core-magisk/watchdog.sh" 'PACKAGE=io.gatta.core' 'GattaCore Magisk target package'
require_file_text "$ROOT/app/src/main/kotlin/io/gatta/core/agent/terminal/ShellProcessSupervisor.kt" 'libgatta_pty.so' 'GattaCore PTY library'
require_file_text "$ROOT/app/src/main/res/values/strings.xml" '<string name="app_name">Gatta Core</string>' 'GattaCore app label'
require_file_text "$ROOT/app/src/main/kotlin/io/gatta/core/data/repository/GattaBackupRepository.kt" 'const val FORMAT = "eta-backup"' 'legacy backup compatibility'

for icon in ic_launcher_background.xml ic_launcher_foreground.xml ic_launcher_monochrome.xml; do
  [ -f "$ROOT/app/src/main/res/drawable/$icon" ] || fail "missing $icon"
  echo "OK: $icon"
done

if grep -RIl 'io\.claude\.core\|io\.github\.mangi\.eta' "$ROOT/app/src" "$ROOT/app/build.gradle.kts" "$ROOT/settings.gradle.kts" \
    --exclude='*.so' --exclude='*.tgz' 2>/dev/null | grep -q .; then
  fail 'old package reference remains'
fi

echo 'GattaCore branding source mapping is complete.'
