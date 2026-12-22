param([string]$Directory)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$voice = New-Object System.Speech.Synthesis.SpeechSynthesizer
try {
    $chinese = $voice.GetInstalledVoices() | Where-Object {
        $_.Enabled -and $_.VoiceInfo.Culture.Name -eq 'zh-CN'
    } | Select-Object -First 1
    if (-not $chinese) { throw 'Install a Chinese SAPI voice or specify -TestWav <path>' }
    $voice.SelectVoice($chinese.VoiceInfo.Name)
    $format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, 16, 1)
    $wav = Join-Path $Directory 'voice-test.wav'
    $voice.SetOutputToWaveFile($wav, $format)
    $voice.Speak('今天下午开会，请记得带上资料。明天上午，在图书馆见面。')
    $wav
} finally {
    $voice.Dispose()
}
