param(
    [switch]$Test,
    [string]$TestWav,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot 'build')
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$core = Join-Path $root '..\input-core'
$api = Join-Path $root '..\.deps\windows\dist\include'
$include = Join-Path $root 'include'
$output = Join-Path $OutputDirectory 'jizhu-tsf.dll'
$voiceRoot = Join-Path $root '..\windows-voice'

& node (Join-Path $core 'prepare.mjs') windows $OutputDirectory
if ($LASTEXITCODE -ne 0) { throw 'Rime preparation failed' }

& g++ -std=c++20 -Wall -Wextra -Werror -shared -municode -DUNICODE -D_UNICODE -static `
    "-I$include" "-I$core" "-I$api" (Join-Path $root 'src\jizhu_tsf.cpp') (Join-Path $root 'src\engine.cpp') -o $output `
    (Join-Path $root 'src\dictation.cpp') (Join-Path $root 'src\popup.cpp') `
    -lole32 -loleaut32 -luuid -ladvapi32 -luser32 -lgdi32 -lcomctl32 -lgdiplus -lmsimg32 -lshell32

if ($LASTEXITCODE -ne 0) {
    throw "Windows TSF build failed with exit code $LASTEXITCODE"
}

Write-Output "Built $output"
& (Join-Path $voiceRoot 'build.ps1') -OutputDirectory (Join-Path $OutputDirectory 'voice')

if ($Test) {
    $predictionTest = Join-Path $OutputDirectory 'prediction_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$core" "-I$api" (Join-Path $core 'test\prediction_test.cpp') -o $predictionTest
    if ($LASTEXITCODE -ne 0) { throw 'Prediction test build failed' }
    & $predictionTest
    if ($LASTEXITCODE -ne 0) { throw "Prediction test failed: $LASTEXITCODE" }
    $composerMoveTest = Join-Path $OutputDirectory 'composer_move_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$core" "-I$api" (Join-Path $core 'test\composer_move_test.cpp') -o $composerMoveTest
    if ($LASTEXITCODE -ne 0) { throw 'Composer move test build failed' }
    & $composerMoveTest
    if ($LASTEXITCODE -ne 0) { throw "Composer move test failed: $LASTEXITCODE" }
    $coreComposerTest = Join-Path $OutputDirectory 'core_composer_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$core" "-I$api" (Join-Path $core 'test\composer_test.cpp') -o $coreComposerTest
    if ($LASTEXITCODE -ne 0) { throw 'Core composer test build failed' }
    & $coreComposerTest
    if ($LASTEXITCODE -ne 0) { throw "Core composer test failed: $LASTEXITCODE" }
    $ledgerTest = Join-Path $OutputDirectory 'ledger_buffer_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\ledger_buffer_test.cpp') -o $ledgerTest
    if ($LASTEXITCODE -ne 0) { throw 'Ledger buffer test build failed' }
    & $ledgerTest
    if ($LASTEXITCODE -ne 0) { throw "Ledger buffer test failed: $LASTEXITCODE" }
    $popupLayoutTest = Join-Path $OutputDirectory 'popup_layout_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\popup_layout_test.cpp') -o $popupLayoutTest
    if ($LASTEXITCODE -ne 0) { throw 'Popup layout test build failed' }
    & $popupLayoutTest
    if ($LASTEXITCODE -ne 0) { throw "Popup layout test failed: $LASTEXITCODE" }
    $dictationProtocolTest = Join-Path $OutputDirectory 'dictation_protocol_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\dictation_protocol_test.cpp') -o $dictationProtocolTest
    if ($LASTEXITCODE -ne 0) { throw 'Dictation protocol test build failed' }
    & $dictationProtocolTest
    if ($LASTEXITCODE -ne 0) { throw "Dictation protocol test failed: $LASTEXITCODE" }
    $dictationStateTest = Join-Path $OutputDirectory 'dictation_state_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\dictation_state_test.cpp') -o $dictationStateTest
    if ($LASTEXITCODE -ne 0) { throw 'Dictation state test build failed' }
    & $dictationStateTest
    if ($LASTEXITCODE -ne 0) { throw "Dictation state test failed: $LASTEXITCODE" }
    $microphoneConsentTest = Join-Path $OutputDirectory 'microphone_consent_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\microphone_consent_test.cpp') -o $microphoneConsentTest
    if ($LASTEXITCODE -ne 0) { throw 'Microphone consent test build failed' }
    & $microphoneConsentTest
    if ($LASTEXITCODE -ne 0) { throw "Microphone consent test failed: $LASTEXITCODE" }
    $microphoneStallTest = Join-Path $OutputDirectory 'microphone_stall_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\microphone_stall_test.cpp') -o $microphoneStallTest
    if ($LASTEXITCODE -ne 0) { throw 'Microphone stall test build failed' }
    & $microphoneStallTest
    if ($LASTEXITCODE -ne 0) { throw "Microphone stall test failed: $LASTEXITCODE" }
    $popupThemeTest = Join-Path $OutputDirectory 'popup_theme_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\popup_theme_test.cpp') -o $popupThemeTest
    if ($LASTEXITCODE -ne 0) { throw 'Popup theme test build failed' }
    & $popupThemeTest
    if ($LASTEXITCODE -ne 0) { throw "Popup theme test failed: $LASTEXITCODE" }
    $popupActionTest = Join-Path $OutputDirectory 'popup_action_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\popup_action_test.cpp') -o $popupActionTest
    if ($LASTEXITCODE -ne 0) { throw 'Popup action test build failed' }
    & $popupActionTest
    if ($LASTEXITCODE -ne 0) { throw "Popup action test failed: $LASTEXITCODE" }
    $editorPunctuationTest = Join-Path $OutputDirectory 'editor_punctuation_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -static "-I$(Join-Path $root 'src')" (Join-Path $root 'test\editor_punctuation_test.cpp') -o $editorPunctuationTest
    if ($LASTEXITCODE -ne 0) { throw 'Editor punctuation test build failed' }
    & $editorPunctuationTest
    if ($LASTEXITCODE -ne 0) { throw "Editor punctuation test failed: $LASTEXITCODE" }
    if (-not $TestWav) {
        $TestWav = & (Join-Path $voiceRoot 'test\make-wav.ps1') $OutputDirectory
    }
    $TestWav = (Resolve-Path -LiteralPath $TestWav).Path
    $testProgram = Join-Path $OutputDirectory 'composer_test.exe'
    & g++ -std=c++20 -Wall -Wextra -Werror -municode -DUNICODE -D_UNICODE -static "-I$include" (Join-Path $root 'test\composer_test.cpp') `
        -o $testProgram -lole32 -luuid -luser32
    if ($LASTEXITCODE -ne 0) { throw 'Test build failed' }
    $voice = Join-Path $OutputDirectory 'voice\jizhu-voice.exe'
    & node (Join-Path $voiceRoot 'verify.mjs') $voice $TestWav $testProgram
    if ($LASTEXITCODE -ne 0) { throw "TSF test failed: $LASTEXITCODE" }
}
