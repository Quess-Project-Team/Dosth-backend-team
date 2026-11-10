[CmdletBinding()]
param(
    [string]$BaseUrl = "http://localhost:8080",
    [Parameter(Mandatory = $true)]
    [string]$Username,
    [switch]$ResetLimiter
)

$ErrorActionPreference = "Stop"

try {
    $uri = [System.Uri]$BaseUrl
} catch {
    Write-Error "Invalid BaseUrl: $BaseUrl"
    exit 1
}

if ($uri.Host -ne "localhost" -and $uri.Host -ne "127.0.0.1") {
    Write-Error "Refusing to run: BaseUrl host must be localhost or 127.0.0.1 (got '$($uri.Host)')"
    exit 1
}

function Reset-Limiter {
    if (-not $ResetLimiter) {
        return
    }
    $repoRoot = Split-Path -Parent $PSScriptRoot
    $redisKeys = & docker compose -f (Join-Path $repoRoot 'compose.yaml') exec -T redis redis-cli --scan --pattern "admin-login:*"
    if ($redisKeys) {
        foreach ($k in $redisKeys) {
            $trimmed = $k.Trim()
            if ($trimmed) {
                & docker compose -f (Join-Path $repoRoot 'compose.yaml') exec -T redis redis-cli del $trimmed | Out-Null
            }
        }
    }
}

if (-not $ResetLimiter) {
    Write-Warning "Without -ResetLimiter the 5-logins-per-username limit will return 429 mid-run."
}

Reset-Limiter

$secPassword = Read-Host "Enter admin password for '$Username'" -AsSecureString
if ($secPassword.Length -eq 0) {
    Write-Error "Password cannot be empty"
    exit 1
}

$bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secPassword)
try {
    $plainPassword = [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
} finally {
    [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}

function Invoke-ApiRequest {
    param(
        [string]$Uri,
        [string]$Method = "GET",
        [string]$Body = $null,
        [hashtable]$Headers = @{}
    )

    $allHeaders = @{ "Content-Type" = "application/json" }
    foreach ($k in $Headers.Keys) {
        $allHeaders[$k] = $Headers[$k]
    }

    try {
        $params = @{
            Uri             = $Uri
            Method          = $Method
            Headers         = $allHeaders
            UseBasicParsing = $true
        }
        if ($Body) {
            $params["Body"] = [System.Text.Encoding]::UTF8.GetBytes($Body)
        }

        $resp = Invoke-WebRequest @params
        $respBody = $resp.Content
        $respHeaders = [System.Collections.Hashtable]::new([System.StringComparer]::OrdinalIgnoreCase)
        if ($resp.Headers) {
            if ($resp.Headers -is [System.Net.WebHeaderCollection]) {
                foreach ($k in $resp.Headers.AllKeys) {
                    if ($k) { $respHeaders[$k] = $resp.Headers[$k] }
                }
            } else {
                foreach ($h in $resp.Headers) {
                    if ($h.Key) {
                        $respHeaders[$h.Key] = ($h.Value -join ", ")
                    } elseif ($resp.Headers -is [System.Collections.IDictionary]) {
                        $respHeaders[$h] = $resp.Headers[$h]
                    }
                }
            }
        }

        return [PSCustomObject]@{
            StatusCode = [int]$resp.StatusCode
            Headers    = $respHeaders
            Body       = $respBody
            Json       = if ($respBody) { try { $respBody | ConvertFrom-Json } catch { $null } } else { $null }
        }
    } catch {
        if ($_.Exception.Response) {
            $resp = $_.Exception.Response
            $status = 0
            $respBody = ""
            $respHeaders = [System.Collections.Hashtable]::new([System.StringComparer]::OrdinalIgnoreCase)

            if ($resp -is [System.Net.HttpWebResponse]) {
                # PowerShell 5.1
                $status = [int]$resp.StatusCode
                $stream = $resp.GetResponseStream()
                if ($stream) {
                    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
                    $respBody = $reader.ReadToEnd()
                    $reader.Dispose()
                }
                if ($resp.Headers) {
                    foreach ($k in $resp.Headers.AllKeys) {
                        if ($k) { $respHeaders[$k] = $resp.Headers[$k] }
                    }
                }
            } else {
                # PowerShell 7+
                if ($resp.StatusCode) {
                    $status = [int]$resp.StatusCode
                }
                if ($resp.Content) {
                    $respBody = $resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()
                    if ($resp.Content.Headers) {
                        foreach ($h in $resp.Content.Headers) {
                            $respHeaders[$h.Key] = ($h.Value -join ", ")
                        }
                    }
                }
                if ($resp.Headers) {
                    foreach ($h in $resp.Headers) {
                        $respHeaders[$h.Key] = ($h.Value -join ", ")
                    }
                }
            }

            return [PSCustomObject]@{
                StatusCode = $status
                Headers    = $respHeaders
                Body       = $respBody
                Json       = if ($respBody) { try { $respBody | ConvertFrom-Json } catch { $null } } else { $null }
            }
        }
        throw
    }
}

function ConvertFrom-Base32 {
    param([string]$Base32String)
    $clean = $Base32String.Trim().TrimEnd('=').ToUpperInvariant()
    $alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    $bits = ""
    for ($i = 0; $i -lt $clean.Length; $i++) {
        $c = $clean[$i]
        $val = $alphabet.IndexOf($c)
        if ($val -lt 0) {
            throw "Invalid Base32 character: $c"
        }
        $bits += [Convert]::ToString($val, 2).PadLeft(5, '0')
    }
    $bytes = [System.Collections.Generic.List[byte]]::new()
    for ($i = 0; $i + 8 -le $bits.Length; $i += 8) {
        $byteBits = $bits.Substring($i, 8)
        $bytes.Add([Convert]::ToByte($byteBits, 2))
    }
    return $bytes.ToArray()
}

function Get-TotpCode {
    param([string]$Secret)
    $keyBytes = ConvertFrom-Base32 -Base32String $Secret
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $timeStep = [long][Math]::Floor($now / 30)

    $counterBytes = [BitConverter]::GetBytes([long]$timeStep)
    if ([BitConverter]::IsLittleEndian) {
        [Array]::Reverse($counterBytes)
    }

    $hmac = [System.Security.Cryptography.HMACSHA1]::new($keyBytes)
    $hash = $hmac.ComputeHash($counterBytes)
    $hmac.Dispose()

    $offset = $hash[$hash.Length - 1] -band 0x0F
    $binaryCode = (($hash[$offset] -band 0x7F) -shl 24) -bor `
                  (($hash[$offset + 1] -band 0xFF) -shl 16) -bor `
                  (($hash[$offset + 2] -band 0xFF) -shl 8) -bor `
                  ($hash[$offset + 3] -band 0xFF)

    $otp = $binaryCode % 1000000
    return $otp.ToString().PadLeft(6, '0')
}

function Wait-ForNextTotpStep {
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $remaining = 30 - ($now % 30)
    Start-Sleep -Seconds ($remaining + 1)
}

$passCount = 0
$failCount = 0

function Report-Step {
    param(
        [bool]$Success,
        [string]$StepDescription,
        [int]$StatusCode
    )
    if ($Success) {
        $script:passCount++
        Write-Host "PASS $StepDescription (HTTP $StatusCode)" -ForegroundColor Green
    } else {
        $script:failCount++
        Write-Host "FAIL $StepDescription (HTTP $StatusCode)" -ForegroundColor Red
    }
}

try {
    # Step 1: wrong password -> 401
    $wrongPassBody = @{
        username = $Username
        password = "WrongPassword999!"
    } | ConvertTo-Json -Compress

    $resp1 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $wrongPassBody
    Report-Step -Success ($resp1.StatusCode -eq 401) -StepDescription "1 wrong password -> 401" -StatusCode $resp1.StatusCode

    # Step 2: correct login on a NOT-yet-enrolled admin -> nextStep is enrollment
    $loginBody = @{
        username = $Username
        password = $plainPassword
    } | ConvertTo-Json -Compress

    $resp2 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    if ($resp2.StatusCode -eq 200 -and $resp2.Json.nextStep -eq "TOTP_VERIFICATION") {
        Write-Host "Admin '$Username' is already enrolled in TOTP. Reset TOTP in the database first to run the full smoke test. Exiting."
        exit 0
    }

    $step2Pass = ($resp2.StatusCode -eq 200 -and $resp2.Json.nextStep -eq "TOTP_ENROLLMENT" -and -not [string]::IsNullOrEmpty($resp2.Json.challenge))
    Report-Step -Success $step2Pass -StepDescription "2 correct login on a NOT-yet-enrolled admin -> enrollment challenge" -StatusCode $resp2.StatusCode
    if (-not $step2Pass) {
        Write-Host "Cannot proceed without initial enrollment challenge."
        exit 1
    }
    $enrollmentChallenge = $resp2.Json.challenge

    # Step 3: totp/enroll -> secret returned
    $enrollBody = @{
        challenge = $enrollmentChallenge
    } | ConvertTo-Json -Compress

    $resp3 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/totp/enroll" -Method "POST" -Body $enrollBody
    $totpSecret = if ($resp3.Json) { $resp3.Json.secret } else { $null }
    $step3Pass = ($resp3.StatusCode -eq 200 -and -not [string]::IsNullOrEmpty($totpSecret))
    Report-Step -Success $step3Pass -StepDescription "3 totp/enroll -> secret returned" -StatusCode $resp3.StatusCode
    if (-not $step3Pass) {
        Write-Host "Cannot proceed without TOTP secret."
        exit 1
    }

    # Step 4: totp/enroll/verify with a computed code -> 200 and 10 recovery codes
    $enrollCode = Get-TotpCode -Secret $totpSecret
    $enrollVerifyBody = @{
        challenge = $enrollmentChallenge
        code      = $enrollCode
    } | ConvertTo-Json -Compress

    $resp4 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/totp/enroll/verify" -Method "POST" -Body $enrollVerifyBody
    $recoveryCodes = if ($resp4.Json -and $resp4.Json.recoveryCodes) { @($resp4.Json.recoveryCodes) } else { @() }
    $step4Pass = ($resp4.StatusCode -eq 200 -and $recoveryCodes.Count -eq 10)
    Report-Step -Success $step4Pass -StepDescription "4 totp/enroll/verify with computed code -> 200 and 10 recovery codes" -StatusCode $resp4.StatusCode
    if (-not $step4Pass) {
        Write-Host "Cannot proceed without successful enrollment verification."
        exit 1
    }

    # Step 5: wait for the next step, login -> TOTP verification challenge
    Reset-Limiter
    Wait-ForNextTotpStep
    $resp5 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    $loginChallenge5 = if ($resp5.Json) { $resp5.Json.challenge } else { $null }
    $step5Pass = ($resp5.StatusCode -eq 200 -and $resp5.Json.nextStep -eq "TOTP_VERIFICATION" -and -not [string]::IsNullOrEmpty($loginChallenge5))
    Report-Step -Success $step5Pass -StepDescription "5 wait for next step, login -> TOTP verification challenge" -StatusCode $resp5.StatusCode
    if (-not $step5Pass) {
        Write-Host "Cannot proceed without TOTP login challenge."
        exit 1
    }

    # Step 6: totp/verify -> access and refresh tokens present
    $verifyCode6 = Get-TotpCode -Secret $totpSecret
    $verifyBody6 = @{
        challenge = $loginChallenge5
        code      = $verifyCode6
    } | ConvertTo-Json -Compress

    $resp6 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/totp/verify" -Method "POST" -Body $verifyBody6
    $accessToken = if ($resp6.Json) { $resp6.Json.accessToken } else { $null }
    $refreshToken = if ($resp6.Json) { $resp6.Json.refreshToken } else { $null }
    $step6Pass = ($resp6.StatusCode -eq 200 -and -not [string]::IsNullOrEmpty($accessToken) -and -not [string]::IsNullOrEmpty($refreshToken))
    Report-Step -Success $step6Pass -StepDescription "6 totp/verify -> access and refresh tokens present" -StatusCode $resp6.StatusCode
    if (-not $step6Pass) {
        Write-Host "Cannot proceed without tokens."
        exit 1
    }

    # Step 7: GET /api/v1/admin/test-protected without token -> 401, with access token -> 404
    $resp7a = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/test-protected" -Method "GET"
    $resp7b = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/test-protected" -Method "GET" -Headers @{ "Authorization" = "Bearer $accessToken" }
    $step7Pass = ($resp7a.StatusCode -eq 401 -and $resp7b.StatusCode -eq 404)
    Report-Step -Success $step7Pass -StepDescription "7 GET /test-protected without token (401) and with token (404)" -StatusCode $resp7b.StatusCode

    # Step 8: refresh -> new pair; reuse the OLD refresh token -> 401
    $refreshBody8 = @{
        refreshToken = $refreshToken
    } | ConvertTo-Json -Compress

    $resp8a = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/refresh" -Method "POST" -Body $refreshBody8
    $oldRefreshToken = $refreshToken
    if ($resp8a.StatusCode -eq 200 -and $resp8a.Json) {
        $refreshToken = $resp8a.Json.refreshToken
        $accessToken = $resp8a.Json.accessToken
    }

    $resp8b = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/refresh" -Method "POST" -Body $refreshBody8
    $step8Pass = ($resp8a.StatusCode -eq 200 -and $resp8b.StatusCode -eq 401)
    Report-Step -Success $step8Pass -StepDescription "8 refresh tokens and reject reuse of old refresh token" -StatusCode $resp8b.StatusCode

    # Step 9: logout with newest refresh token -> 200; refresh with it afterwards -> 401
    $logoutBody = @{
        refreshToken = $refreshToken
    } | ConvertTo-Json -Compress

    $resp9a = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/logout" -Method "POST" -Body $logoutBody
    $resp9b = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/refresh" -Method "POST" -Body $logoutBody
    $step9Pass = ($resp9a.StatusCode -eq 200 -and $resp9b.StatusCode -eq 401)
    Report-Step -Success $step9Pass -StepDescription "9 logout with newest refresh token and reject subsequent refresh" -StatusCode $resp9a.StatusCode

    # Step 10: login again -> recovery/verify with one recovery code -> tokens; login again and reuse the SAME recovery code -> 401
    Reset-Limiter
    $resp10_login1 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    $recoveryChallenge1 = if ($resp10_login1.Json) { $resp10_login1.Json.challenge } else { $null }
    $chosenRecoveryCode = $recoveryCodes[0]

    $recoveryBody1 = @{
        challenge    = $recoveryChallenge1
        recoveryCode = $chosenRecoveryCode
    } | ConvertTo-Json -Compress

    $resp10_verify1 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/recovery/verify" -Method "POST" -Body $recoveryBody1

    # Login again and reuse the SAME recovery code
    $resp10_login2 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    $recoveryChallenge2 = if ($resp10_login2.Json) { $resp10_login2.Json.challenge } else { $null }

    $recoveryBody2 = @{
        challenge    = $recoveryChallenge2
        recoveryCode = $chosenRecoveryCode
    } | ConvertTo-Json -Compress

    $resp10_verify2 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/recovery/verify" -Method "POST" -Body $recoveryBody2

    $step10Pass = ($resp10_verify1.StatusCode -eq 200 -and -not [string]::IsNullOrEmpty($resp10_verify1.Json.accessToken) -and $resp10_verify2.StatusCode -eq 401)
    Report-Step -Success $step10Pass -StepDescription "10 recovery code verification succeeds and rejects reuse of same recovery code" -StatusCode $resp10_verify2.StatusCode

    # Step 11: replay: login, verify with a valid code, login again, verify with the same code -> second is 401
    Reset-Limiter
    Wait-ForNextTotpStep
    $replayTotpCode = Get-TotpCode -Secret $totpSecret

    $resp11_login1 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    $replayChallenge1 = if ($resp11_login1.Json) { $resp11_login1.Json.challenge } else { $null }

    $replayVerifyBody1 = @{
        challenge = $replayChallenge1
        code      = $replayTotpCode
    } | ConvertTo-Json -Compress

    $resp11_verify1 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/totp/verify" -Method "POST" -Body $replayVerifyBody1

    # Immediately login again within the same time step
    $resp11_login2 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $loginBody
    $replayChallenge2 = if ($resp11_login2.Json) { $resp11_login2.Json.challenge } else { $null }

    $replayVerifyBody2 = @{
        challenge = $replayChallenge2
        code      = $replayTotpCode
    } | ConvertTo-Json -Compress

    $resp11_verify2 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/totp/verify" -Method "POST" -Body $replayVerifyBody2

    $step11Pass = ($resp11_verify1.StatusCode -eq 200 -and $resp11_verify2.StatusCode -eq 401)
    Report-Step -Success $step11Pass -StepDescription "11 TOTP replay protection rejects reuse of the same time step code" -StatusCode $resp11_verify2.StatusCode

    # Step 12: rate limit: send wrong-password logins until 429 appears (stop after 40 attempts); assert Retry-After header exists
    Reset-Limiter
    $got429 = $false
    $hasRetryAfter = $false
    $status429 = 0

    for ($attempt = 1; $attempt -le 40; $attempt++) {
        $wrongLoginBody = @{
            username = $Username
            password = "BruteForceAttempt$attempt!"
        } | ConvertTo-Json -Compress

        $resp12 = Invoke-ApiRequest -Uri "$BaseUrl/api/v1/admin/auth/login" -Method "POST" -Body $wrongLoginBody
        if ($resp12.StatusCode -eq 429) {
            $got429 = $true
            $status429 = 429
            if ($resp12.Headers -and $resp12.Headers.ContainsKey("Retry-After")) {
                $retryVal = $resp12.Headers["Retry-After"]
                if ($retryVal -match "^\d+$") {
                    $hasRetryAfter = $true
                }
            }
            break
        }
    }

    $step12Pass = ($got429 -and $hasRetryAfter)
    Report-Step -Success $step12Pass -StepDescription "12 rate limiting triggers 429 with Retry-After header" -StatusCode $status429

} finally {
    $plainPassword = $null
    [System.GC]::Collect()
    Reset-Limiter
}

Write-Host ""
Write-Host "=========================================="
Write-Host "Smoke Test Summary: $passCount PASSED, $failCount FAILED"
Write-Host "=========================================="

if ($failCount -gt 0) {
    exit 1
} else {
    exit 0
}
