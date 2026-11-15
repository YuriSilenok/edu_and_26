param([string]$VoiceName='Microsoft Irina Desktop')
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Speech
$audioRoot=Join-Path $PSScriptRoot '../android/src/main/assets/audio/ru'
$modules=Get-Content -Raw -Encoding UTF8 (Join-Path $PSScriptRoot '../android/src/main/assets/curriculum/modules.json') | ConvertFrom-Json
$speaker=[System.Speech.Synthesis.SpeechSynthesizer]::new()
try {
    $speaker.SelectVoice($VoiceName);$speaker.Rate=-1
    $format=[System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(16000,[System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,[System.Speech.AudioFormat.AudioChannel]::Mono)
    $count=0
    $manifest=[ordered]@{russianVoice=$VoiceName;englishVoice="Microsoft Zira Desktop";sampleRate=16000;phrases=[ordered]@{}}
    foreach($module in $modules){
        $modulePath=Join-Path $audioRoot ('module_'+$module.id+'.wav')
        $manifest.phrases["module_"+$module.id]=$module.title+". "+$module.description+" Нажми на название, чтобы начать занятие."
        if(!(Test-Path -LiteralPath $modulePath)){
            $speaker.SetOutputToWaveFile($modulePath,$format);$speaker.Speak(($module.title+'. '+$module.description+' Нажми на название, чтобы начать занятие.'));$speaker.SetOutputToNull();$count++
        }
        foreach($question in $module.questions){
        foreach($pair in @(@($question.audio,$question.speech),@($question.feedbackAudio,$question.feedbackSpeech))){
            $path=Join-Path $audioRoot ($pair[0]+'.wav')
            $manifest.phrases[$pair[0]]=$pair[1]
            if((Test-Path -LiteralPath $path) -and $module.id -ne "english"){continue}
            $speaker.SetOutputToWaveFile($path,$format)
            if($module.id -eq 'english'){
                $prompt=[System.Speech.Synthesis.PromptBuilder]::new([Globalization.CultureInfo]::GetCultureInfo('ru-RU'))
                foreach($fragment in [regex]::Split([string]$pair[1],'([A-Za-z]+)')){
                    if(!$fragment){continue}
                    if($fragment -match '^[A-Za-z]+$'){$prompt.StartVoice('Microsoft Zira Desktop');$prompt.AppendText($fragment);$prompt.EndVoice()}
                    else{$prompt.AppendText($fragment)}
                }
                $speaker.Speak($prompt)
            }else{$speaker.Speak([string]$pair[1])}
            $speaker.SetOutputToNull();$count++
        }
    }}
}finally{$speaker.Dispose()}
[IO.File]::WriteAllText((Join-Path $audioRoot "curriculum-manifest.json"),($manifest | ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false))
Write-Output "Generated $count curriculum recordings."
