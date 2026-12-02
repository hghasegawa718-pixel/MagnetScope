param(
 [string]$Java='',
 [string]$AndroidJar='',
 [string]$Root='',
 [string]$Out=''
)
$ErrorActionPreference='Stop'
if (-not $Root) { $Root = $PSScriptRoot }
$Root = (Resolve-Path -LiteralPath $Root).Path
if (-not $Java) {
    $localJdk = Join-Path $Root '..\toolchain\jdk21\jdk-21.0.13.1+2'
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) { $Java = $env:JAVA_HOME }
    elseif (Test-Path -LiteralPath $localJdk) { $Java = (Resolve-Path -LiteralPath $localJdk).Path }
    else { throw 'Pass -Java or set JAVA_HOME to a JDK 21 installation.' }
}
if (-not $AndroidJar) {
    $sdkRoot = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { '' }
    $localJar = Join-Path $Root '..\toolchain\android-sdk\platforms\android-35\android.jar'
    if ($sdkRoot -and (Test-Path -LiteralPath (Join-Path $sdkRoot 'platforms\android-35\android.jar'))) {
        $AndroidJar = Join-Path $sdkRoot 'platforms\android-35\android.jar'
    } elseif (Test-Path -LiteralPath $localJar) {
        $AndroidJar = (Resolve-Path -LiteralPath $localJar).Path
    } else {
        throw 'Pass -AndroidJar or set ANDROID_SDK_ROOT / ANDROID_HOME with platforms/android-35/android.jar.'
    }
}
if (-not $Out) { $Out = Join-Path $Root 'build\testclasses' }
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$env:JAVA_HOME=$Java
$jar=Join-Path $Root 'lib/jsoup-1.18.3.jar'
$jsonjar=Join-Path $Root 'tests/lib/json-20240303.jar'
if (Test-Path -LiteralPath $Out) { Remove-Item -LiteralPath $Out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Out | Out-Null

$runnerSrc = Join-Path $Out 'SuiteBatchRunner.java'
$runnerCode = @'
package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SuiteBatchRunner {
    private static Map<String, String> buildAliasMap() {
        Map<String, String> m = new HashMap<String, String>();
        String[] pairs = {
            "CilibofangSource", "cilibofang",
            "TorrentelaSource", "torrentela",
            "ToorgleSource", "toorgle",
            "JTorrentSource", "jtorrent",
            "MagicMeowSource", "magicmeow",
            "CilisousuoCom", "cilisousuo-com",
            "TorlockSource", "torlock",
            "TorrentDownloadsRss", "torrentdownloads",
            "NewSources", "new-sources",
            "Cilisous", "cilisous",
            "ShizaProjectSource", "shizaproject",
            "CsvSites", "csv-sites-20261125",
            "TorrentGalaxyInfoSource", "torrentgalaxy-info",
            "BtbotSource", "btbot",
            "TorrentZetaSource", "torrentzeta",
            "XbtbtSource", "xbtbt",
            "FilePiratesApiSource", "filepirates-api",
            "MissbtApiSource", "missbt-api",
            "ClttfourSource", "clttfour",
            "ZskyClmclmSource", "zsky-clmclm",
            "MagnetSearchApiSource", "magnetsearch-api",
            "MoleHtmlSource", "mole-html",
            "AniLibertySource", "aniliberty",
            "ZeroMagnetV2Source", "zeromagnet-v2",
            "Clm50Source", "clm50",
            "Clg66Source", "clg66",
            "JacRedSource", "jacred",
            "Zsky52Bt", "52bt",
            "BitcqSource", "bitcq",
            "DhtshareSource", "dhtshare",
            "OciliSource", "ocili",
            "SokittySource", "sokitty",
            "TorrentParadiseSource", "torrentparadise",
            "CilixiazaiSource", "cilixiazai",
            "EclsoSource", "eclso",
            "EztvxBridgeContract", "eztvx",
            "GGBasesSource", "ggbases",
            "MagnetDogSource", "magnetdog",
            "ClgouApiSource", "clgou-api",
            "PirateiroSource", "pirateiro"
        };
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    private static void resetBetweenSuites() {
        try { SourceHealth.clear(); } catch (Throwable ignored) { }
        try { SolverBridge.clearSolvedCache(); } catch (Throwable ignored) { }
        try { SolverBridge.resetBridgeCircuit(); } catch (Throwable ignored) { }
        try { SearchCore.setRequestScope(0, null); } catch (Throwable ignored) { }
        try { SearchCore.setBodyRelay(""); } catch (Throwable ignored) { }
        try { SearchCore.resetReaderState(); } catch (Throwable ignored) { }
        Thread.interrupted();
    }

    private static int countPassLines(String output) {
        int n = 0;
        int start = 0;
        int len = output.length();
        while (start < len) {
            int nl = output.indexOf('\n', start);
            int end = nl < 0 ? len : nl;
            if (end - start >= 5 && output.regionMatches(start, "PASS ", 0, 5)) {
                n++;
            }
            if (nl < 0) break;
            start = nl + 1;
        }
        return n;
    }

    public static void main(String[] args) throws Exception {
        String fixturesRoot = args[0];
        Map<String, String> alias = buildAliasMap();
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        int pass = 0;
        int totalPass = 0;
        List<String> retryIsolated = new ArrayList<String>();

        for (int idx = 1; idx < args.length; idx++) {
            String t = args[idx];
            String base = t.endsWith("Test") ? t.substring(0, t.length() - 4) : t;
            String lower = base.toLowerCase(Locale.ROOT);
            List<String> cands = new ArrayList<String>(3);
            if (alias.containsKey(base)) {
                String aDir = new File(fixturesRoot, alias.get(base)).getPath();
                if (new File(aDir).exists()) cands.add(aDir);
            }
            String lDir = new File(fixturesRoot, lower).getPath();
            if (new File(lDir).exists() && !cands.contains(lDir)) cands.add(lDir);
            if (!cands.contains(fixturesRoot)) cands.add(fixturesRoot);

            boolean ok = false;
            int passLines = 0;
            Class<?> cls = Class.forName("org.magnetscope.app." + t);
            Method mainMethod = cls.getMethod("main", String[].class);
            mainMethod.setAccessible(true);

            for (String cand : cands) {
                resetBetweenSuites();
                ByteArrayOutputStream cap = new ByteArrayOutputStream(4096);
                PrintStream ps = new PrintStream(cap, true, "UTF-8");
                System.setOut(ps);
                System.setErr(ps);
                try {
                    String[] mainArgs = "CoreTest".equals(t) ? new String[]{cand, cand} : new String[]{cand};
                    mainMethod.invoke(null, (Object) mainArgs);
                    ps.flush();
                    String outStr = new String(cap.toByteArray(), StandardCharsets.UTF_8);
                    passLines = countPassLines(outStr);
                    ok = true;
                    break;
                } catch (InvocationTargetException ite) {
                    // Try next fixture path candidate
                } catch (Throwable th) {
                    // Try next fixture path candidate
                } finally {
                    System.setOut(origOut);
                    System.setErr(origErr);
                }
            }
            resetBetweenSuites();
            if (ok) {
                pass++;
                totalPass += passLines;
            } else {
                retryIsolated.add(t);
            }
        }
        origOut.println("INPROC_SUMMARY pass=" + pass + " assertions=" + totalPass);
        for (String r : retryIsolated) {
            origOut.println("RETRY_ISOLATED " + r);
        }
        origOut.flush();
        System.exit(0);
    }
}
'@
[IO.File]::WriteAllText($runnerSrc, $runnerCode, (New-Object System.Text.UTF8Encoding($false)))

$src=Get-ChildItem -LiteralPath (Join-Path $Root 'src') -Recurse -Filter '*.java' | ForEach-Object FullName
$tst=Get-ChildItem -LiteralPath (Join-Path $Root 'tests') -Recurse -Filter '*.java' | ForEach-Object FullName
$argFile = Join-Path $Out 'javac.args'
$classpathArg = ($jsonjar + ';' + $jar + ';' + $AndroidJar).Replace('\','/')
$outArg = $Out.Replace('\','/')
$srcArgs = $src | ForEach-Object { $_.Replace('\','/') }
$tstArgs = $tst | ForEach-Object { $_.Replace('\','/') }
$argLines = @('-encoding','UTF-8','-source','8','-target','8','-classpath',$classpathArg,'-d',$outArg) + $srcArgs + $tstArgs + @($runnerSrc.Replace('\','/'))
[IO.File]::WriteAllLines($argFile, $argLines, (New-Object System.Text.UTF8Encoding($false)))
& "$Java\bin\javac.exe" ("@" + $argFile)
if($LASTEXITCODE -ne 0){throw "javac failed $LASTEXITCODE"}

$ErrorActionPreference='Continue'
$fixtures=Join-Path $Root 'tests/fixtures'
$tests=Get-ChildItem -LiteralPath (Join-Path $Root 'tests') -Filter '*Test.java' | Sort-Object Name | ForEach-Object { $_.BaseName }

$batchOut = & "$Java\bin\java.exe" -cp "$Out;$jsonjar;$jar;$AndroidJar" "org.magnetscope.app.SuiteBatchRunner" $fixtures @tests 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Output $batchOut
    throw "SuiteBatchRunner crashed with exit code $LASTEXITCODE"
}

$pass = 0
$fail = 0
$totalPass = 0
$retries = New-Object System.Collections.Generic.List[string]
foreach ($line in $batchOut) {
    $s = [string]$line
    if ($s -match '^INPROC_SUMMARY pass=(\d+) assertions=(\d+)') {
        $pass = [int]$Matches[1]
        $totalPass = [int]$Matches[2]
    } elseif ($s -match '^RETRY_ISOLATED (\S+)') {
        $retries.Add($Matches[1])
    }
}

$alias=@{
 'CilibofangSource'='cilibofang';'TorrentelaSource'='torrentela';'ToorgleSource'='toorgle';'JTorrentSource'='jtorrent';'MagicMeowSource'='magicmeow';'CilisousuoCom'='cilisousuo-com';'TorlockSource'='torlock';
 'TorrentDownloadsRss'='torrentdownloads';'NewSources'='new-sources';'Cilisous'='cilisous';'ShizaProjectSource'='shizaproject';'CsvSites'='csv-sites-20261125';'TorrentGalaxyInfoSource'='torrentgalaxy-info';'BtbotSource'='btbot';'TorrentZetaSource'='torrentzeta';'XbtbtSource'='xbtbt';'FilePiratesApiSource'='filepirates-api';'MissbtApiSource'='missbt-api';'ClttfourSource'='clttfour';'ZskyClmclmSource'='zsky-clmclm';'MagnetSearchApiSource'='magnetsearch-api';'MoleHtmlSource'='mole-html';'AniLibertySource'='aniliberty';'ZeroMagnetV2Source'='zeromagnet-v2';'Clm50Source'='clm50';'Clg66Source'='clg66';'JacRedSource'='jacred';'Zsky52Bt'='52bt';'BitcqSource'='bitcq';'DhtshareSource'='dhtshare';'OciliSource'='ocili';'SokittySource'='sokitty';'TorrentParadiseSource'='torrentparadise';'CilixiazaiSource'='cilixiazai';'EclsoSource'='eclso';'EztvxBridgeContract'='eztvx';'GGBasesSource'='ggbases';'MagnetDogSource'='magnetdog';'ClgouApiSource'='clgou-api';'PirateiroSource'='pirateiro'
}

foreach($t in $retries){
  $base=$t -replace 'Test$',''
  $lower=$base.ToLowerInvariant()
  $cand=New-Object System.Collections.Generic.List[string]
  if($alias.ContainsKey($base)){$cand.Add((Join-Path $fixtures $alias[$base]))}
  $lowerDir = Join-Path $fixtures $lower
  if((Test-Path -LiteralPath $lowerDir) -and (-not $cand.Contains($lowerDir))){$cand.Add($lowerDir)}
  if(-not $cand.Contains($fixtures)){$cand.Add($fixtures)}
  $ok=$false;$best=$null;$passLines=0
  foreach($arg in $cand){
    if(-not (Test-Path -LiteralPath $arg)){continue}
    if($t -eq 'CoreTest'){
      $o=& "$Java\bin\java.exe" -cp "$Out;$jsonjar;$jar;$AndroidJar" "org.magnetscope.app.$t" $arg $arg 2>&1
    }else{
      $o=& "$Java\bin\java.exe" -cp "$Out;$jsonjar;$jar;$AndroidJar" "org.magnetscope.app.$t" $arg 2>&1
    }
    $n=($o | Where-Object {$_ -match '^PASS '}).Count
    if($LASTEXITCODE -eq 0){$ok=$true;$best=$o;$passLines=$n;break}
    if(($null -eq $best) -or ($n -gt $passLines)){$best=$o;$passLines=$n}
  }
  if($ok){$pass++;$totalPass+=$passLines}
  else{$fail++;Write-Output "FAIL $t";if($best){$best|Select-Object -Last 15}}
}
$sw.Stop()
Write-Output ("TESTS total=$($tests.Count) classes_pass=$pass classes_fail=$fail pass_assertions=$totalPass elapsed_s=$([math]::Round($sw.Elapsed.TotalSeconds, 2))")
if($fail -gt 0){exit 1}
