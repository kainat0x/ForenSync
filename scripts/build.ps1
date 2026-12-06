$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$OutMain = Join-Path $RootDir "out\main"
$OutTest = Join-Path $RootDir "out\test"

New-Item -ItemType Directory -Force -Path $OutMain | Out-Null
New-Item -ItemType Directory -Force -Path $OutTest | Out-Null

$MainSources = Get-ChildItem -Path (Join-Path $RootDir "src\main\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
if (-not $MainSources) {
    throw "No Java source files found under src\main\java"
}

Write-Host "Compiling main sources ($($MainSources.Count) files)..."
& javac --release 21 -encoding UTF-8 -d $OutMain $MainSources
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$WebResources = Join-Path $RootDir "src\main\resources\web"
if (Test-Path $WebResources) {
    $OutWeb = Join-Path $OutMain "web"
    New-Item -ItemType Directory -Force -Path $OutWeb | Out-Null
    Copy-Item -Path (Join-Path $WebResources "*") -Destination $OutWeb -Recurse -Force
}

$TestSources = Get-ChildItem -Path (Join-Path $RootDir "src\test\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
if ($TestSources) {
    Write-Host "Compiling test sources ($($TestSources.Count) files)..."
    & javac --release 21 -encoding UTF-8 -cp $OutMain -d $OutTest $TestSources
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}

Write-Host "Build completed successfully."
