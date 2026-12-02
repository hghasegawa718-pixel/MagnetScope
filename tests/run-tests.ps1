param([Parameter(Mandatory=$true)][string]$JavaHome)
$ErrorActionPreference = 'Stop'
$app = Split-Path -Parent $PSScriptRoot
$classes = Join-Path $PSScriptRoot 'build/classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$deps = "$app/lib/jsoup-1.18.3.jar;$PSScriptRoot/lib/json-20240303.jar"
$sources = @('SearchCore','SearchRanking','ArchiveSource','KnabenSource','RotationSource','RutorSource','BtGoogleSource','CiLiGeGeSource','FanhaolouSource','YihuagongSource','TorrentKittySource','TorrentsCsvSource','PublicDomainTorrentsSource','BitsearchApiSource','TspApiSource','BtsowSource','DmhySource','AniSourceSource','BitcqSource','IJavTorrentSource','PirateBaySource','TheRarbgSource','LinuxTrackerSource','TorrentGalaxySource','LimeTorrentsSource','BtmuluSource','DhtSoSource','ZskyIndexSource','CiligegeMirrorSource','BlackHoleBayApiSource','TorrentZoneApiSource','TorrentInfoSource','PeerZoneSource','BtSearchLoveSource','Kd705Source','SsbcSource','CiliFamilySource','ThatCdnSource','RarbgGoSource','FindMagnetSource','NaiziSource','CisouxSource','BulkHtmlSource','VerifiedSweepSource','MissbtSource','TorrentQuestSource','FilePiratesSource','CsvSiteRegistry','FileMoodSource','YtsSource','SubsPleaseSource','EztvxSource','Bt4gSource','OneThreeThreeSevenXSource','UindexSource','SolverBridge','TorlockSource','TorrentDownloadsRssSource','SolidTorrentsSource','SnowflSource','ExtToSource','AnimeToshoSource','AnibtSource','PornXLabSource','BangumiMoeSource','TorrentDownloadSource','CilibofangSource','TokyoToshokanSource','CilisousuoComSource','JsonSearchApiSource','SukebeiSource','BitlordSearchSource','Torrent9Source','U3C3Source','ProjectJavSource','TorrentProject2Source','MagnetDownloadSource','MagnetCatSource','ZeroMagnetSource','ExtraTorrentSource','KickassSource','KickassMirrorSource','AniRenaSource','SexyPicsSource','FitGirlSource','NekoBtSource','AnirawsSource','ZamundaSource') | ForEach-Object { "$app/src/org/magnetscope/app/$_.java" }
$testNames = @('CoreTest','KnabenTest','RotationTest','NewSourcesTest','CiLiGeGeTest','FanhaolouTest','YihuagongTest','TorrentKittyTest','KickassMirrorSourceTest','SearchRankingTest','TorrentsCsvTest','PublicDomainTorrentsTest','BitsearchApiTest','TspApiTest','BtsowSourceTest','DmhySourceTest','AniSourceSourceTest','BitcqSourceTest','IJavTorrentTest','PirateBayTest','TheRarbgTest','LinuxTrackerTest','TorrentGalaxyTest','LimeTorrentsTest','CsvSitesTest','CsvRegistryTest','FileMoodTest','YtsSourceTest','SubsPleaseTest','EztvxSourceTest','Bt4gSourceTest','OneThreeThreeSevenXSourceTest','UindexSourceTest','SolverBridgeTest','TorlockSourceTest','TorrentDownloadsRssTest','SolidTorrentsTest','SnowflTest','ExtToTest','AnimeToshoTest','AnibtTest','PornXLabTest','BangumiMoeTest','TorrentDownloadSourceTest','CilibofangSourceTest','JsonSearchApiTest','SukebeiSourceTest','BitlordSearchSourceTest','Torrent9Test')
$sources += @('ParallelFetch','AcademicTorrentsSource','SearchPages','CilisousSource') | ForEach-Object { "$app/src/org/magnetscope/app/$_.java" }
$testNames += @('AcademicTorrentsTest','SearchPagesTest','CilisousTest','CilisousuoComTest','U3C3SourceTest','ProjectJavSourceTest','TorrentProject2SourceTest','MagnetDownloadSourceTest','MagnetCatSourceTest','ZeroMagnetSourceTest','PublicMirrorSourcesTest','AniRenaSourceTest','SexyPicsSourceTest','FitGirlSourceTest','PublicApiCandidatesTest','RutorReaderTest')
$tests = $testNames | ForEach-Object { "$PSScriptRoot/$_.java" }
& "$JavaHome/bin/javac.exe" -encoding UTF-8 -cp $deps -d $classes @sources @tests
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed' }
$fixtures = Join-Path $PSScriptRoot 'fixtures'
foreach ($test in $testNames) {
$testFixtures = if ($test -eq 'NewSourcesTest') { Join-Path $fixtures 'new-sources' } elseif ($test -eq 'CiLiGeGeTest') { Join-Path $fixtures 'ciligege' } elseif ($test -eq 'FanhaolouTest') { Join-Path $fixtures 'fanhaolou' } elseif ($test -eq 'YihuagongTest') { Join-Path $fixtures 'yihuagong' } elseif ($test -eq 'TheRarbgTest') { Join-Path $fixtures 'therarbg' } elseif ($test -eq 'TorlockSourceTest') { Join-Path $fixtures 'torlock' } elseif ($test -eq 'TorrentDownloadsRssTest') { Join-Path $fixtures 'torrentdownloads' } elseif ($test -eq 'CilisousuoComTest') { Join-Path $fixtures 'cilisousuo-com' } elseif ($test -eq 'Torrent9Test') { Join-Path $fixtures 'torrent9' } elseif ($test -eq 'CilibofangSourceTest') { Join-Path $fixtures 'cilibofang' }  else { $fixtures }
    & "$JavaHome/bin/java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' -cp "$classes;$deps" "org.magnetscope.app.$test" $testFixtures $testFixtures
    if ($LASTEXITCODE -ne 0) { throw "$test failed" }
}


















