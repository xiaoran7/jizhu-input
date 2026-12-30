param(
    [switch]$Test,
    [string]$TestWav,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot 'build')
)
$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$deps = Join-Path $repository '.deps\windows-voice'
$sdk = Join-Path $deps 'sdk'
$output = Join-Path $OutputDirectory 'jizhu-voice.exe'

& node (Join-Path $repository 'input-core\prepare.mjs') windows-voice $OutputDirectory
if ($LASTEXITCODE -ne 0) { throw 'Windows voice dependency preparation failed' }

& g++ -std=c++20 -O1 -Wall -Wextra -Werror -municode -DUNICODE -D_UNICODE -static `
    "-I$sdk" "-I$deps" (Join-Path $PSScriptRoot 'jizhu_voice.cpp') `
    (Join-Path $PSScriptRoot 'microphone.cpp') (Join-Path $PSScriptRoot 'voice_log.cpp') `
    (Join-Path $sdk 'libvosk.lib') -o $output -lwinhttp -lwinmm -lole32 -ladvapi32
if ($LASTEXITCODE -ne 0) { throw "Windows voice build failed with exit code $LASTEXITCODE" }
Write-Output "Built $output"

if ($Test) {
    $consentTest = Join-Path $OutputDirectory 'microphone_consent_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static (Join-Path $repository 'windows-tsf\test\microphone_consent_test.cpp') -o $consentTest
    if ($LASTEXITCODE -ne 0) { throw 'Microphone consent test build failed' }
    & $consentTest
    if ($LASTEXITCODE -ne 0) { throw "Microphone consent test failed: $LASTEXITCODE" }
    $stallTest = Join-Path $OutputDirectory 'microphone_stall_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static (Join-Path $repository 'windows-tsf\test\microphone_stall_test.cpp') -o $stallTest
    if ($LASTEXITCODE -ne 0) { throw 'Microphone stall test build failed' }
    & $stallTest
    if ($LASTEXITCODE -ne 0) { throw "Microphone stall test failed: $LASTEXITCODE" }
    if (-not $TestWav) {
        $TestWav = & (Join-Path $PSScriptRoot 'test\make-wav.ps1') $OutputDirectory
    }
    & node (Join-Path $PSScriptRoot 'verify.mjs') $output $TestWav
    if ($LASTEXITCODE -ne 0) { throw 'Windows voice tests failed' }
}
