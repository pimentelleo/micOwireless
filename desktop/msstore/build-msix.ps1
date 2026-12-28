param(
  [Parameter(Mandatory = $true)]
  [string]$Version,
  [Parameter(Mandatory = $true)]
  [string]$IdentityName,
  [Parameter(Mandatory = $true)]
  [string]$Publisher,
  [Parameter(Mandatory = $true)]
  [string]$PublisherDisplayName,
  [switch]$TestSign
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

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$packageJsonPath = Join-Path $desktopDir "package.json"
$tauriConfPath = Join-Path $tauriDir "tauri.conf.json"
$cargoTomlPath = Join-Path $tauriDir "Cargo.toml"

# Backup versioned manifests so the working tree stays clean after packaging
$origPackageJson = [System.IO.File]::ReadAllText($packageJsonPath, $utf8NoBom)
$origTauriConf = [System.IO.File]::ReadAllText($tauriConfPath, $utf8NoBom)
$origCargoToml = [System.IO.File]::ReadAllText($cargoTomlPath, $utf8NoBom)

try {
  Write-Host "Syncing version $Version temporarily into desktop manifests..."
  foreach ($jsonPath in @($packageJsonPath, $tauriConfPath)) {
    $data = Get-Content -Path $jsonPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $data.version = $Version
    $json = ($data | ConvertTo-Json -Depth 10) + "`n"
    [System.IO.File]::WriteAllText($jsonPath, $json, $utf8NoBom)
  }
  $updatedCargo = [regex]::Replace($origCargoToml, '(?m)^version\s*=\s*"[^"]+"', "version = `"$Version`"", 1)
  [System.IO.File]::WriteAllText($cargoTomlPath, $updatedCargo, $utf8NoBom)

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
} finally {
  # Always restore original manifests so git stays clean
  [System.IO.File]::WriteAllText($packageJsonPath, $origPackageJson, $utf8NoBom)
  [System.IO.File]::WriteAllText($tauriConfPath, $origTauriConf, $utf8NoBom)
  [System.IO.File]::WriteAllText($cargoTomlPath, $origCargoToml, $utf8NoBom)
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
foreach ($iconName in @("StoreLogo.png", "Square44x44Logo.png", "Square71x71Logo.png", "Square150x150Logo.png", "Square310x310Logo.png")) {
  $srcIcon = Join-Path $iconsDir $iconName
  if (-not (Test-Path $srcIcon)) {
    throw "Missing required MSIX icon: $srcIcon"
  }
  Copy-Item $srcIcon (Join-Path $assetsDir $iconName) -Force
}

$wideLogoSrc = Join-Path $scriptDir "assets\Wide310x150Logo.png"
if (-not (Test-Path $wideLogoSrc)) {
  throw "Missing required 310x150 wide tile logo: $wideLogoSrc"
}
Copy-Item $wideLogoSrc (Join-Path $assetsDir "Wide310x150Logo.png") -Force

$manifestTemplate = Get-Content (Join-Path $scriptDir "AppxManifest.template.xml") -Raw -Encoding UTF8
$manifest = $manifestTemplate `
  -replace '__IDENTITY_NAME__', $IdentityName `
  -replace '__PUBLISHER__', $Publisher `
  -replace '__VERSION__', $msixVersion `
  -replace '__PUBLISHER_DISPLAY_NAME__', $PublisherDisplayName
[System.IO.File]::WriteAllText((Join-Path $stageDir "AppxManifest.xml"), $manifest, $utf8NoBom)

$sdkBin = "C:\Program Files (x86)\Windows Kits\10\bin"
$makeappx = Get-ChildItem $sdkBin -Filter "makeappx.exe" -Recurse -ErrorAction SilentlyContinue |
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

if (-not (Test-Path $msixPath) -or (Get-Item $msixPath).Length -le 0) {
  throw "Generated MSIX package is missing or empty: $msixPath"
}

if ($TestSign) {
  $signtool = Get-ChildItem $sdkBin -Filter "signtool.exe" -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match '\\x64\\' } |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName
  if (-not $signtool) {
    throw "signtool.exe not found. Install the Windows 10/11 SDK."
  }
  $cert = New-SelfSignedCertificate -Type Custom -Subject $Publisher `
    -KeyUsage DigitalSignature -FriendlyName "micOwireless MSIX Test Cert" `
    -CertStoreLocation "Cert:\CurrentUser\My" `
    -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")
  $pfxPath = Join-Path $outDir "micowireless-test-cert.pfx"
  $cerPath = Join-Path $outDir "micowireless-test-cert.cer"
  $pwd = ConvertTo-SecureString -String "micowireless-dev" -Force -AsPlainText
  Export-PfxCertificate -Cert $cert -FilePath $pfxPath -Password $pwd | Out-Null
  Export-Certificate -Cert $cert -FilePath $cerPath | Out-Null
  & $signtool sign /fd SHA256 /f $pfxPath /p "micowireless-dev" $msixPath
  if ($LASTEXITCODE -ne 0) {
    throw "signtool test signing failed."
  }
  Write-Host "Test-signed MSIX (for local sideload/WACK only — do NOT upload test-signed build if Partner Center asks for unsigned or matching Publisher): $msixPath"
  Write-Host "Public test cert exported to: $cerPath"
} else {
  $sizeMb = [math]::Round((Get-Item $msixPath).Length / 1MB, 2)
  Write-Host "Unsigned MSIX ready for Microsoft Partner Center upload ($sizeMb MB): $msixPath"
}
