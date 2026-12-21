# DotKtX.Coroutines

A CLR port of `kotlinx.coroutines` **1.11.0**, built from Kotlin MPP sources with
`DotKt.Sdk.Mpp` **0.9.41-rc2**. The NuGet ID and assembly name are **DotKtX.Coroutines**;
the Kotlin package remains `kotlinx.coroutines`.

```xml
<PackageReference Include="DotKtX.Coroutines" Version="[0.9.19-rc2]" />
```

The project uses .NET SDK 10, a JRE on PATH, and the DotKt feed configured in `NuGet.config`.
It requires `DotKtX.AtomicFU` **0.9.21-rc2** built with the same toolchain and exactly `DotKt.Stdlib` **0.9.41-rc2**.
The full package version is `0.9.19-rc2+1.11.0`. NuGet uses `0.9.19-rc2` for restore and the package filename.
The published `0.9.7` package was built with SDK/Toolchain/Stdlib `0.9.25`; the
current source uses `0.9.41-rc2`.
NuGet IDs are case-insensitive, so a new package version separates the renamed CLR assembly from 0.9.2.

## Layout

```text
src/DotKtX.Coroutines/
  DotKtX.Coroutines.ktproj
  commonMain/kotlin/kotlinx/coroutines/      upstream common sources
  concurrentMain/kotlin/kotlinx/coroutines/  upstream concurrent sources
  clrMain/kotlin/kotlinx/coroutines/         CLR platform implementation
tests/smoke/                              cross-module functional tests
scripts/                                   build.sh, verify.sh, pack.sh
artifacts/                                 generated DLLs, packages, verification logs
upstream/                                  optional reference clone, not needed to build or pack
```

Sources derive from the local reference checkout of `Kotlin/kotlinx.coroutines`, tag **1.11.0**.
`commonMain` and `concurrentMain` are compiled as the common fragment, except for the concurrent
`internal/LockFreeLinkedList.kt` actual, which joins `clrMain` in the CLR fragment.
The `.ktproj` records this split explicitly with `DotKtCommon`.

## Build, verify and pack

```bash
bash scripts/build.sh
bash scripts/verify.sh
bash scripts/pack.sh
```

The DLL is written to `artifacts/bin/DotKtX.Coroutines/Release/net10.0/DotKtX.Coroutines.dll`.
The package is written to `artifacts/packages/DotKtX.Coroutines.0.9.19-rc2.nupkg`.

For local validation before publication, first run `bash scripts/pack.sh`
in `dotktx.atomicfu`, then supply its package directory:

```bash
bash scripts/verify.sh -p:RestoreAdditionalProjectSources=/path/to/dotktx.atomicfu/artifacts/packages
bash scripts/pack.sh -p:RestoreAdditionalProjectSources=/path/to/dotktx.atomicfu/artifacts/packages
```

The smoke gate covers coroutine builders, suspension, cancellation, exception propagation,
custom/default/Main dispatchers, channels, Flow, and AtomicFU consumption from separate assemblies.
It asserts behavior inside the program and compares stdout with `tests/smoke/expected.txt`.
Verification logs are saved in `artifacts/verification/`.

Validation on 2026-11-17: Release build and the complete functional smoke gate
passed with .NET SDK `10.0.401`, DotKt SDK/Toolchain/Stdlib `0.9.25` and
AtomicFU `0.9.7`. The `0.9.7+1.11.0` package targets the updated dependency graph.

Validation on 2026-11-18: the source Release build and complete functional smoke
gate passed with .NET SDK `11.0.100`, DotKt SDK/Toolchain/Stdlib `0.9.27`, and
published AtomicFU `0.9.7`.
