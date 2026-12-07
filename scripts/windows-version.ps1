# Generate the PE version resource from the same property used by both application builds.
function New-KonlyutVersionSource([string]$Root) {
    $metadata = ConvertFrom-StringData (Get-Content -Raw -LiteralPath (Join-Path $Root 'gradle.properties'))
    $version = $metadata['konlyut.productVersion']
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
