#Requires -Version 7.4
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

$root = Split-Path -Parent $PSScriptRoot
$work = [IO.Directory]::CreateTempSubdirectory('listenmeplay-tests-').FullName
$classes = Join-Path $work 'classes'
$libraries = Join-Path $work 'lib'
$appSource = Join-Path $root 'app/src/main/java/com/listenmeplay/piano'

$sources = @(
    'Analysis.java', 'ChatGptApi.java', 'ChatGptOAuth.java', 'CoachClient.java',
    'Lesson.java', 'MidiParser.java', 'Phrase.java'
) | ForEach-Object { Join-Path $appSource $_ }
$sources += (Join-Path $root 'relay/CoachRelay.java')
$sources += (Join-Path $PSScriptRoot 'PracticeTest.java'), (Join-Path $PSScriptRoot 'ChatGptPlanTest.java')

try {
    New-Item -ItemType Directory -Path $classes | Out-Null
    mvn --batch-mode --no-transfer-progress -f (Join-Path $PSScriptRoot 'pom.xml') `
        dependency:copy-dependencies "-DoutputDirectory=$libraries"
    $dependencyClasspath = Join-Path $libraries '*'
    javac --release 17 -encoding UTF-8 -cp $dependencyClasspath -d $classes @sources
    $classpath = $classes, $dependencyClasspath -join [IO.Path]::PathSeparator
    java -ea -cp $classpath com.listenmeplay.piano.PracticeTest
    java -ea -cp $classpath com.listenmeplay.piano.ChatGptPlanTest
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
