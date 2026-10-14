#!/usr/bin/env bash
# Build with the SDK pinned in global.json and packages from nuget.config.
set -euo pipefail

REPO="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
exec dotnet build "$REPO/coroutines.ktproj" --configuration Release "$@"
