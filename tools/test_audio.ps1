# Windows PowerShell 5.1 or PowerShell 7 on Windows. Uses installed desktop voices only.
param(
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../app/src/androidTest/assets')
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech

$fixtures = @(
    @{
        File = 'ru.wav'
        Voice = 'Microsoft Irina Desktop'
        Text = 'Сегодня хорошая погода, давай пойдём гулять.'
        Sha256 = '217aa94ced2acc1b8eb20b5fec556f73fba83a11e3f5ca2c05c78576d0fd4b0f'
    },
    @{
        File = 'en.wav'
        Voice = 'Microsoft Zira Desktop'
        Text = 'The weather is nice today. Let us go for a walk.'
        Sha256 = 'a26a11d0627e692d01268ef83004d649649b86a845a866c835ff5fd10909b865'
    }
)
$format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(
    16000,
    [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,
    [System.Speech.AudioFormat.AudioChannel]::Mono
)

function New-LadTestWave([string]$Voice, [string]$Text) {
    $pcm = [IO.MemoryStream]::new()
    $speaker = [System.Speech.Synthesis.SpeechSynthesizer]::new()
    try {
        $speaker.SelectVoice($Voice)
        $speaker.Rate = -1
        $speaker.SetOutputToAudioStream($pcm, $format)
        $speaker.Speak($Text)
        $speaker.SetOutputToNull()
        $samples = $pcm.ToArray()
    } finally {
        $speaker.Dispose()
        $pcm.Dispose()
    }

    # Android tests expect exactly 44 bytes of RIFF header and raw little-endian PCM.
    $wave = [IO.MemoryStream]::new()
    $writer = [IO.BinaryWriter]::new($wave)
    try {
        $writer.Write([Text.Encoding]::ASCII.GetBytes('RIFF'))
        $writer.Write([int](36 + $samples.Length))
        $writer.Write([Text.Encoding]::ASCII.GetBytes('WAVEfmt '))
        $writer.Write([int]16)
        $writer.Write([int16]1)
        $writer.Write([int16]1)
        $writer.Write([int]16000)
        $writer.Write([int]32000)
        $writer.Write([int16]2)
        $writer.Write([int16]16)
        $writer.Write([Text.Encoding]::ASCII.GetBytes('data'))
        $writer.Write([int]$samples.Length)
        $writer.Write($samples)
        $writer.Flush()
        return ,$wave.ToArray()
    } finally {
        $writer.Dispose()
        $wave.Dispose()
    }
}

$root = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
$null = [IO.Directory]::CreateDirectory($root)
foreach ($item in $fixtures) {
    $path = Join-Path $root $item.File
    if (Test-Path -LiteralPath $path) {
        if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $item.Sha256) {
            throw "Existing $($item.File) differs. Choose a separate -OutputDirectory."
        }
        Write-Output "$($item.File) already verified"
        continue
    }
    $bytes = New-LadTestWave -Voice $item.Voice -Text $item.Text
    $stream = [IO.MemoryStream]::new($bytes)
    try {
        $hash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash
    } finally {
        $stream.Dispose()
    }
    if ($hash -ne $item.Sha256) {
        throw "$($item.Voice) produced a different recording. Check the installed voice version."
    }
    [IO.File]::WriteAllBytes($path, $bytes)
    Write-Output "$($item.File) $hash"
}
