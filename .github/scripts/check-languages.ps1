<#
.SYNOPSIS
Fails when a module contains a Kotlin, JavaScript, TypeScript, Python, or shell file.

.DESCRIPTION
The shipped implementation, its tests, and its fixtures use only Java, Groovy, and Gradle with the Groovy DSL.
Checks files below test-gate-*/ that git tracks, plus new files that git doesn't ignore.
#>
[CmdletBinding()]
param(
    [string] $Root = (Join-Path $PSScriptRoot '../..')
)

$ErrorActionPreference = 'Stop'
$paths = @(& git -C $Root -c core.quotePath=false ls-files --cached --others --exclude-standard -- ':(glob)test-gate-*/**')
if ($LASTEXITCODE -ne 0) {
    throw "git ls-files failed in $Root."
}
# A path with special characters is quoted, so an extension can be followed by a quotation mark.
$found = @($paths | Sort-Object -Unique | Where-Object {
        $_ -match '\.(kt|kts|js|cjs|mjs|jsx|ts|tsx|py|sh|bash|zsh|ps1|psm1|bat|cmd)"?$|(^|/)gradlew$' })
if ($found) {
    throw "Use Java, Groovy, or Gradle with the Groovy DSL instead of:`n$($found -join "`n")"
}
"PASS check-languages: $($paths.Count) files below test-gate-*/"
