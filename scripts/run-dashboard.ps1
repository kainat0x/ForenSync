param(
    [int]$Port = 8080,
    [string]$Target = "",
    [int]$Threads = [Environment]::ProcessorCount
)

$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
& (Join-Path $PSScriptRoot "build.ps1")
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$OutMain = Join-Path $RootDir "out\main"
$ReportDir = Join-Path $RootDir "reports"

$ArgsList = @("-cp", $OutMain, "com.forensync.Main", "--dashboard", "--port", "$Port", "--output", $ReportDir, "--threads", "$Threads")
if ($Target -ne "") {
    $ArgsList += @("--target", $Target)
}

& java @ArgsList
exit $LASTEXITCODE
