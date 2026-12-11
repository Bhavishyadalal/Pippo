; Amber installer script for Inno Setup 6 (free: https://jrsoftware.org/isdl.php)
; Run build_exe.bat first (it creates build\app\Amber), then compile this file.
; build_exe.bat does both steps for you when Inno Setup is installed.

#define MyAppName "Amber"
#define MyAppVersion "1.0"
#define MyAppExe "Amber.exe"

[Setup]
AppId={{8B3C5E2A-6F41-4D7B-9A52-3E7D1C0A4B91}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher=Amber
; Per-user install: no admin prompt, and the app can write its settings and
; downloads next to itself (a Program Files install would block that).
PrivilegesRequired=lowest
DefaultDirName={localappdata}\Programs\{#MyAppName}
DisableProgramGroupPage=yes
DisableDirPage=no
DirExistsWarning=no
AlwaysShowDirOnReadyPage=yes
UninstallDisplayName={#MyAppName}
ArchitecturesInstallIn64BitMode=x64
SetupIconFile=amber.ico
UninstallDisplayIcon={app}\{#MyAppExe}
OutputDir=dist
OutputBaseFilename=AmberSetup
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a &Desktop shortcut"; GroupDescription: "Shortcuts:"
Name: "startmenu"; Description: "Add Amber to the &Start menu"; GroupDescription: "Shortcuts:"

[Files]
Source: "build\app\Amber\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\{#MyAppExe}"; WorkingDir: "{app}"; Tasks: startmenu
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExe}"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExe}"; Description: "Launch Amber"; WorkingDir: "{app}"; Flags: nowait postinstall skipifsilent

[InstallDelete]
; A yt-dlp that was updated inside an older install would override the newer one packed in this build.
; Clear it on install; the in-app Update button fetches a newer one again whenever there is one.
Type: filesandordirs; Name: "{app}\updated_site_packages"

[UninstallDelete]
; Only app-made cache is removed. Your songs, videos, settings and queue
; (downloads, video_downloads, soundboard, soundboard.json, amber_config.json, amber_data.json) are kept.
Type: filesandordirs; Name: "{app}\updated_site_packages"

[Code]
{ Amber saves settings and downloads next to Amber.exe, so it must live in a folder the user can write to. }

function IsUnder(Dir, Base: String): Boolean;
begin
  Result := (Base <> '') and (Pos(Lowercase(AddBackslash(Base)), Lowercase(AddBackslash(Dir))) = 1);
end;

function DirHasFiles(Dir: String): Boolean;
var
  FindRec: TFindRec;
begin
  Result := False;
  if FindFirst(AddBackslash(Dir) + '*', FindRec) then
  begin
    try
      repeat
        if (FindRec.Name <> '.') and (FindRec.Name <> '..') then
        begin
          Result := True;
          Break;
        end;
      until not FindNext(FindRec);
    finally
      FindClose(FindRec);
    end;
  end;
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  Dir: String;
begin
  Result := True;
  if CurPageID = wpSelectDir then
  begin
    Dir := RemoveBackslash(WizardDirValue);
    if IsUnder(Dir, ExpandConstant('{commonpf}')) or IsUnder(Dir, ExpandConstant('{commonpf32}')) or
       IsUnder(Dir, ExpandConstant('{win}')) then
    begin
      MsgBox('Amber saves its settings and downloads next to itself, and Windows does not allow that in Program Files or the Windows folder.' + #13#10 + #13#10 +
             'Please choose another folder, for example D:\Amber or a folder in your user profile.', mbError, MB_OK);
      Result := False;
      Exit;
    end;
    { Existing Amber install (has Amber.exe) is fine. Any other non-empty folder gets its own subfolder. }
    if DirExists(Dir) and DirHasFiles(Dir) and (not FileExists(AddBackslash(Dir) + '{#MyAppExe}')) then
    begin
      if MsgBox('The folder you chose is not empty.' + #13#10 + #13#10 +
                'Amber will be installed into a new "Amber" folder inside it:' + #13#10 +
                AddBackslash(Dir) + 'Amber' + #13#10 + #13#10 + 'Continue?', mbConfirmation, MB_YESNO) = IDYES then
        WizardForm.DirEdit.Text := AddBackslash(Dir) + 'Amber'
      else
        Result := False;
    end;
  end;
end;
