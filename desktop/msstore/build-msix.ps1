param(
  [Parameter(Mandatory = $true)]
  [string]$Version,
  [Parameter(Mandatory = $true)]
  [string]$IdentityName,
  [Parameter(Mandatory = $true)]
  [string]$Publisher,
  [Parameter(Mandatory = $true)]
  [string]$PublisherDisplayName
)

$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$desktopDir = Split-Path -Parent $scriptDir
$tauriDir = Join-Path $desktopDir "src-tauri"
$stageDir = Join-Path $scriptDir "staging"
$assetsDir = Join-Path $stageDir "Assets"
$outDir = Join-Path $scriptDir "out"

if ($Version -notmatch '^\d+\.\d+\.\d+$') {
  throw "Version must be in SemVer format X.Y.Z (got '$Version')."
}
$msixVersion = "$Version.0"

Write-Host "Building frontend..."
Push-Location $desktopDir
try {
  npm run build
  if ($LASTEXITCODE -ne 0) { throw "Frontend build failed." }
} finally {
  Pop-Location
}

Write-Host "Building Rust desktop binary with --features ms-store (no self-updater)..."
Push-Location $tauriDir
try {
  cargo build --release --features ms-store --config 'resolver.incompatible-rust-versions="fallback"'
  if ($LASTEXITCODE -ne 0) { throw "Rust ms-store build failed." }
} finally {
  Pop-Location
}

$exeSource = Join-Path $tauriDir "target\release\micowireless-desktop.exe"
if (-not (Test-Path $exeSource)) {
  throw "Built executable not found at $exeSource"
}

if (Test-Path $stageDir) { Remove-Item -Recurse -Force $stageDir }
New-Item -ItemType Directory -Force -Path $assetsDir | Out-Null
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

Copy-Item $exeSource (Join-Path $stageDir "micowireless-desktop.exe") -Force
$iconsDir = Join-Path $tauriDir "icons"
foreach ($iconName in @("StoreLogo.png", "Square44x44Logo.png", "Square150x150Logo.png", "Square310x310Logo.png")) {
  Copy-Item (Join-Path $iconsDir $iconName) (Join-Path $assetsDir $iconName) -Force
}

$manifestTemplate = Get-Content (Join-Path $scriptDir "AppxManifest.template.xml") -Raw -Encoding UTF8
$manifest = $manifestTemplate `
  -replace '__IDENTITY_NAME__', $IdentityName `
  -replace '__PUBLISHER__', $Publisher `
  -replace '__VERSION__', $msixVersion `
  -replace '__PUBLISHER_DISPLAY_NAME__', $PublisherDisplayName
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText((Join-Path $stageDir "AppxManifest.xml"), $manifest, $utf8NoBom)

$makeappx = Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\bin" -Filter "makeappx.exe" -Recurse -ErrorAction SilentlyContinue |
  Where-Object { $_.FullName -match '\\x64\\' } |
  Sort-Object FullName -Descending |
  Select-Object -First 1 -ExpandProperty FullName

if (-not $makeappx) {
  throw "makeappx.exe not found. Install the Windows 10/11 SDK."
}

$msixPath = Join-Path $outDir "micOwireless-Desktop-$Version-msstore.msix"
& $makeappx pack /d $stageDir /p $msixPath /o
if ($LASTEXITCODE -ne 0) {
  throw "makeappx pack failed."
}

Write-Host "MSIX ready for Partner Center upload: $msixPath"
