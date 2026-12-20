[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $SenderSerial,
    [string] $ReceiverSerial,
    [string] $Adb = "adb"
)

$ErrorActionPreference = "Stop"
$serials = @($SenderSerial)
if ($ReceiverSerial) { $serials += $ReceiverSerial }
foreach ($serial in $serials) {
    Write-Output "Device $serial"
    & $Adb -s $serial logcat -d -t 3000 -v threadtime -s "SBridgeRelay:I" "SBridgeReceiver:I" "SBridgeTestCall:I"
    if ($LASTEXITCODE -ne 0) { throw "Could not read logcat for $serial." }
}
