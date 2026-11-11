# One-time local setup of the two secrets the Dosth backend needs.
# Generates random keys for THIS machine only. Nothing is committed or printed.
# Safe to re-run: an existing value is never overwritten.
$ErrorActionPreference = 'Stop'

function Set-SecretIfMissing([string]$Name) {
    $existing = [Environment]::GetEnvironmentVariable($Name, 'User')
    if ([string]::IsNullOrWhiteSpace($existing)) {
        $bytes = New-Object byte[] 32
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        $rng.GetBytes($bytes)
        $rng.Dispose()
        $value = [Convert]::ToBase64String($bytes)
        [Environment]::SetEnvironmentVariable($Name, $value, 'User')
        Set-Item -Path "Env:$Name" -Value $value
        Write-Host "$Name : generated and saved for your Windows user."
    } else {
        Set-Item -Path "Env:$Name" -Value $existing
        Write-Host "$Name : already set, left unchanged."
    }
}

Set-SecretIfMissing 'JWT_SECRET'
Set-SecretIfMissing 'ADMIN_TOTP_ENCRYPTION_KEY'
Write-Host 'Done. Open a NEW PowerShell window (and restart your IDE) so every window sees the values.'
Write-Host 'Do NOT change ADMIN_TOTP_ENCRYPTION_KEY later: stored admin TOTP secrets could no longer be decrypted.'
