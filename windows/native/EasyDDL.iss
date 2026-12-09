[Setup]
AppId={{2D35A8B7-05B1-4B0D-91DE-A93D9788E0E7}
AppName=EasyDDL
AppVersion={#EasyDDLVersion}
AppPublisher=EasyDDL
AppPublisherURL=https://github.com/Gni233/EasyDDL
AppUpdatesURL=https://github.com/Gni233/EasyDDL/releases
DefaultDirName={localappdata}\Programs\EasyDDL
DefaultGroupName=EasyDDL
DisableProgramGroupPage=yes
UninstallDisplayIcon={app}\EasyDDL.exe
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
PrivilegesRequired=lowest
SetupIconFile={#EasyDDLIcon}
OutputDir={#EasyDDLOutput}
OutputBaseFilename=easyddl-win-setup-x64-{#EasyDDLVersion}
VersionInfoVersion={#EasyDDLVersion}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
RestartApplications=no

[Languages]
#ifdef EasyDDLChineseMessages
Name: "zhcn"; MessagesFile: "{#EasyDDLChineseMessages}"
#endif
Name: "en"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; Flags: unchecked

[Files]
Source: "{#EasyDDLImage}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\EasyDDL"; Filename: "{app}\EasyDDL.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\EasyDDL"; Filename: "{app}\EasyDDL.exe"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\EasyDDL.exe"; Description: "{cm:LaunchProgram,EasyDDL}"; Flags: nowait postinstall skipifsilent

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Entry: String;
begin
  if (CurUninstallStep = usUninstall) and
     RegQueryStringValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'EasyDDL', Entry) and
     (CompareText(Entry, '"' + ExpandConstant('{app}\EasyDDL.exe') + '" --background') = 0) then
    RegDeleteValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'EasyDDL');
end;
