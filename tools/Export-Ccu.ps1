<#
.SYNOPSIS
  Runs ccu-export.hms on the CCU (read-only) and saves the raw inventory locally.
.EXAMPLE
  .\tools\Export-Ccu.ps1
.EXAMPLE
  .\tools\Export-Ccu.ps1 -Login     # asks for CCU user/password, uses HTTPS
#>
param(
	[string]$CcuHost = 'ccu3-webui',
	[switch]$Login,
	[string]$OutFile = (Join-Path $PSScriptRoot '..\private\ccu-export.tsv')
)
$ErrorActionPreference = 'Stop'
$latin1 = [Text.Encoding]::GetEncoding('ISO-8859-1')
$script = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'ccu-export.hms'))

$request = @{
	Uri             = "http://${CcuHost}:8181/tclrega.exe"
	Method          = 'Post'
	Body            = $latin1.GetBytes($script)
	ContentType     = 'text/plain; charset=iso-8859-1'
	UseBasicParsing = $true
	TimeoutSec      = 120
}
if ($Login) {
	# The CCU uses a self-signed certificate, so it cannot be validated here.
	# Affects this PowerShell process only.
	Add-Type -TypeDefinition @'
using System.Net; using System.Security.Cryptography.X509Certificates;
public class CcuCertPolicy : ICertificatePolicy {
	public bool CheckValidationResult(ServicePoint s, X509Certificate c, WebRequest r, int p) { return true; }
}
'@
	[Net.ServicePointManager]::CertificatePolicy = New-Object CcuCertPolicy
	[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
	$cred = Get-Credential -Message "Login for $CcuHost"
	$pair = '{0}:{1}' -f $cred.UserName, $cred.GetNetworkCredential().Password
	$request.Headers = @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($pair)) }
	$request.Uri = "https://${CcuHost}:48181/tclrega.exe"
}

try {
	$response = Invoke-WebRequest @request
} catch [Net.WebException] {
	$status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
	if ($status -in 401, 403) { Write-Output "The CCU refused access (HTTP $status). Run again with -Login."; exit 2 }
	throw
}

$text = $latin1.GetString($response.RawContentStream.ToArray())
$trailer = $text.LastIndexOf('<xml><exec>')   # ReGa appends its variables here
if ($trailer -ge 0) { $text = $text.Substring(0, $trailer) }
$lines = $text -split "`r?`n" | Where-Object { $_ }

New-Item -ItemType Directory -Force (Split-Path $OutFile) | Out-Null
[IO.File]::WriteAllLines([IO.Path]::GetFullPath($OutFile), [string[]]@($lines), (New-Object Text.UTF8Encoding $false))

$names = @{ I = 'interfaces'; R = 'rooms'; F = 'functions'; G = 'programs'; V = 'system variables'; D = 'devices'; C = 'channels'; P = 'datapoints' }
$lines | Group-Object { ($_ -split "`t")[0] } | Where-Object { $names[$_.Name] } | ForEach-Object { '{0,6} {1}' -f $_.Count, $names[$_.Name] }
if (@($lines)[-1] -ne 'END') { Write-Output 'WARNING: the export is incomplete (END marker missing).'; exit 3 }
"Saved to $([IO.Path]::GetFullPath($OutFile))"
