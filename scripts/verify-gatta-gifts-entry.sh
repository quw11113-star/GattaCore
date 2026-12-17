#!/usr/bin/env sh
set -eu

ROOT=${1:-$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)}
SETTINGS="$ROOT/app/src/main/kotlin/io/gatta/core/ui/SettingsScreen.kt"
ROUTES="$ROOT/app/src/main/kotlin/io/gatta/core/ui/navigation/AppRoute.kt"
ROOT_UI="$ROOT/app/src/main/kotlin/io/gatta/core/ui/app/AgentAppRoot.kt"
SCREEN="$ROOT/app/src/main/kotlin/io/gatta/core/ui/GattaGiftsScreen.kt"

require_text() {
  file=$1
  pattern=$2
  label=$3
  if ! grep -Fq "$pattern" "$file"; then
    echo "FAIL: $label missing from ${file#$ROOT/}" >&2
    exit 1
  fi
  echo "OK: $label"
}

require_text "$SETTINGS" 'onNavigate(AppRoute.GattaGifts)' 'settings entry navigation'
require_text "$SETTINGS" 'R.string.gatta_gifts_title' 'localized settings entry label'
require_text "$ROUTES" 'data object GattaGifts : AppRoute' 'Gatta Gifts route'
require_text "$ROOT_UI" 'entry<AppRoute.GattaGifts>' 'route registration'
require_text "$ROOT_UI" 'GattaGiftsScreen(onBack = ::popRoute)' 'screen dispatch'
require_text "$SCREEN" 'internal fun GattaGiftsScreen' 'settings screen implementation'

echo 'Gatta Gifts settings entry source mapping is complete.'