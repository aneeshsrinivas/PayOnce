$ErrorActionPreference = "Stop"

# Phase 8 acceptance entry point now delegates to the corrected Phase 9A acceptance gate.
# The corrected gate enforces all mandatory checks (failed/missing/NOT TESTED -> FAIL),
# verifies service readiness before live tests, uses bounded command timeouts, and
# distinguishes current executions from historical evidence.
$gate = Join-Path $PSScriptRoot "verify-phase9a.ps1"
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $gate @args
exit $LASTEXITCODE
