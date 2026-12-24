[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$check = Join-Path $PSScriptRoot 'check-languages.ps1'
$temporary = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $temporary

function Add-File([string] $Path) {
    $null = New-Item -ItemType File -Force -Path (Join-Path $temporary $Path)
}

try {
    & git -C $temporary init --quiet
    foreach ($path in 'test-gate-core/src/A.java', 'test-gate-core/src/ASpec.groovy', 'test-gate-core/build.gradle',
        'test-gate-fixtures/app/a.gsp', 'docs-site/local-worktree.cjs', 'gradlew.bat') {
        Add-File $path
    }
    $null = & $check -Root $temporary

    foreach ($path in 'test-gate-core/src/main/kotlin/A.kt', 'test-gate-core/build.gradle.kts', 'test-gate-fixtures/app/a.js',
        'test-gate-fixtures/a.py', 'test-gate-runtime/run.sh', 'test-gate-fixtures/app/gradlew') {
        Add-File $path
        $failure = ''
        try { $null = & $check -Root $temporary } catch { $failure = $_.ToString() }
        if (-not $failure.Contains("`n$path")) {
            throw "The check did not reject ${path}: $failure"
        }
        Remove-Item -LiteralPath (Join-Path $temporary $path)
    }
    'PASS test-check-languages: allowed files and files outside the modules pass; each forbidden file is reported'
} finally {
    Remove-Item -LiteralPath $temporary -Recurse -Force
}
