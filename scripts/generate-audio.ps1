param([string]$VoiceName = 'Microsoft Irina Desktop')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$audioRoot = Join-Path $PSScriptRoot '../android/src/main/assets/audio/ru'
[IO.Directory]::CreateDirectory($audioRoot) | Out-Null
$phrases = [ordered]@{
    instruction = 'Реши пример. Введи ответ и нажми кнопку Ответить.'
    multiply = 'умножить на'
    question = 'Сколько получится?'
    correct = 'Верно! Отличная работа.'
    incorrect = 'Пока неверно. Правильный ответ показан на экране.'
    expired = 'Время вышло. После паузы нажми Решать дальше.'
}
for ($number=0; $number -le 100; $number++) { $phrases["number_$number"] = [string]$number }
$speaker = [System.Speech.Synthesis.SpeechSynthesizer]::new()
try {
    $speaker.SelectVoice($VoiceName)
    $speaker.Rate = -1
    $format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(
        16000,[System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,
        [System.Speech.AudioFormat.AudioChannel]::Mono)
    foreach ($entry in $phrases.GetEnumerator()) {
        $speaker.SetOutputToWaveFile((Join-Path $audioRoot ($entry.Key + '.wav')),$format)
        $speaker.Speak($entry.Value)
        $speaker.SetOutputToNull()
    }
} finally { $speaker.Dispose() }
$manifest = [ordered]@{ language='ru-RU'; voice=$VoiceName; sampleRate=16000; phrases=$phrases }
[IO.File]::WriteAllText((Join-Path $audioRoot 'manifest.json'),($manifest | ConvertTo-Json -Depth 5),[Text.UTF8Encoding]::new($false))
Write-Output "Generated $($phrases.Count) bundled speech recordings."
