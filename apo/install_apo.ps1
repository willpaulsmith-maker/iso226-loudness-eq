#Requires -RunAsAdministrator
<#
.SYNOPSIS
  Install / remove the ISO 226 loudness APO on Windows playback endpoints.

.EXAMPLE
  .\install_apo.ps1 -Action List                  # show active playback endpoints
  .\install_apo.ps1 -Action Install -Endpoints 0  # attach to ONE endpoint first (recommended)
  .\install_apo.ps1 -Action Install -Endpoints all
  .\install_apo.ps1 -Action Uninstall             # restore original values, unregister DLL

.NOTES
  Per-endpoint effects live in HKLM\...\MMDevices\Audio\Render\{id}\FxProperties, which
  Windows protects. This script takes ownership of those keys (same technique Equalizer
  APO's Configurator uses), saves the original values to
  %ProgramData%\ISO226APO\backup.json, and writes the APO's CLSID into the chosen slot.
  NOTE: the APO REPLACES any vendor effect in that slot on that endpoint (it does not chain).
#>
param(
    [ValidateSet('List', 'Install', 'Uninstall')] [string]$Action = 'List',
    [string[]]$Endpoints = @(),
    [ValidateSet('Stream', 'LegacyPreMix')] [string]$Slot = 'Stream',
    [string]$Dll = (Join-Path $PSScriptRoot 'iso226_apo.dll'),
    [switch]$AsJson
)

$ErrorActionPreference = 'Stop'
$Clsid      = '{48A686E6-241A-428D-B4B5-677587FBA0A1}'
$InstallDir = Join-Path $env:ProgramFiles 'ISO226APO'
$BackupDir  = Join-Path $env:ProgramData 'ISO226APO'
$BackupFile = Join-Path $BackupDir 'backup.json'
$RenderRoot = 'SOFTWARE\Microsoft\Windows\CurrentVersion\MMDevices\Audio\Render'
$hklm       = [Microsoft.Win32.Registry]::LocalMachine
$Rights     = [System.Security.AccessControl.RegistryRights]
$Check      = [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree

# Values written per slot: name -> @(kind, data)
$SlotValues = @{
    Stream = [ordered]@{
        # PKEY_FX_StreamEffectClsid
        '{d04e05a6-594b-4fb6-a80d-01af5eed7d1d},5' = @('String', $Clsid)
        # PKEY_SFX_ProcessingModes_Supported_For_Streaming = Default signal-processing mode
        '{d3993a3f-99c2-4402-b5ec-a92a0367664b},5' = @('MultiString', [string[]]@('{C18E2F7E-933D-4965-B7D1-1EEF228D2AF3}'))
    }
    LegacyPreMix = [ordered]@{
        # PKEY_FX_PreMixEffectClsid (pre-Windows-10 style SFX)
        '{d04e05a6-594b-4fb6-a80d-01af5eed7d1d},1' = @('String', $Clsid)
    }
}

if (-not ('TokenPriv' -as [type])) {
    Add-Type -TypeDefinition @"
using System; using System.Runtime.InteropServices;
public static class TokenPriv {
  [StructLayout(LayoutKind.Sequential, Pack = 1)]
  struct TokPriv1Luid { public int Count; public long Luid; public int Attr; }
  [DllImport("advapi32.dll", SetLastError = true)] static extern bool OpenProcessToken(IntPtr h, int acc, ref IntPtr tok);
  [DllImport("advapi32.dll", SetLastError = true)] static extern bool LookupPrivilegeValue(string host, string name, ref long luid);
  [DllImport("advapi32.dll", SetLastError = true)] static extern bool AdjustTokenPrivileges(IntPtr tok, bool disAll, ref TokPriv1Luid ns, int len, IntPtr prev, IntPtr rel);
  [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();
  public static bool Enable(string priv) {
    IntPtr tok = IntPtr.Zero;
    if (!OpenProcessToken(GetCurrentProcess(), 0x28, ref tok)) return false;
    TokPriv1Luid tp; tp.Count = 1; tp.Luid = 0; tp.Attr = 2;
    if (!LookupPrivilegeValue(null, priv, ref tp.Luid)) return false;
    return AdjustTokenPrivileges(tok, false, ref tp, 0, IntPtr.Zero, IntPtr.Zero);
  }
}
"@
}
[void][TokenPriv]::Enable('SeTakeOwnershipPrivilege')
[void][TokenPriv]::Enable('SeRestorePrivilege')

function Grant-RegKey([string]$sub) {
    $admins = New-Object System.Security.Principal.NTAccount('BUILTIN', 'Administrators')
    $k = $hklm.OpenSubKey($sub, $Check, $Rights::TakeOwnership)
    if (-not $k) { return $false }
    $acl = $k.GetAccessControl([System.Security.AccessControl.AccessControlSections]::None)
    $acl.SetOwner($admins)
    $k.SetAccessControl($acl)
    $k.Close()
    $k = $hklm.OpenSubKey($sub, $Check, ($Rights::ChangePermissions -bor $Rights::ReadPermissions))
    $acl = $k.GetAccessControl()
    $rule = New-Object System.Security.AccessControl.RegistryAccessRule(
        $admins, 'FullControl', 'ContainerInherit', 'None', 'Allow')
    $acl.SetAccessRule($rule)
    $k.SetAccessControl($acl)
    $k.Close()
    return $true
}

function Get-RenderEndpoints {
    $root = $hklm.OpenSubKey($RenderRoot)
    $i = 0
    foreach ($id in $root.GetSubKeyNames()) {
        $ep = $root.OpenSubKey($id)
        if ($ep.GetValue('DeviceState') -ne 1) { continue }   # 1 = active
        $props = $ep.OpenSubKey('Properties')
        $name = $null; $adapter = $null
        if ($props) {
            $name    = $props.GetValue('{a45c254e-df1c-4efd-8020-67d146a850e0},2')
            if (-not $name) { $name = $props.GetValue('{a45c254e-df1c-4efd-8020-67d146a850e0},14') }
            $adapter = $props.GetValue('{b3f8fa53-0004-438e-9003-51a46e139bfc},6')
        }
        $fx = $ep.OpenSubKey('FxProperties')
        $attached = $false
        if ($fx) { foreach ($v in $fx.GetValueNames()) { if ("$($fx.GetValue($v))" -eq $Clsid) { $attached = $true } } }
        [pscustomobject]@{ Index = $i; Name = $name; Adapter = $adapter; Attached = $attached; Id = $id }
        $i++
    }
}

function Resolve-Targets($all) {
    # with -File, "-Endpoints 0,1" arrives as the single string "0,1": split it
    $list = @($Endpoints | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    if ($list.Count -eq 0) { throw "Specify -Endpoints all  or  -Endpoints 0,1  (see -Action List)." }
    if ($list -contains 'all') { return $all }
    $want = $list | ForEach-Object { [int]$_ }
    return $all | Where-Object { $want -contains $_.Index }
}

function Read-Backup {
    if (Test-Path $BackupFile) { return (Get-Content $BackupFile -Raw | ConvertFrom-Json) }
    return $null
}

function Restart-Audio {
    Write-Host 'Restarting Windows Audio...'
    Restart-Service -Name audiosrv -Force
}

switch ($Action) {

    'List' {
        $eps = @(Get-RenderEndpoints)
        if ($AsJson) { ConvertTo-Json -InputObject $eps -Compress }
        else { $eps | Format-Table Index, Name, Adapter, Attached -AutoSize }
    }

    'Install' {
        if (-not (Test-Path $Dll)) { throw "DLL not found: $Dll  (run build.bat first)" }
        $targets = @(Resolve-Targets @(Get-RenderEndpoints))
        if ($targets.Count -eq 0) { throw 'No matching endpoints.' }

        New-Item -ItemType Directory -Force -Path $InstallDir, $BackupDir | Out-Null
        $dest = Join-Path $InstallDir 'iso226_apo.dll'
        Copy-Item $Dll $dest -Force
        & regsvr32.exe /s $dest
        if ($LASTEXITCODE -ne 0) { throw "regsvr32 failed ($LASTEXITCODE)" }

        $backup = @{}
        $existing = Read-Backup
        if ($existing) { $existing.PSObject.Properties | ForEach-Object { $backup[$_.Name] = $_.Value } }

        foreach ($t in $targets) {
            Write-Host "Attaching to [$($t.Index)] $($t.Name) ($($t.Adapter))"
            $epSub = "$RenderRoot\$($t.Id)"
            $fxSub = "$epSub\FxProperties"

            [void](Grant-RegKey $epSub)
            $fx = $hklm.OpenSubKey($fxSub, $true)
            if (-not $fx) {
                $ep = $hklm.OpenSubKey($epSub, $true)
                $fx = $ep.CreateSubKey('FxProperties'); $ep.Close()
            }
            [void](Grant-RegKey $fxSub)
            $fx = $hklm.OpenSubKey($fxSub, $true)

            if (-not $backup.ContainsKey($t.Id)) {      # never overwrite the first (original) backup
                $saved = @{}
                foreach ($slotName in $SlotValues.Keys) {
                    foreach ($vn in $SlotValues[$slotName].Keys) {
                        if ($saved.ContainsKey($vn)) { continue }
                        $val = $fx.GetValue($vn)
                        if ($null -ne $val) {
                            $saved[$vn] = @{ Exists = $true; Kind = "$($fx.GetValueKind($vn))"; Value = $val }
                        } else {
                            $saved[$vn] = @{ Exists = $false }
                        }
                    }
                }
                $backup[$t.Id] = $saved
            }

            foreach ($vn in $SlotValues[$Slot].Keys) {
                $kind, $data = $SlotValues[$Slot][$vn]
                $fx.SetValue($vn, $data, [Microsoft.Win32.RegistryValueKind]$kind)
            }
            $fx.Close()
        }

        $backup | ConvertTo-Json -Depth 6 | Set-Content -Path $BackupFile -Encoding UTF8
        Restart-Audio
        Write-Host 'Done. Play something; if it is silent or wrong, run -Action Uninstall.'
    }

    'Uninstall' {
        $backup = Read-Backup
        if ($backup) {
            foreach ($prop in $backup.PSObject.Properties) {
                $id = $prop.Name
                $epSub = "$RenderRoot\$id"
                if (-not $hklm.OpenSubKey($epSub)) { continue }
                Write-Host "Restoring endpoint $id"
                [void](Grant-RegKey $epSub)
                if ($hklm.OpenSubKey("$epSub\FxProperties")) { [void](Grant-RegKey "$epSub\FxProperties") }
                $fx = $hklm.OpenSubKey("$epSub\FxProperties", $true)
                if (-not $fx) { continue }
                foreach ($vp in $prop.Value.PSObject.Properties) {
                    $vn = $vp.Name; $info = $vp.Value
                    if ($info.Exists) {
                        $val = $info.Value
                        if ($info.Kind -eq 'MultiString') { $val = [string[]]@($val) }
                        $fx.SetValue($vn, $val, [Microsoft.Win32.RegistryValueKind]$info.Kind)
                    } else {
                        $fx.DeleteValue($vn, $false)
                    }
                }
                $fx.Close()
            }
        } else {
            Write-Warning 'No backup file found; nothing to restore on endpoints.'
        }
        $dest = Join-Path $InstallDir 'iso226_apo.dll'
        if (Test-Path $dest) { & regsvr32.exe /u /s $dest }
        Restart-Audio
        try { Remove-Item $InstallDir -Recurse -Force -ErrorAction Stop } catch { Write-Warning "Could not delete $InstallDir yet (DLL in use); reboot and delete it." }
        if (Test-Path $BackupFile) { Remove-Item $BackupFile -Force }
        Write-Host 'Uninstalled.'
    }
}
