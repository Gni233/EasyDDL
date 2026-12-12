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
VersionInfoProductName=EasyDDL
VersionInfoDescription=EasyDDL Setup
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
Source: "{#EasyDDLImage}\EasyDDL.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\EasyDDLBridge.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\chaoxing-assignments.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\chaoxing-courses.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\chaoxing-local-draft.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\chaoxing-work-detail.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#EasyDDLImage}\chaoxing-work-previews.js"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\EasyDDL"; Filename: "{app}\EasyDDL.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\EasyDDL"; Filename: "{app}\EasyDDL.exe"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\EasyDDL.exe"; Description: "{cm:LaunchProgram,EasyDDL}"; Flags: nowait postinstall skipifsilent

[Code]
const
  UninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{2D35A8B7-05B1-4B0D-91DE-A93D9788E0E7}_is1';
var
  UpgradingLegacy: Boolean;

function LegacyFileAttributes(const Name: String): LongWord;
  external 'GetFileAttributesW@kernel32.dll stdcall';

function PlainInstalledFile(Path: String): Boolean;
var
  Parent: String;
begin
  Result := False;
  if not FileExists(Path) then Exit;
  repeat
    // A failed lookup also sets the reparse-point bit. Skip the entire path.
    if (LegacyFileAttributes(Path) and $400) <> 0 then Exit;
    Parent := ExtractFileDir(Path);
    if Parent = Path then Break;
    Path := Parent;
  until Path = '';
  Result := True;
end;

function PreviousInstallation: Boolean;
var
  Previous, Root: String;
begin
  Root := AddBackslash(ExpandConstant('{app}'));
  Result := RegQueryStringValue(HKCU, UninstallKey, 'InstallLocation', Previous) and
    (CompareText(AddBackslash(Previous), Root) = 0) and
    PlainInstalledFile(Root + 'unins000.dat') and
    PlainInstalledFile(Root + 'unins000.exe') and
    PlainInstalledFile(Root + 'app\EasyDDL.cfg') and
    PlainInstalledFile(Root + 'runtime\release');
end;

procedure RegisterExtraCloseApplicationsResources;
begin
  if PreviousInstallation and PlainInstalledFile(ExpandConstant('{app}\EasyDDLResident.exe')) then
    RegisterExtraCloseApplicationsResource(False, ExpandConstant('{app}\EasyDDLResident.exe'));
end;

procedure RemoveLegacyFile(RelativePath, Expected: String);
var
  Root, Target, Directory: String;
begin
  Root := AddBackslash(ExpandConstant('{app}'));
  Target := Root + RelativePath;
  if not PlainInstalledFile(Target) then Exit;
  try
    if CompareText(GetSHA256OfFile(Target), Expected) <> 0 then Exit;
    if not DeleteFile(Target) then begin
      Log('Could not remove old EasyDDL file: ' + RelativePath);
      Exit;
    end;
    // Remove only empty parent directories of this exact verified file.
    Directory := ExtractFileDir(RelativePath);
    while Directory <> '' do begin
      if not RemoveDir(Root + Directory) then Break;
      Directory := ExtractFileDir(Directory);
    end;
  except
    Log('Could not verify old EasyDDL file: ' + RelativePath);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssInstall then UpgradingLegacy := PreviousInstallation;
  if (CurStep = ssPostInstall) and UpgradingLegacy then begin
    #include "LegacyPayload.iss"
  end;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Entry: String;
begin
  if (CurUninstallStep = usUninstall) and
     RegQueryStringValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'EasyDDL', Entry) and
     (CompareText(Entry, '"' + ExpandConstant('{app}\EasyDDL.exe') + '" --background') = 0) then
    RegDeleteValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Run', 'EasyDDL');
end;
