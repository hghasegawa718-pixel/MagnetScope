param([Parameter(Mandatory=$true)][string]$JavaHome)
$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskBuild = Join-Path $PSScriptRoot 'build/new-sources'
New-Item -ItemType Directory -Force $taskBuild | Out-Null
$taskJar = Join-Path $taskRoot 'lib/jsoup-1.18.3.jar'
$taskSource = Join-Path $taskRoot 'src/org/magnetscope/app'
& (Join-Path $JavaHome 'bin/javac.exe') -encoding UTF-8 -cp $taskJar -d $taskBuild (Join-Path $taskSource 'SearchCore.java') (Join-Path $taskSource 'BtGoogleSource.java') (Join-Path $taskSource 'RutorSource.java') (Join-Path $PSScriptRoot 'NewSourcesTest.java')
if ($LASTEXITCODE -ne 0) { throw 'New-source test compilation failed' }
& (Join-Path $JavaHome 'bin/java.exe') -cp "$taskBuild;$taskJar" org.magnetscope.app.NewSourcesTest (Join-Path $PSScriptRoot 'fixtures/new-sources')
if ($LASTEXITCODE -ne 0) { throw 'New-source tests failed' }
