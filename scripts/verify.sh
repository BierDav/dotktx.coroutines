#!/usr/bin/env bash
# Build each existing functional gate, then compare only program stdout.
# Extra arguments (e.g. -p:RestoreAdditionalProjectSources=/path/to/feed) apply to every build.
set -euo pipefail
REPO="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
cd "$REPO"
bash "$REPO/scripts/build.sh" "$@"
mkdir -p "$REPO/artifacts/verification"

run_case() {
  local name="$1"
  shift
  local project="$REPO/tests/$name/$name.ktproj"
  local log="$REPO/artifacts/verification/$name.build.log"
  local actual="$REPO/artifacts/verification/$name.actual.txt"
  if ! dotnet build "$project" --configuration Release --nologo "$@" >"$log" 2>&1; then
    cat "$log"
    return 1
  fi
  dotnet run --project "$project" --configuration Release --no-build --no-restore >"$actual"
  diff -u "$REPO/tests/$name/expected.txt" "$actual"
  echo "PASS $name"
}

run_case smoke "$@"
echo "ALL PASS"
