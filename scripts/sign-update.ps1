param([Parameter(Mandatory)][ValidateSet("release","portable","installer")]$Mode,
      [Parameter(Mandatory)][string]$Folder, [Parameter(Mandatory)][string]$Version,
      [string]$InstallerRoot='-', [string]$KeyDirectory=(Join-Path $env:LOCALAPPDATA 'KonlyutSigning'))
$ErrorActionPreference='Stop'
$pub = Join-Path $PSScriptRoot '../desktopApp/src/main/resources/update.pub'
$protected = [IO.File]::ReadAllBytes((Join-Path $KeyDirectory 'update.dpapi'))
$key = [Security.Cryptography.ProtectedData]::Unprotect($protected,$null,'CurrentUser')
try {
    [Convert]::ToBase64String($key) | & "$env:JAVA_HOME/bin/java.exe" "$PSScriptRoot/UpdateSigner.java" $Mode $Folder $Version $pub $InstallerRoot
    if ($LASTEXITCODE) {throw 'Update signing failed'}
} finally { [Array]::Clear($key,0,$key.Length) }
