# Sets up the release signing key as GitHub Actions secrets, from this computer. Nothing secret is
# printed or written to a log: the keystore and its password go straight from here to GitHub's
# encrypted secrets through the GitHub CLI.
#
# New key (first setup):
#   ./scripts/set-signing-key.ps1 -New
# Give an existing keystore a new, strong password (same key, so installed apps keep updating):
#   ./scripts/set-signing-key.ps1 -Keystore path\to\passman.keystore [-Alias androiddebugkey]
#
# You choose the new keystore password (at least 16 characters; keep it in your password manager).
# Needs: keytool (from a JDK) on PATH or in JAVA_HOME, and `gh` signed in to the repository.
# Sets: DEBUG_KEYSTORE_BASE64, PASSMAN_KEYSTORE_PASSWORD, PASSMAN_KEY_PASSWORD, PASSMAN_KEY_ALIAS.
#
# Keep the keystore file and its password somewhere safe and offline: without the same key, phones
# refuse to install a new version over the one they have.

[CmdletBinding(DefaultParameterSetName = 'Existing')]
param(
    [Parameter(ParameterSetName = 'New', Mandatory)] [switch] $New,
    [Parameter(ParameterSetName = 'Existing', Mandatory)] [string] $Keystore,
    [string] $Alias = 'androiddebugkey',
    # Where the protected keystore is kept on this computer.
    [string] $SaveTo = (Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'passman-release.keystore')
)

$ErrorActionPreference = 'Stop'

function Find-Keytool {
    $onPath = Get-Command keytool -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    foreach ($name in 'keytool.exe', 'keytool') {
        if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin/$name"))) { return (Join-Path $env:JAVA_HOME "bin/$name") }
    }
    throw 'keytool not found: install a JDK, or set JAVA_HOME.'
}

function Read-Secret([string] $prompt) {
    $secure = Read-Host -Prompt $prompt -AsSecureString
    return [System.Net.NetworkCredential]::new('', $secure).Password
}

function Read-NewPassword {
    while ($true) {
        $first = Read-Secret 'New keystore password (16+ characters)'
        if ($first.Length -lt 16) { Write-Warning 'Use at least 16 characters.'; continue }
        if ((Read-Secret 'Type it again') -ne $first) { Write-Warning "They don't match."; continue }
        return $first
    }
}

$keytool = Find-Keytool
gh auth status *> $null
if ($LASTEXITCODE -ne 0) { throw 'Sign in to GitHub first: gh auth login' }
if (Test-Path $SaveTo) { throw "$SaveTo already exists: move it away, or pass -SaveTo." }

$work = Join-Path ([IO.Path]::GetTempPath()) ('passman-key-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null
$file = Join-Path $work 'passman.keystore'
try {
    # Passwords reach keytool through environment variables (-storepass:env), never its command line.
    if (-not $New) {
        if (-not (Test-Path $Keystore)) { throw "No keystore at $Keystore" }
        $env:PASSMAN_OLD_PW = Read-Secret 'Current keystore password'
    }
    $env:PASSMAN_NEW_PW = Read-NewPassword
    if ($New) {
        & $keytool -genkeypair -noprompt -keystore $file -storetype PKCS12 -alias $Alias -keyalg RSA -keysize 3072 -validity 36500 `
            -dname 'CN=PassManager,O=PassManager' -storepass:env PASSMAN_NEW_PW -keypass:env PASSMAN_NEW_PW | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'keytool could not create the keystore.' }
        Write-Warning 'This is a NEW signing key: phones with a build signed by another key must uninstall it first.'
    } else {
        # Copied into a PKCS12 keystore with the new password; the key and its certificate stay the same.
        & $keytool -importkeystore -noprompt -srckeystore $Keystore -destkeystore $file -deststoretype PKCS12 `
            -srcalias $Alias -destalias $Alias -srcstorepass:env PASSMAN_OLD_PW -srckeypass:env PASSMAN_OLD_PW `
            -deststorepass:env PASSMAN_NEW_PW -destkeypass:env PASSMAN_NEW_PW | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'keytool could not open that keystore (wrong password or alias?).' }
    }
    $pem = & $keytool -exportcert -keystore $file -alias $Alias -storepass:env PASSMAN_NEW_PW -rfc
    if ($LASTEXITCODE -ne 0) { throw 'keytool could not read the new keystore.' }

    [Convert]::ToBase64String([IO.File]::ReadAllBytes($file)) | gh secret set DEBUG_KEYSTORE_BASE64
    if ($LASTEXITCODE -ne 0) { throw 'gh could not set DEBUG_KEYSTORE_BASE64.' }
    foreach ($name in 'PASSMAN_KEYSTORE_PASSWORD', 'PASSMAN_KEY_PASSWORD') {
        $env:PASSMAN_NEW_PW | gh secret set $name
        if ($LASTEXITCODE -ne 0) { throw "gh could not set $name." }
    }
    $Alias | gh secret set PASSMAN_KEY_ALIAS
    if ($LASTEXITCODE -ne 0) { throw 'gh could not set PASSMAN_KEY_ALIAS.' }

    Copy-Item $file $SaveTo
    $der = [Convert]::FromBase64String((($pem | Where-Object { $_ -notmatch '-----' }) -join ''))
    $digest = [Security.Cryptography.SHA256]::Create().ComputeHash($der)
    Write-Host "Kept the keystore at ${SaveTo}: store it, and its password, somewhere safe and offline."
    Write-Host ('Signing certificate SHA-256: ' + (($digest | ForEach-Object { $_.ToString('X2') }) -join ':'))
    Write-Host 'Secrets set: DEBUG_KEYSTORE_BASE64, PASSMAN_KEYSTORE_PASSWORD, PASSMAN_KEY_PASSWORD, PASSMAN_KEY_ALIAS.'
} finally {
    Remove-Item Env:PASSMAN_NEW_PW, Env:PASSMAN_OLD_PW -ErrorAction SilentlyContinue
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
