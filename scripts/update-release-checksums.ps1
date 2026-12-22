$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$version = (Get-Content -Raw -LiteralPath (Join-Path $root 'desktopApp/version.txt')).Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid Windows version.' }
$androidVersion = (ConvertFrom-StringData (Get-Content -Raw -LiteralPath (Join-Path $root 'gradle.properties')))['konlyut.productVersion']
$folder = Join-Path $root "Release/$version"
$names = @("Konlyut-Windows-Portable-v$version.zip", "Konlyut-Windows-v$version.exe", "Konlyut-Windows-v$version.update")
if ($androidVersion -eq $version) { $names += "Konlyut-Android-v$version.apk" }
$lines = foreach ($name in $names) {
    $path = Join-Path $folder $name
    if (Test-Path -LiteralPath $path -PathType Leaf) {
        (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() + "  $name"
    }
}
@($lines) | Set-Content -Encoding ascii -LiteralPath (Join-Path $folder 'SHA256SUMS.txt')
