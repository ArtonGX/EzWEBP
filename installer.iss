; Inno Setup 6 installer script for EzWEBP (per-user, no admin required)
#ifndef MyAppVersion
  #define MyAppVersion "1.2.0"
#endif

[Setup]
AppId={{9B4E2D7A-6C3E-4E91-9A2F-5E8A1D3C7B42}
AppName=EzWEBP
AppVersion={#MyAppVersion}
AppPublisher=ArtonGX
AppPublisherURL=https://github.com/ArtonGX/EzWEBP
AppSupportURL=https://github.com/ArtonGX/EzWEBP/issues
AppUpdatesURL=https://github.com/ArtonGX/EzWEBP/releases
DefaultDirName={autopf}\EzWEBP
DefaultGroupName=EzWEBP
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
DisableProgramGroupPage=yes
CloseApplications=force
RestartApplications=no
OutputDir=dist
OutputBaseFilename=EzWEBP-Setup-v{#MyAppVersion}
SetupIconFile=app\ui\icon.ico
UninstallDisplayIcon={app}\EzWEBP.exe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Tasks]
Name: "desktopicon"; Description: "Create a &desktop shortcut"; GroupDescription: "Additional shortcuts:"

[Files]
Source: "dist\EzWEBP\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\EzWEBP"; Filename: "{app}\EzWEBP.exe"; IconFilename: "{app}\EzWEBP.exe"; AppUserModelID: "EzWEBP.Desktop.App"
Name: "{autodesktop}\EzWEBP"; Filename: "{app}\EzWEBP.exe"; IconFilename: "{app}\EzWEBP.exe"; AppUserModelID: "EzWEBP.Desktop.App"; Tasks: desktopicon

[Run]
Filename: "{app}\EzWEBP.exe"; Description: "Launch EzWEBP"; Flags: nowait postinstall skipifsilent
