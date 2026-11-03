#!/usr/bin/env bash
# Run from any working directory; additional arguments are passed to dotnet pack.
set -euo pipefail
REPO="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
cd "$REPO"
exec dotnet pack "$REPO/src/DotKtX.Coroutines/DotKtX.Coroutines.ktproj" --configuration Release "$@"
