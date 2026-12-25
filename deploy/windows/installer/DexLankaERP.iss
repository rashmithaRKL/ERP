#ifndef ReleaseVersion
  #error Build this installer with build-release.py and a release version.
#endif

[Setup]
AppId=DexLankaERP
AppName=DexLanka ERP
AppVersion={#ReleaseVersion}
AppPublisher=DexLanka
VersionInfoVersion={#ReleaseVersion}.0
DefaultDirName={commonpf64}\DexLanka ERP
CreateAppDir=no
Uninstallable=no
DisableWelcomePage=no
DisableProgramGroupPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0.17763
SetupMutex=Global\DexLankaERP-Wizard
SetupLogging=yes
CloseApplications=no
RestartApplications=no
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
OutputDir=.
OutputBaseFilename=DexLanka-ERP-{#ReleaseVersion}-x64
#ifdef SignSetup
SignTool=DexLankaSigning
#endif

[Files]
; Only the PowerShell entry point may change the installed program or data.
Source: "payload\*"; DestDir: "{tmp}\payload"; Flags: dontcopy noencryption recursesubdirs

[Run]
Filename: "{code:LocalSite}"; Description: "Open DexLanka ERP in your browser"; Check: IsFreshSetup; Flags: shellexec nowait postinstall skipifsilent unchecked runasoriginaluser

[Code]
var
  TypePage: TInputOptionWizardPage;
  ServerPage: TInputQueryWizardPage;
  ShopPage: TInputQueryWizardPage;
  BackupPage: TInputFileWizardPage;
  ProgressPage: TOutputMarqueeProgressWizardPage;
  ProgramRoot, DataRoot: String;
  Upgrading, Retrying, Installing, Attempted: Boolean;
  InstallError: String;

function IsFreshRetry: Boolean;
begin
  Result := FileExists(ProgramRoot + '\.dexlanka-installing');
end;

function IsExistingInstallation: Boolean;
begin
  Result := not IsFreshRetry and
    (FileExists(DataRoot + '\config\dexlanka.json') or FileExists(ProgramRoot + '\app\erp-api.jar'));
end;

function IsFreshSetup: Boolean;
begin
  Result := not Upgrading;
end;

procedure InitializeWizard;
var
  SettingsPrompt: String;
begin
  ProgramRoot := ExpandConstant('{commonpf64}\DexLanka ERP');
  DataRoot := ExpandConstant('{commonappdata}\DexLankaERP');
  Retrying := IsFreshRetry;
  Upgrading := IsExistingInstallation;

  if Retrying then
    SettingsPrompt := 'Use the same administrator email and ports as the original setup attempt.'
  else
    SettingsPrompt := 'Enter the first administrator''s email and the local API and database ports. ' +
      'A shop server needs no administrator email.';
  { V126: "Install as shop server" pairs this computer with a cloud workspace for one shop. }
  TypePage := CreateInputOptionPage(wpWelcome, 'Installation type', 'Choose what this computer will be.',
    'A shop server keeps the tills of one shop selling when the internet drops and syncs their sales with your ' +
    'cloud workspace when it is back.', True, False);
  TypePage.Add('Business server: this computer runs the workspace');
  TypePage.Add('Install as shop server: serves the tills of one shop for a cloud workspace');
  if ExpandConstant('{param:SHOPSERVER|0}') = '1' then
    TypePage.SelectedValueIndex := 1
  else
    TypePage.SelectedValueIndex := 0;

  ServerPage := CreateInputQueryPage(TypePage.ID, 'Local server settings',
    'Set up the server on this computer.', SettingsPrompt);
  ServerPage.Add('Administrator email', False);
  ServerPage.Add('API port', False);
  ServerPage.Add('PostgreSQL port', False);
  ServerPage.Values[0] := ExpandConstant('{param:BOOTSTRAPEMAIL|}');
  ServerPage.Values[1] := ExpandConstant('{param:APIPORT|8080}');
  ServerPage.Values[2] := ExpandConstant('{param:PGPORT|5432}');

  ShopPage := CreateInputQueryPage(ServerPage.ID, 'Shop server',
    'Pair this computer with your cloud workspace.',
    'In the workspace, open Point of sale, Setup, Shop servers and add a shop server for this shop. Enter the ' +
    'workspace address and the one-time pairing code it shows (valid for 24 hours).');
  ShopPage.Add('Cloud workspace address (https://...)', False);
  ShopPage.Add('Pairing code', True);
  ShopPage.Values[0] := ExpandConstant('{param:CLOUDURL|}');

  BackupPage := CreateInputFilePage(ShopPage.ID, 'Encrypted backups',
    'Select the backup owner''s public key if it is available.',
    'Leave this field empty to configure encrypted backups after setup.');
  BackupPage.Add('Backup public key (optional)', 'PEM public key (*.pem)|*.pem|All files (*.*)|*.*', '.pem');
  BackupPage.Values[0] := ExpandConstant('{param:BACKUPPUBLICKEY|}');

  ProgressPage := CreateOutputMarqueeProgressPage('Setting up DexLanka ERP',
    'Keep Setup open while the server is prepared and checked.');
end;

function IsShopServer: Boolean;
begin
  Result := not Upgrading and (TypePage.SelectedValueIndex = 1);
end;

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := (Upgrading and ((PageID = TypePage.ID) or (PageID = ServerPage.ID) or (PageID = ShopPage.ID) or
    (PageID = BackupPage.ID))) or ((PageID = ShopPage.ID) and not IsShopServer);
end;

function ValidEmail(const Value: String): Boolean;
var
  AtIndex, Index: Integer;
begin
  Result := False;
  AtIndex := Pos('@', Value);
  if (AtIndex < 2) or (AtIndex = Length(Value)) or (Length(Value) > 254) then
    Exit;
  if Value[1] = '-' then
    Exit;
  for Index := 1 to Length(Value) do
    if (Index <> AtIndex) and
      (Pos(Value[Index], 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._+-') = 0) then
      Exit;
  Result := True;
end;

function ValidPort(const Value: String): Boolean;
var
  Index, Port: Integer;
begin
  Result := False;
  if (Length(Value) < 1) or (Length(Value) > 5) then
    Exit;
  for Index := 1 to Length(Value) do
    if Pos(Value[Index], '0123456789') = 0 then
      Exit;
  Port := StrToIntDef(Value, 0);
  Result := (Port > 0) and (Port <= 65535);
end;

function ValidKeyFile(const Value: String): Boolean;
begin
  Result := False;
  if Length(Value) < 4 then
    Exit;
  if (Copy(Value, 2, 2) <> ':\') or (Pos(':', Copy(Value, 3, Length(Value))) <> 0) or
    (Pos('"', Value) <> 0) or (Value[Length(Value)] = '\') then
    Exit;
  Result := FileExists(Value);
end;

function ValidCloudUrl(const Value: String): Boolean;
var
  Index: Integer;
begin
  Result := False;
  if (Length(Value) < 12) or (Length(Value) > 253) or (Copy(Value, 1, 8) <> 'https://') then
    Exit;
  for Index := 9 to Length(Value) do
    if Pos(Value[Index], 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-:') = 0 then
      Exit;
  Result := True;
end;

function ValidPairingCode(const Value: String): Boolean;
var
  Index: Integer;
begin
  Result := False;
  if (Length(Value) < 50) or (Length(Value) > 280) or (Copy(Value, 1, 6) <> 'dlsp1_') or (Pos('.', Value) = 0) then
    Exit;
  for Index := 1 to Length(Value) do
    if Pos(Value[Index], 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-.') = 0 then
      Exit;
  Result := True;
end;

function FreshSettingsError(ValidateServer, ValidateShop, ValidateBackup: Boolean): String;
var
  KeyFile, Cloud: String;
begin
  Result := '';
  if ValidateServer then
  begin
    ServerPage.Values[0] := Trim(ServerPage.Values[0]);
    ServerPage.Values[1] := Trim(ServerPage.Values[1]);
    ServerPage.Values[2] := Trim(ServerPage.Values[2]);
    if not (IsShopServer and (ServerPage.Values[0] = '')) and not ValidEmail(ServerPage.Values[0]) then
      Result := 'Enter the first administrator''s email address.'
    else if not ValidPort(ServerPage.Values[1]) or not ValidPort(ServerPage.Values[2]) then
      Result := 'Enter API and PostgreSQL port numbers from 1 to 65535.'
    else if StrToIntDef(ServerPage.Values[1], 0) = StrToIntDef(ServerPage.Values[2], 0) then
      Result := 'Choose different API and PostgreSQL ports.';
  end;
  if (Result = '') and ValidateShop and IsShopServer then
  begin
    Cloud := Trim(ShopPage.Values[0]);
    if (Length(Cloud) > 0) and (Cloud[Length(Cloud)] = '/') then
      Cloud := Copy(Cloud, 1, Length(Cloud) - 1);
    ShopPage.Values[0] := Cloud;
    ShopPage.Values[1] := Trim(ShopPage.Values[1]);
    if not ValidCloudUrl(Cloud) then
      Result := 'Enter the cloud workspace address, starting with https:// (no path).'
    else if not ValidPairingCode(ShopPage.Values[1]) then
      Result := 'Enter the pairing code from Point of sale, Setup, Shop servers (it starts with dlsp1_).';
  end;
  if (Result = '') and ValidateBackup then
  begin
    KeyFile := Trim(BackupPage.Values[0]);
    BackupPage.Values[0] := KeyFile;
    if (KeyFile <> '') and not ValidKeyFile(KeyFile) then
      Result := 'Select an existing backup public key file on a local drive.';
  end;
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  Problem: String;
begin
  Problem := FreshSettingsError(CurPageID = ServerPage.ID, CurPageID = ShopPage.ID, CurPageID = BackupPage.ID);
  Result := Problem = '';
  if not Result then
    SuppressibleMsgBox(Problem, mbError, MB_OK, IDOK);
end;

function LocalSite(Param: String): String;
begin
  Result := 'http://127.0.0.1:' + IntToStr(StrToIntDef(ServerPage.Values[1], 0)) + '/';
end;

function UpdateReadyMemo(Space, NewLine, MemoUserInfoInfo, MemoDirInfo, MemoTypeInfo,
  MemoComponentsInfo, MemoGroupInfo, MemoTasksInfo: String): String;
begin
  if Upgrading then
    Result := 'Update the existing DexLanka ERP server using its current configuration.'
  else
  begin
    if Retrying then
      Result := 'Retry setup using the same email and ports as the original attempt.'
    else
      Result := 'Install the local DexLanka ERP server.';
    if IsShopServer then
      Result := Result + NewLine + NewLine + 'Shop server for: ' + ShopPage.Values[0] + NewLine +
        'Health page: ' + LocalSite('') + 'edge/status' + NewLine +
        'PostgreSQL port: ' + ServerPage.Values[2]
    else
      Result := Result + NewLine + NewLine + 'Administrator: ' + ServerPage.Values[0] + NewLine +
        'Local access: ' + LocalSite('') + NewLine +
        'PostgreSQL port: ' + ServerPage.Values[2];
    if BackupPage.Values[0] <> '' then
      Result := Result + NewLine + 'Backup public key: ' + BackupPage.Values[0];
  end;
  Result := Result + NewLine + NewLine + 'Program files: ' + ProgramRoot + NewLine + 'Server data: ' + DataRoot;
end;

procedure CurPageChanged(CurPageID: Integer);
begin
  if (CurPageID = wpFinished) and IsFreshSetup then
  begin
    if IsShopServer then
      WizardForm.FinishedLabel.Caption := 'The shop server pairs with ' + ShopPage.Values[0] + ' now.' +
        #13#10 + #13#10 + 'Check the cloud link at ' + LocalSite('') + 'edge/status, then open this ' +
        'computer''s address on each till and sign in with the workspace accounts as usual.' + #13#10
    else
      WizardForm.FinishedLabel.Caption := 'Sign in at ' + LocalSite('') + #13#10 + #13#10 +
        'As an administrator, read the one-time password from this file:' + #13#10 +
        DataRoot + '\keys\api\app.bootstrap-password' + #13#10;
    WizardForm.IncTopDecHeight(WizardForm.RunList, WizardForm.AdjustLabelHeight(WizardForm.FinishedLabel));
  end;
end;

procedure CancelButtonClick(CurPageID: Integer; var Cancel, Confirm: Boolean);
begin
  if Installing then
    Cancel := False;
end;

function Quoted(const Value: String): String;
begin
  Result := '"' + Value + '"';
end;

function RunServerSetup: String;
var
  BundleRoot, PowerShell, ScriptFile, Arguments, PairingFile: String;
  ResultCode: Integer;
begin
  PairingFile := '';
  Result := '';
  BundleRoot := ExpandConstant('{tmp}\payload');
  ScriptFile := BundleRoot + '\scripts\Install-ErpServer.ps1';
  ProgressPage.SetText('Extracting the release into temporary storage.', '');
  ExtractTemporaryFiles('{tmp}\payload\*');
  if not FileExists(ScriptFile) or not FileExists(BundleRoot + '\bundle-manifest.json') then
    RaiseException('Setup could not stage the bundle manifest and server installer.');

  PowerShell := ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe');
  Arguments := '-NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File ' + Quoted(ScriptFile) +
    ' -BundleRoot ' + Quoted(BundleRoot) + ' -ProgramRoot ' + Quoted(ProgramRoot) + ' -DataRoot ' + Quoted(DataRoot);
  if not Upgrading then
  begin
    if ServerPage.Values[0] <> '' then
      Arguments := Arguments + ' -BootstrapEmail ' + Quoted(ServerPage.Values[0]);
    Arguments := Arguments + ' -ApiPort ' + IntToStr(StrToIntDef(ServerPage.Values[1], 0)) +
      ' -PgPort ' + IntToStr(StrToIntDef(ServerPage.Values[2], 0));
    if IsShopServer then
    begin
      { The pairing code goes through a file in Setup's private temporary folder, never on the command line. }
      PairingFile := ExpandConstant('{tmp}\shop-pairing.txt');
      if not SaveStringToFile(PairingFile, ShopPage.Values[1], False) then
        RaiseException('Setup could not prepare the pairing code.');
      Arguments := Arguments + ' -ShopServer -CloudUrl ' + Quoted(ShopPage.Values[0]) +
        ' -PairingTokenFile ' + Quoted(PairingFile);
    end;
    if BackupPage.Values[0] <> '' then
      Arguments := Arguments + ' -BackupPublicKeyFile ' + Quoted(BackupPage.Values[0]);
  end;
  ProgressPage.SetText('Applying server changes and checking service health.', '');
  try
    if not ExecAndLogOutput(PowerShell, Arguments, BundleRoot, SW_SHOWNORMAL,
      ewWaitUntilTerminated, ResultCode, nil) then
      Result := 'Could not start Windows PowerShell. ' + SysErrorMessage(ResultCode)
    else if ResultCode <> 0 then
      Result := 'Server setup stopped with exit code ' + IntToStr(ResultCode) + '.';
  finally
    if PairingFile <> '' then
      DeleteFile(PairingFile);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  if not Attempted then
  begin
    Attempted := True;
    Installing := True;
    ProgressPage.Show;
    ProgressPage.Animate;
    try
      try
        if (Upgrading <> IsExistingInstallation) or (Retrying <> IsFreshRetry) then
          InstallError := 'The server installation changed while Setup was open. Close Setup and run it again.'
        else
        begin
          if not Upgrading then
            InstallError := FreshSettingsError(True, True, True);
          if InstallError = '' then
            InstallError := RunServerSetup;
        end;
      except
        InstallError := GetExceptionMessage;
      end;
    finally
      Installing := False;
      ProgressPage.Hide;
    end;
    if InstallError <> '' then
    begin
      Log(InstallError);
      InstallError := InstallError + #13#10 + 'Setup log: ' + ExpandConstant('{log}');
    end;
  end;
  Result := InstallError;
end;
