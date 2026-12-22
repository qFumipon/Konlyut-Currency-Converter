param(
    [Parameter(Mandatory)] [string]$Iscc,
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$Iscc = (Resolve-Path -LiteralPath $Iscc).Path
if (-not $JdkHome) { throw 'Set JAVA_HOME to the release JDK.' }
$env:JAVA_HOME = $JdkHome
$version = (Get-Content -Raw -LiteralPath (Join-Path $root 'desktopApp/version.txt')).Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid release version.' }

Push-Location $root
try {
    & .\gradlew.bat :desktopApp:packageUberJarForCurrentOS :desktopApp:windowsRuntimeLicenses --offline --configure-on-demand --no-daemon --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Windows release compilation failed.' }
    $stage = New-Item -ItemType Directory -Path (Join-Path $root ('desktopApp/build/windows-release/' + [Guid]::NewGuid()))
    $payload = Join-Path $stage.FullName 'Installer'
    $portable = Join-Path $stage.FullName 'Portable'
    if (!$OutputDirectory) { $OutputDirectory = Join-Path $root "Release/$version" }
    $output = New-Item -ItemType Directory -Force -Path $OutputDirectory
    $jlinkArgs = @('--module-path', (Join-Path $JdkHome 'jmods'), '--add-modules',
        'java.desktop,java.net.http,java.logging,java.naming,java.prefs,java.xml,jdk.crypto.ec',
        '--output', $payload, '--strip-debug', '--no-header-files', '--no-man-pages')
    & (Join-Path $JdkHome 'bin/jlink.exe') @jlinkArgs
    if ($LASTEXITCODE -ne 0) { throw 'Runtime creation failed.' }
    foreach ($relative in @('lib/jawt.lib','lib/jvm.lib','lib/fontconfig.properties.src')) {
        $developmentFile = Join-Path $payload $relative
        if (Test-Path -LiteralPath $developmentFile -PathType Leaf) { Remove-Item -LiteralPath $developmentFile }
    }
    $app = New-Item -ItemType Directory -Path (Join-Path $payload 'app')
    Copy-Item -LiteralPath "desktopApp/build/compose/jars/Konlyut-windows-x64-$version.jar" -Destination (Join-Path $app.FullName 'Konlyut.jar')
    Copy-Item -LiteralPath @('LICENSE', 'THIRD_PARTY_NOTICES.md') -Destination $payload
    Copy-Item -LiteralPath 'desktopApp/build/runtime-notices' -Destination (Join-Path $payload 'licenses') -Recurse
    $innoLicense = Join-Path (Split-Path -Parent $Iscc) 'license.txt'
    if (Test-Path -LiteralPath $innoLicense) {
        Copy-Item -LiteralPath $innoLicense -Destination (Join-Path $payload 'licenses/Inno-Setup.txt')
    }

    $csc = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
    $uiClient = Get-ChildItem -LiteralPath (Join-Path $env:WINDIR 'Microsoft.NET/assembly/GAC_MSIL/UIAutomationClient') -Recurse -Filter UIAutomationClient.dll -File | Select-Object -First 1
    $uiTypes = Get-ChildItem -LiteralPath (Join-Path $env:WINDIR 'Microsoft.NET/assembly/GAC_MSIL/UIAutomationTypes') -Recurse -Filter UIAutomationTypes.dll -File | Select-Object -First 1
    if (-not $uiClient -or -not $uiTypes) { throw 'Windows UI Automation assemblies are unavailable.' }
    . (Join-Path $PSScriptRoot 'windows-version.ps1')
    $metadata = New-KonlyutVersionSource $root
    $selectionArgs = @('/nologo', '/target:winexe', "/out:$(Join-Path $app.FullName 'KonlyutSelection.exe')",
        '/reference:System.Windows.Forms.dll', '/reference:System.Core.dll',
        "/reference:$($uiClient.FullName)", "/reference:$($uiTypes.FullName)", $metadata, (Join-Path $root 'desktopApp\launcher\KonlyutSelection.cs'))
    & $csc @selectionArgs
    if ($LASTEXITCODE -ne 0) { throw 'Selection helper compilation failed.' }
    Copy-Item -LiteralPath $payload -Destination $portable -Recurse
    $launcherArgs = @('/nologo', '/target:winexe', '/platform:x64', '/reference:System.Windows.Forms.dll',
        ('/win32icon:' + (Join-Path $root 'desktopApp\launcher\Konlyut.ico')),
        (Join-Path $root 'desktopApp\launcher\KonlyutLauncher.cs'),
        '/define:KONLYUT_RELEASE', $metadata)
    & $csc "/out:$(Join-Path $payload 'Konlyut.exe')" @launcherArgs
    if ($LASTEXITCODE -ne 0) { throw 'Installer launcher compilation failed.' }
    & $csc /define:KONLYUT_PORTABLE "/out:$(Join-Path $portable 'Konlyut.exe')" @launcherArgs
    if ($LASTEXITCODE -ne 0) { throw 'Portable launcher compilation failed.' }

    Copy-Item -LiteralPath 'scripts/windows-portable-readme.txt' -Destination (Join-Path $portable 'README.txt')
    & "$PSScriptRoot/sign-update.ps1" installer $payload $version
    & "$PSScriptRoot/sign-update.ps1" portable $portable $version
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = Join-Path $stage.FullName "Konlyut-Windows-Portable-v$version.zip"
    [IO.Compression.ZipFile]::CreateFromDirectory($portable, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)
    Move-Item -LiteralPath $zip -Destination $output.FullName -Force
    & $Iscc "/DAppVersion=$version" "/DPayload=$payload" "/DReleaseDir=$($stage.FullName)" 'scripts/konlyut-windows.iss'
    if ($LASTEXITCODE -ne 0) { throw 'Installer packaging failed.' }
    Move-Item -LiteralPath (Join-Path $stage.FullName "Konlyut-Windows-v$version.exe") -Destination $output.FullName -Force
    & "$PSScriptRoot/sign-update.ps1" release $output.FullName $version $payload
    Write-Output "STAGING=$($stage.FullName)"
    Get-ChildItem -LiteralPath $output.FullName -File -Filter "Konlyut-*-v$version.*" |
        Sort-Object Name | ForEach-Object {
            (Get-FileHash -LiteralPath $_.FullName).Hash.ToLowerInvariant() + "  " + $_.Name
        } | Set-Content -Encoding ascii -LiteralPath (Join-Path $output.FullName 'SHA256SUMS.txt')
} finally { Pop-Location }
