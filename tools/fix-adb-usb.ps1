# Fix ADB over USB for an Honor/Huawei phone whose ADB interface was installed with
# the vendor's WinUSB GUID instead of Google's. Run elevated:
#   powershell -ExecutionPolicy Bypass -File fix-adb-usb.ps1
# It adds Google's ADB interface GUID to the device, restarts the interface, then adb.

$ErrorActionPreference = 'Stop'

$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    Write-Host 'Requesting administrator rights...'
    Start-Process powershell -Verb RunAs -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $PSCommandPath)
    exit
}

$adb = if ($env:ADB) { $env:ADB } else { 'adb' }
$googleGuid = '{F72FE0D4-CBCB-407D-8814-9ED673D0DD6B}'

$iface = Get-PnpDevice -PresentOnly | Where-Object { $_.FriendlyName -eq 'ADB Interface' } | Select-Object -First 1
if (-not $iface) {
    $iface = Get-PnpDevice -PresentOnly | Where-Object { $_.InstanceId -like 'USB\VID_339B*MI_02*' } | Select-Object -First 1
}
if (-not $iface) {
    Write-Host 'No ADB Interface found. Replug the phone and enable USB debugging.'
    Read-Host 'Press Enter to exit'
    exit 1
}

$instance = $iface.InstanceId
Write-Host "ADB interface: $instance"

$key = "HKLM:\SYSTEM\CurrentControlSet\Enum\$instance\Device Parameters"
$cur = @()
try { $cur = (Get-ItemProperty -Path $key -Name DeviceInterfaceGUIDs -ErrorAction Stop).DeviceInterfaceGUIDs } catch { }

if ($cur -notcontains $googleGuid) {
    $new = @($cur) + $googleGuid
    New-ItemProperty -Path $key -Name DeviceInterfaceGUIDs -Value $new -PropertyType MultiString -Force | Out-Null
    Write-Host "Added Google ADB GUID to $key"
} else {
    Write-Host 'Google ADB GUID already present.'
}

Write-Host 'Restarting the device interface...'
$restarted = $false
try { pnputil /restart-device "$instance" | Out-Null; $restarted = $true } catch { }
if (-not $restarted) {
    try {
        pnputil /disable-device "$instance" | Out-Null
        Start-Sleep -Seconds 2
        pnputil /enable-device "$instance" | Out-Null
        $restarted = $true
    } catch { }
}
if (-not $restarted) { Write-Host 'Automatic restart failed; replug the USB cable once.' }

Write-Host 'Restarting adb...'
& $adb kill-server | Out-Null
Start-Sleep -Seconds 1
& $adb start-server | Out-Null
Start-Sleep -Seconds 2
Write-Host '--- adb devices ---'
& $adb devices -l
Write-Host 'If the phone shows unauthorized, tap Allow USB debugging on it.'
Read-Host 'Press Enter to exit'
