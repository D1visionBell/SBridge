# Fetch the offline Persian digit Vosk model used by the Sender.
#
# The model zip (~30 MB) is intentionally NOT in this repository: GitHub's
# web upload rejects files over 25 MB. CI fetches it automatically; for a
# local Windows build, run this once before Gradle:
#   powershell -ExecutionPolicy Bypass -File android\tools\fetch_vosk_model.ps1
# The file is downloaded from the pinned upstream EZcall commit and its
# SHA-256 is verified; a mismatch aborts loudly and leaves no bad file.
$ErrorActionPreference = 'Stop'

$ModelName = 'vosk-fa-digits-0.42-v1.zip'
$ModelUrls = @(
    'https://github.com/D1visionBell/SBridge/releases/download/assets-v1/vosk-fa-digits-0.42-v1.zip',
    'https://raw.githubusercontent.com/ehsatn/EZcall/f638d59192403a720fb11c8abbd45ff243d1cb0a/android/app/src/main/assets/vosk-fa-digits-0.42-v1.zip'
)
$ModelSha256 = 'ee738296a864ad93f231782f94927b71a280024542d6d040f038fac1c52adac9'

$DestDir = Join-Path $PSScriptRoot '..\app\src\main\assets'
$Dest = Join-Path $DestDir $ModelName

if ((Test-Path $Dest) -and
    ((Get-FileHash -Algorithm SHA256 $Dest).Hash.ToLowerInvariant() -eq $ModelSha256)) {
    Write-Host "Vosk model already present and verified: $Dest"
    exit 0
}

New-Item -ItemType Directory -Force -Path $DestDir | Out-Null
$Tmp = "$Dest.download"
try {
    $Downloaded = $false
    foreach ($Url in $ModelUrls) {
        try {
            Write-Host "Downloading Vosk model from $Url ..."
            Invoke-WebRequest -Uri $Url -OutFile $Tmp
            $Downloaded = $true
            break
        } catch {
            Write-Host "Download failed from $Url; trying next source."
        }
    }
    if (-not $Downloaded) { throw 'Vosk model download failed from all sources.' }
    $Actual = (Get-FileHash -Algorithm SHA256 $Tmp).Hash.ToLowerInvariant()
    if ($Actual -ne $ModelSha256) {
        throw "Vosk model SHA-256 mismatch! expected $ModelSha256, got $Actual. Refusing to use the downloaded file."
    }
    Move-Item -Force $Tmp $Dest
    Write-Host "Vosk model downloaded and verified (SHA-256 $ModelSha256): $Dest"
} finally {
    if (Test-Path $Tmp) { Remove-Item -Force $Tmp }
}
