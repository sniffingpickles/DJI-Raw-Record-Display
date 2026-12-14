# JDK 17 is sufficient. These checks never contact a phone or camera.
$ErrorActionPreference = 'Stop'
$out = Join-Path $PSScriptRoot 'build\tests'
New-Item -ItemType Directory -Force -Path $out | Out-Null
$files = 'src\Wire.java','src\Options.java','src\LoopFiles.java','src\Slices.java','src\ClipIndex.java','test\Checks.java' |
    ForEach-Object { Join-Path $PSScriptRoot $_ }
& javac.exe -encoding UTF-8 -d $out @files
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed' }
& java.exe -cp $out dev.oa4.loop.Checks
if ($LASTEXITCODE -ne 0) { throw 'Regression tests failed' }
