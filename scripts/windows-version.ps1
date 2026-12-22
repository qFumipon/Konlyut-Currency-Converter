# Shared PE metadata for all Windows release binaries.
function New-KonlyutVersionSource([string]$Root) {
    $version = (Get-Content -Raw -LiteralPath (Join-Path $Root 'desktopApp/version.txt')).Trim()
    if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid product version' }
    $folder = [IO.Directory]::CreateDirectory((Join-Path $Root 'desktopApp/build/launcher'))
    $path = Join-Path $folder.FullName 'ProductVersion.cs'
    [IO.File]::WriteAllLines($path, @(
        'using System.Reflection;'
        '[assembly: AssemblyProduct("Konlyut")]'
        "[assembly: AssemblyVersion(`"$version.0`")]"
        "[assembly: AssemblyFileVersion(`"$version.0`")]"
        "[assembly: AssemblyInformationalVersion(`"$version`")]"
    ))
    return $path
}
