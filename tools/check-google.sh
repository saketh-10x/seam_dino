#!/usr/bin/env bash
# Read-only check against real Google with the app's own core code (no phone needed).
#   tools/check-google.sh                      JWT format and API paths are accepted by Google
#   tools/check-google.sh key.json [sheetId]   your key signs in, the Sheet is shared, Settings read back
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN_HOME="${KOTLIN_HOME:-/opt/tools/kotlinc}"
OUT="$ROOT/build/check-google"
mkdir -p "$OUT"
"$KOTLIN_HOME/bin/kotlinc" -nowarn -d "$OUT" "$ROOT/tools/check-google/CheckGoogle.kt" "$ROOT/app/src/main/java/com/saketh/liftfuel/core" 2>&1 | grep -v '^warning:' || true
java -cp "$OUT:$KOTLIN_HOME/lib/kotlin-stdlib.jar" CheckGoogleKt "$@"
