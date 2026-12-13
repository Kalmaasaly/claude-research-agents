<#
.SYNOPSIS
  Creates a new ResearchDesk admin key and prints it with its SHA-256 hash.

.DESCRIPTION
  Keep the key secret (a password manager): it manages every customer. Give the server only the hash, as
  ACCESS_ADMIN_KEY_SHA256 (in Render, or in the .env file for Docker Compose). Nothing is saved or sent anywhere.

.EXAMPLE
  .\scripts\new-admin-key.ps1
#>
$bytes = New-Object byte[] 24
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$key = "rd_admin_" + -join ($bytes | ForEach-Object { "{0:x2}" -f $_ })
$sha = [Security.Cryptography.SHA256]::Create()
$hash = -join ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($key)) | ForEach-Object { "{0:x2}" -f $_ })

Write-Host ""
Write-Host "Admin key (keep it secret, store it in a password manager):" -ForegroundColor Yellow
Write-Host "  $key"
Write-Host ""
Write-Host "ACCESS_ADMIN_KEY_SHA256 (give this to the server):" -ForegroundColor Cyan
Write-Host "  $hash"
Write-Host ""
