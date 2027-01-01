# Windows PowerShell 5.1 or PowerShell 7 on Windows. Uses installed desktop voices only.
# For the optional emulator test, run from the repository root:
#   pwsh -File tools/test_audio.ps1 -Repairs
#   .\gradlew.bat -PpcTest :app:assembleDebug :app:assembleDebugAndroidTest
# After installing both debug APKs and Qwen on an emulator with LadIme selected,
# run UiSmokeTest with the instrument argument -e ladRepairsProbe true.
param(
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../app/src/androidTest/assets'),
    [switch]$Repairs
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
if ($Repairs) {
    $fixtures += @(
        @{
            File = 'commands.wav'
            Voice = 'Microsoft Irina Desktop'
            Text = 'Встреча во вторник. Замени вторник на среду.'
            Rate = 0
            Sha256 = '67527812cf35bcf6d398f11fc6cfc4344bca4c8603e4d1e708ee913894bc59d4'
        },
        @{
            File = 'repairs.wav'
            Voice = 'Microsoft Irina Desktop'
            Text = 'Встретимся во вторник, ой в среду.'
            Rate = 0
            Sha256 = '8a06e2b40cc0e114a912494e6fe2a7a457837557261ea0123eb2d064a9a2e093'
        },
        @{
            File = 'repairs2.wav'
            Voice = 'Microsoft Irina Desktop'
            Text = 'Встретимся во вторник, ой, в среду, в три, нет, в четыре часа дня.'
            Rate = 1
            Sha256 = '56b4a7b799bcb85c89b84328a696bf1cc0e576241471904ebbb138793ee21736'
        }
    )
}
$format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(
    16000,
    [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,
    [System.Speech.AudioFormat.AudioChannel]::Mono
)

function New-LadTestWave([string]$Voice, [string]$Text, [int]$Rate = -1, [int]$TrimBytes = 0) {
    $pcm = [IO.MemoryStream]::new()
    $speaker = [System.Speech.Synthesis.SpeechSynthesizer]::new()
    try {
        $speaker.SelectVoice($Voice)
        $speaker.Rate = $Rate
        $speaker.SetOutputToAudioStream($pcm, $format)
        $speaker.Speak($Text)
        $speaker.SetOutputToNull()
        $samples = $pcm.ToArray()
    } finally {
        $speaker.Dispose()
        $pcm.Dispose()
    }

    # Keep the final silence shorter than the VAD threshold so Done flushes the phrase.
    if ($TrimBytes) {
        $keep = $samples.Length - $TrimBytes
        if ($keep -le 0 -or $keep % 2) { throw 'Unexpected PCM length' }
        for ($i = $keep; $i -lt $samples.Length; $i++) {
            if ($samples[$i] -ne 0) { throw 'Expected silent tail' }
        }
        $short = [byte[]]::new($keep)
        [Buffer]::BlockCopy($samples, 0, $short, 0, $keep)
        $samples = $short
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
    $options = @{}
    if ($item.ContainsKey('Rate')) { $options = @{ Rate = $item.Rate; TrimBytes = 11520 } }
    $bytes = New-LadTestWave -Voice $item.Voice -Text $item.Text @options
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
