#ifndef AppVersion
  #error AppVersion is required
#endif
#ifndef Payload
  #error Payload is required
#endif
#ifndef ReleaseDir
  #error ReleaseDir is required
#endif
#ifdef IsolationTest
  #define InstallerId "Konlyut.ReleaseIsolation"
  #define Product "Konlyut Release Isolation"
  #define OutputName "Konlyut-Setup-Isolation"
#else
  #define InstallerId "{{268144F1-1654-44E6-A0BC-4D079FA08B57}"
  #define Product "Konlyut"
  #define OutputName "Konlyut-Windows-v" + AppVersion
#endif

[Setup]
AppId={#InstallerId}
AppName={#Product}
AppPublisher=Konlyut
AppVersion={#AppVersion}
VersionInfoVersion={#AppVersion}.0
VersionInfoProductVersion={#AppVersion}
VersionInfoProductName=Konlyut
DefaultDirName={localappdata}\Programs\{#Product}
DefaultGroupName={#Product}
DisableDirPage=no
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0.10240
SetupIconFile=..\desktopApp\launcher\Konlyut.ico
UninstallDisplayIcon={app}\Konlyut.exe
OutputDir={#ReleaseDir}
OutputBaseFilename={#OutputName}
Compression=lzma2
SolidCompression=yes
CloseApplications=no
RestartApplications=no
WizardStyle=modern

#ifdef IsolationTest
CreateUninstallRegKey=no
#endif

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; Flags: unchecked

[Files]
Source: "{#Payload}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

#ifndef IsolationTest
[Icons]
Name: "{autoprograms}\{#Product}"; Filename: "{app}\Konlyut.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\{#Product}"; Filename: "{app}\Konlyut.exe"; WorkingDir: "{app}"; Tasks: desktopicon

[Code]
procedure CurUninstallStepChanged(Step: TUninstallStep);
var
  Value: String;
begin
  if (Step = usPostUninstall) and
     RegQueryStringValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'Konlyut', Value) and
     (CompareText(Value, '"' + ExpandConstant('{app}\Konlyut.exe') + '"') = 0) then
    RegDeleteValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'Konlyut');
end;
#endif
