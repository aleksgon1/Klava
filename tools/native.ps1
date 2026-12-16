param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Work = (Join-Path $env:TEMP "lad-native"),
    [ValidateSet("arm64-v8a","x86_64")][string]$Abi = "arm64-v8a",
    [ValidateRange(1,16)][int]$Jobs = 6,
    [switch]$Fetch
)
$ErrorActionPreference = 'Stop'
if (!$Sdk) {throw 'Set -Sdk or ANDROID_HOME first'}
$ndk = Join-Path $Sdk 'ndk/28.2.13676358'
$bin = Join-Path $Sdk 'cmake/3.22.1/bin'
$llvm = Join-Path $ndk 'toolchains/llvm/prebuilt/windows-x86_64/bin'
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root 'app/src/main/cpp'
$dest = Join-Path $root "app/src/main/jniLibs/$Abi"
$work = [IO.Path]::GetFullPath($Work)
$null = New-Item -ItemType Directory -Force -Path $dest, $work, "$root/vendor"
$engines = @(
    @{
        name = 'whisper'; tag = 'v1.7.6'; folder = 'whisper.cpp-1.7.6'
        sha = '166140e9a6d8a36f787a2bd77f8f44dd64874f12dd8359ff7c1f4f9acb86202e'
    },
    @{
        name = 'llama'; tag = 'b5984'; folder = 'llama.cpp-b5984'
        sha = 'd89250f36acf11a0072b2ec9a6331a2a06980f81a266d9828556ea15873377c3'
    }
)
foreach($spec in $engines) {
    $name = $spec.name
    $tag = $spec.tag
    $folder = $spec.folder
    $archive = "$root/vendor/$name-$tag.tar.gz"
    $url = "https://codeload.github.com/ggml-org/$name.cpp/tar.gz/refs/tags/$tag"
    if ($Fetch -and !(Test-Path -LiteralPath $archive)) {
        & curl.exe -fLsS --retry 3 $url -o $archive
        if ($LASTEXITCODE) {throw "Download failed at $url"}
    }
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $spec.sha) {
        throw "Wrong SHA-256 for $archive"
    }
    & tar.exe -xzf $archive -C $work "$folder/CMakeLists.txt" "$folder/LICENSE" "$folder/cmake" "$folder/ggml" "$folder/include" "$folder/src" "$folder/README.md"
    if ($LASTEXITCODE) {throw "Cannot extract $archive"}
    $build = "$work/$name-$Abi"
    $config = @(
        '-S', $src, '-B', $build, '-G', 'Ninja',
        "-DCMAKE_MAKE_PROGRAM=$bin/ninja.exe",
        "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake",
        "-DANDROID_ABI=$Abi", '-DANDROID_PLATFORM=android-31', '-DANDROID_STL=c++_static',
        '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON', '-DCMAKE_BUILD_TYPE=Release',
        "-DENGINE=$name", "-DENGINE_SOURCE=$work/$folder"
    )
    & "$bin/cmake.exe" @config
    if ($LASTEXITCODE) {throw "CMake configuration failed for $name"}
    & "$bin/cmake.exe" --build $build --target "lad_$name" --parallel $Jobs
    if ($LASTEXITCODE) {throw "Compile failed for $name"}
    $lib = "liblad_$name.so"
    & "$llvm/llvm-strip.exe" --strip-unneeded "$build/$lib" -o "$build/small-$lib"
    if ($LASTEXITCODE) {throw "Strip failed for $name"}
    $headers = & "$llvm/llvm-readelf.exe" -lW "$build/small-$lib" | Select-String '^\s*LOAD\s'
    if ($LASTEXITCODE -or !$headers -or ($headers | Where-Object {$_ -notmatch '0x4000\s*$'})) {
        throw "Bad ELF alignment for $name"
    }
    $exports = & "$llvm/llvm-nm.exe" --dynamic --defined-only "$build/small-$lib"
    foreach ($action in @('Run','Cancel','Free')) {
        $symbol = 'Java_ru_lad_ime_Native_' + $name[0] + $action
        if (!($exports -match $symbol)) {throw "Missing symbol $symbol"}
    }
    Copy-Item -LiteralPath "$build/small-$lib" -Destination "$dest/$lib" -Force
    $hash = (Get-FileHash -LiteralPath "$dest/$lib" -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Output "$hash  $lib"
}
