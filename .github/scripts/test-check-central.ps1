[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../..'
$settings = Get-Content -LiteralPath (Join-Path $root 'settings.gradle') -Raw
$published = @([regex]::Matches($settings, "(?m)^include '([^']+)'").ForEach({ $_.Groups[1].Value }) |
    Where-Object { $_ -notin 'test-gate-fixtures', 'docs-site' })
if ($published.Count -eq 0) {
    throw 'settings.gradle includes no published modules.'
}

$temporary = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $temporary
try {
    $pom = Join-Path $temporary 'plugin.pom'
    Set-Content -LiteralPath $pom -Value '<project><version>9.8.7-RC1</version><dependencies><dependency><groupId>example</groupId><artifactId>pom-dependency</artifactId><version>2.0</version></dependency></dependencies></project>'
    $requested = [Collections.Generic.List[string]]::new()
    $missing = ''
    function Invoke-WebRequest {
        param($Uri, $Method, [switch] $SkipHttpErrorCheck, $MaximumRedirection, $TimeoutSec)
        $requested.Add($Uri)
        @{ StatusCode = $(if ($missing -and $Uri.Contains("/$missing/")) { 404 } else { 200 }) }
    }
    $check = Join-Path $PSScriptRoot 'check-central.ps1'
    $null = & $check -Version '9.8.7-RC1' -PluginPom $pom
    $checked = @($requested | Where-Object { $_ -match '/(test-gate-[a-z-]+)/9\.8\.7-RC1/' } | ForEach-Object { $Matches[1] })
    $difference = Compare-Object -ReferenceObject $published -DifferenceObject $checked
    if ($difference) {
        throw "check-central.ps1 and settings.gradle differ: $($difference | ForEach-Object { "$($_.InputObject) $($_.SideIndicator)" })"
    }
    foreach ($module in $published) {
        $missing = $module
        $failure = $null
        try { $null = & $check -Version '9.8.7-RC1' -PluginPom $pom } catch { $failure = $_ }
        if (-not $failure -or -not $failure.ToString().Contains("${module}:9.8.7-RC1 returned HTTP 404")) {
            throw "Unavailable module did not fail publication: $module"
        }
    }
    if (-not $requested.Exists([Predicate[string]] { param($url) $url.Contains('/pom-dependency/2.0/') })) {
        throw 'Plugin POM dependencies were not checked.'
    }
    "PASS check-central: all $($published.Count) published modules checked; each unavailable module rejected while all others return 200"
} finally {
    Remove-Item -LiteralPath $temporary -Recurse -Force
}
