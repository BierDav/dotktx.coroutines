#!/usr/bin/env bash
# Build dotktx.coroutines.dll via the dotkt pipeline, driving kotc in MULTIPLATFORM mode:
#   src/common + src/concurrent  = the common (expect) fragment  -> -Xcommon-sources=<csv>
#   src/clr                      = the CLR (actual) platform fragment
# This is what dotkt.sh can't express (it has no expect/actual / extra-flag support), mirroring how
# kotlin.net/scripts/build-stdlib-rt.sh compiles the stdlib's expect/impl + clr actuals together.
set -euo pipefail

KN="${KN:-/home/yutaka/labo/kotlin.net}"
source "$KN/scripts/lib.sh"
REPO="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"

ATOMICFU="${ATOMICFU:-/home/yutaka/labo/dotktx.atomicfu/dist/dotktx.atomicfu.dll}"
OUT_DIR="${OUT_DIR:-$REPO/out}"
OUT_NAME="${OUT_NAME:-dotktx.coroutines}"
STOP_AFTER="${STOP_AFTER:-emit}"   # frontend | cir | emit

OPTINS=(
  -opt-in=kotlin.contracts.ExperimentalContracts
  -opt-in=kotlin.ExperimentalMultiplatform
  -opt-in=kotlin.experimental.ExperimentalTypeInference
  -opt-in=kotlin.ExperimentalStdlibApi
  -opt-in=kotlin.concurrent.atomics.ExperimentalAtomicApi
  -opt-in=kotlinx.coroutines.InternalCoroutinesApi
  -opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi
  -opt-in=kotlinx.coroutines.DelicateCoroutinesApi
  -opt-in=kotlinx.coroutines.ObsoleteCoroutinesApi
  -opt-in=kotlinx.coroutines.FlowPreview
)

need_kotc; need_tool ilemit; need_tool bir2cir; need_tool facadegen; need_tool retarget; need_fe_klib
[[ -f "$STDLIB_REF_DLL" ]] || die "missing $STDLIB_REF_DLL"
[[ -f "$STDLIB_RT_DLL"  ]] || die "missing $STDLIB_RT_DLL"
[[ -f "$ATOMICFU" ]] || die "missing atomicfu dll: $ATOMICFU"

# Source-set split for the MPP mechanism (#119): common = expect + platform-agnostic; the rest is the
# CLR platform (actual) module. -Xcommon-sources TAGS which positional sources are common; kotc's app
# frontend then runs metadataCompilationMode=false -> common-module + platform-module so expect/actual
# match. NOTE: concurrent/internal/LockFreeLinkedList.kt is an *actual*, so it belongs to the platform
# set, not common (else its actual shares a module with the common expect).
mapfile -t ALL < <(find "$REPO/src/common" "$REPO/src/concurrent" "$REPO/src/clr" -name '*.kt' | sort)
mapfile -t COMMON < <(find "$REPO/src/common" "$REPO/src/concurrent" -name '*.kt' \
    ! -path '*/concurrent/internal/LockFreeLinkedList.kt' | sort)
COMMON_CSV="$(IFS=,; echo "${COMMON[*]}")"

work="$(mktemp -d)"
if [[ "${KEEP_WORK:-0}" == 1 ]]; then
  info "keeping diagnostic work directory: $work"
else
  trap 'rm -rf "$work"' EXIT
fi
bir="$work/bir"; cir="$work/cir"; mkdir -p "$bir" "$cir" "$OUT_DIR"

# reference dlls (canonical post-#35 contract; mirrors kotlin.net/scripts/dotkt.sh + lib.sh helpers):
#   facadegen --compile-refs = framework pack + stdlib RT  + atomicfu
#   bir2cir   --compile-refs = framework pack + stdlib REF + atomicfu
#   ilemit    --runtime-refs =                  stdlib RT  + atomicfu
# Sourced from lib.sh (need_dotnet_reference_sets/refset_join/FRAMEWORK_COMPILE_REFS) so this does not
# rot again when the ref-pack path moves. (#35 renamed --refs/--ref and made the old spellings hard errors.)
need_dotnet_reference_sets
facade_compile_refs="$(refset_join "$FRAMEWORK_COMPILE_REFS" "$STDLIB_RT_DLL"  "$ATOMICFU")"
bir_compile_refs="$(refset_join   "$FRAMEWORK_COMPILE_REFS" "$STDLIB_REF_DLL" "$ATOMICFU")"
runtime_refs="$(refset_join       "$STDLIB_RT_DLL" "$ATOMICFU")"

# 1. facadegen: inject .NET types (System.*) AND the atomicfu Kotlin API referenced by imports.
#    Do NOT swallow failures: a facadegen/scan usage error must abort HERE. Swallowing it (>/dev/null || true)
#    silently leaves $meta unwritten -> kotc injects no facade metadata -> the frontend explodes with hundreds
#    of unresolved-System.* / atomicfu errors that look like a compiler bug but are just this missing file.
meta="$work/clrtypes.meta"; implist="$work/imports.txt"
"$KOTC" --scan-imports --output "$implist" "${ALL[@]}"
dotnet "$FACADEGEN_DLL" "$meta" --compile-refs "$facade_compile_refs" --import-list "$implist"
[[ -s "$meta" ]] || { echo "facadegen produced no meta ($meta)"; exit 1; }

# 2. kotc: .kt -> BIR, in multiplatform mode (common fragment marked via -Xcommon-sources)
info "compiling ${#ALL[@]} files (common=${#COMMON[@]}, platform=$(( ${#ALL[@]} - ${#COMMON[@]} ))) -> BIR"
CLR_TYPES_METADATA="$meta" "$KOTC" "${ALL[@]}" \
  -no-stdlib -classpath "$FE_KLIB" -d "$bir" \
  -Xmulti-platform -Xexpect-actual-classes -Xcommon-sources="$COMMON_CSV" "${OPTINS[@]}"
[[ "$STOP_AFTER" == frontend ]] && { info "stopped after frontend (BIR in $bir)"; cp -r "$bir" "$OUT_DIR/bir" 2>/dev/null || true; exit 0; }

# 3. bir2cir
info "lowering BIR -> CIR"
dotnet "$BIR2CIR_DLL" "$cir" --compile-refs "$bir_compile_refs" "$bir"/*.bir.json >/dev/null
[[ "$STOP_AFTER" == cir ]] && { info "stopped after CIR"; exit 0; }

# 4. ilemit
info "emitting $OUT_NAME.dll"
dotnet "$ILEMIT_DLL" "$OUT_DIR" "$OUT_NAME" --runtime-refs "$runtime_refs" "$cir"/*.cir.json

# 5. Retarget the raw emitter output before publishing it to consumers. ilemit resolves against the private
# reference corelib during emission; facadegen and downstream projects require the public framework identities.
info "retargeting $OUT_NAME.dll for downstream consumers"
retarget_compile_refs="$(refset_join "$FRAMEWORK_COMPILE_REFS" "$STDLIB_REF_DLL" "$ATOMICFU")"
dotnet "$RETARGET_DLL" "$OUT_DIR/$OUT_NAME.dll" --compile-refs "$retarget_compile_refs"
info "built $OUT_DIR/$OUT_NAME.dll"
