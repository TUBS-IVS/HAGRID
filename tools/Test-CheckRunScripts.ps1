$ErrorActionPreference = 'Stop'
$check = Join-Path $PSScriptRoot 'check-run-scripts.ps1'
$fails = 0
function Assert($cond, $msg) { if ($cond) { Write-Host "  ok   $msg" } else { Write-Host "  FAIL $msg"; $script:fails++ } }
function Write-Script($path, $text) { [IO.File]::WriteAllText($path, $text, [Text.UTF8Encoding]::new($false)) }

$tmp = Join-Path $env:TEMP ("crs-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force "$tmp\hagrid\simulation\target", "$tmp\hagrid\simulation\input", "$tmp\external", "$tmp\runs\lausitz" | Out-Null
# Repo-Wurzel: pom.xml + external\ (Tiefenpruefung); die Wurzel-POM nennt das Modul, das Modul seine artifactId
Set-Content "$tmp\pom.xml" '<project><modules><module>hagrid/simulation</module></modules></project>'
Set-Content "$tmp\hagrid\simulation\pom.xml" '<project><artifactId>hagrid</artifactId></project>'
Set-Content "$tmp\hagrid\simulation\input\README.md" 'marker'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$runner = 'hagrid/core/simulation/HAGRIDSimulationRunner.class'
function New-Jar($path, $entries, $mainClass) {
    $zip = [IO.Compression.ZipFile]::Open($path, 'Create')
    if ($mainClass) {
        $m = $zip.CreateEntry('META-INF/MANIFEST.MF')
        $w = New-Object IO.StreamWriter($m.Open())
        $w.Write("Manifest-Version: 1.0`r`nMain-Class: $mainClass`r`n`r`n"); $w.Dispose()
    }
    foreach ($e in $entries) { $zip.CreateEntry($e).Open().Dispose() }
    $zip.Dispose()
}
New-Jar "$tmp\hagrid\simulation\target\hagrid-1.0-SNAPSHOT.jar" @($runner) $null
New-Jar "$tmp\hagrid\simulation\target\ok.jar"                  @($runner) 'hagrid.core.simulation.HAGRIDSimulationRunner'
New-Jar "$tmp\hagrid\simulation\target\badmanifest.jar"         @($runner) 'hagrid.core.simulation.NichtImJar'

$good = "@echo off`r`ncd /d `"%~dp0..\..\hagrid\simulation`"`r`nset `"JAR=target\hagrid-1.0-SNAPSHOT.jar`"`r`njava -Dhagrid.pipeline.root=. -cp `"%JAR%`" hagrid.core.simulation.HAGRIDSimulationRunner concept=x`r`n"
$bad  = $good -replace 'hagrid\.core\.simulation\.HAGRIDSimulationRunner', 'hagrid.HAGRIDSimulationRunner'
Write-Script "$tmp\runs\lausitz\good.bat" $good

Write-Host 'Fall 1: korrektes Skript'
& $check -RepoRoot $tmp -Scripts "$tmp\runs"; Assert ($LASTEXITCODE -eq 0) 'Exit 0 bei korrektem Skript'

Write-Host 'Fall 2: alte Main-Klasse'
Write-Script "$tmp\runs\lausitz\bad.bat" $bad
& $check -RepoRoot $tmp -Scripts "$tmp\runs"; Assert ($LASTEXITCODE -ne 0) 'Exit 1 bei Klasse, die nicht im Jar liegt'
Remove-Item "$tmp\runs\lausitz\bad.bat"

Write-Host 'Fall 3: mvn -pl auf ein Modul ohne pom.xml (kein alter String im Skript)'
Write-Script "$tmp\runs\lausitz\pl.bat" "@echo off`r`ncd /d `"%~dp0..\..`"`r`nmvn -pl nosuchmodule exec:java -Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match 'nosuchmodule')) 'Exit 1 nur wegen -pl auf fehlendes Modul'
Remove-Item "$tmp\runs\lausitz\pl.bat"

Write-Host 'Fall 4: Wrapper ruft nach dem cd ins Modul ein Geschwisterskript'
Write-Script "$tmp\runs\lausitz\wrap.bat" "@echo off`r`ncd /d `"%~dp0..\..\hagrid\simulation`"`r`ncall run_missing_chain.bat`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match 'run_missing_chain')) 'Exit 1 bei unauffindbarer Skriptreferenz'
Remove-Item "$tmp\runs\lausitz\wrap.bat"

Write-Host 'Fall 5: -jar mit Manifest'
Write-Script "$tmp\runs\lausitz\jarok.bat" "@echo off`r`ncd /d `"%~dp0..\..\hagrid\simulation`"`r`nset `"JAR=target\ok.jar`"`r`njava -Dhagrid.pipeline.root=. -jar `"%JAR%`" concept=x`r`n"
& $check -RepoRoot $tmp -Scripts "$tmp\runs"; Assert ($LASTEXITCODE -eq 0) 'Exit 0, wenn die Manifest-Main-Class im Jar liegt'
Remove-Item "$tmp\runs\lausitz\jarok.bat"

Write-Host 'Fall 6: -jar, aber die Manifest-Main-Class liegt nicht im Jar'
Write-Script "$tmp\runs\lausitz\jarbad.bat" "@echo off`r`ncd /d `"%~dp0..\..\hagrid\simulation`"`r`nset `"JAR=target\badmanifest.jar`"`r`njava -Dhagrid.pipeline.root=. -jar `"%JAR%`" concept=x`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match 'NichtImJar')) 'Exit 1, wenn die Manifest-Main-Class fehlt'
Remove-Item "$tmp\runs\lausitz\jarbad.bat"

# Der Chainer bekommt das Step-B-Batch nur als Argumentwert: kein "call", kein "-File".
# Genau diese Stelle war in run_chain_v2dev.bat monatelang blind.
Write-Host 'Fall 7: fehlendes Batch in Argumentposition (-StepBBat <name>.bat)'
Write-Script "$tmp\runs\lausitz\argref.ps1" "cmd.exe /c chain -StepBBat `"run_missing.bat`"`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match 'run_missing\.bat')) 'Exit 1 bei Skriptreferenz in Argumentposition'
Remove-Item "$tmp\runs\lausitz\argref.ps1"

# Diskriminierend: gleicher Inhalt, zwei Dateinamen - nur der allowlistete ist kein Befund.
Write-Host 'Fall 8: alter String als DATEN in einem tools-Skript (Allowlist)'
New-Item -ItemType Directory -Force "$tmp\tools" | Out-Null
$asData = "`$old = 'parcel-demand-2-matsim-pipeline\hagrid-input'`r`n"
Write-Script "$tmp\tools\migrate-input-layout.ps1" $asData
Write-Script "$tmp\tools\other-tool.ps1" $asData
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs", "$tmp\tools"
$txt = $out -join "`n"
Assert (($LASTEXITCODE -ne 0) -and ($txt -match 'other-tool\.ps1') -and ($txt -notmatch 'migrate-input-layout')) `
       'Allowlist deckt nur den genannten Dateinamen: other-tool.ps1 ist ein Befund, migrate-input-layout.ps1 nicht'

Write-Host 'Fall 9: -pl :hagrid (artifactId-Selektor) ist gueltig'
Write-Script "$tmp\runs\lausitz\plid.bat" "@echo off`r`ncd /d `"%~dp0..\..`"`r`nmvn -pl :hagrid exec:java -Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner`r`n"
& $check -RepoRoot $tmp -Scripts "$tmp\runs"; Assert ($LASTEXITCODE -eq 0) 'Exit 0 bei -pl :hagrid'
Remove-Item "$tmp\runs\lausitz\plid.bat"

# Diskriminierend zu Fall 9: der alte -pl-Regex matchte ':hagrid' gar nicht, Fall 9 waere
# also auch ohne den artifactId-Zweig gruen gewesen. Erst ein Selektor, der aufgeloest
# werden MUSS und dabei scheitert, prueft den Aufloeser.
Write-Host 'Fall 10: -pl :nosuchartifact (artifactId ohne Modul) ist ein Befund'
Write-Script "$tmp\runs\lausitz\plbad.bat" "@echo off`r`ncd /d `"%~dp0..\..`"`r`nmvn -pl :nosuchartifact exec:java -Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match "kein Modul mit artifactId 'nosuchartifact'")) 'Exit 1 bei -pl :nosuchartifact'
Remove-Item "$tmp\runs\lausitz\plbad.bat"

Write-Host 'Fall 11: alter Modulpfad (cd ..\..\hagrid ohne \simulation) ist ein Befund'
Write-Script "$tmp\runs\lausitz\oldcd.bat" "@echo off`r`ncd /d `"%~dp0..\..\hagrid`"`r`nset `"JAR=target\hagrid-1.0-SNAPSHOT.jar`"`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match 'alter String')) 'Exit 1 mit alter-String-Befund'
Remove-Item "$tmp\runs\lausitz\oldcd.bat"

Write-Host 'Fall 12: alter Selektor -pl hagrid ist ein Befund'
Write-Script "$tmp\runs\lausitz\plold.bat" "@echo off`r`ncd /d `"%~dp0..\..`"`r`nmvn -pl hagrid exec:java -Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match '-pl')) 'Exit 1 bei -pl hagrid'
Remove-Item "$tmp\runs\lausitz\plold.bat"

Write-Host 'Fall 13: alter Selektor in PowerShell-Array-Form ''-pl'', ''hagrid'' ist ein alter String'
# Diskriminierend: die Fixture hat hagrid\pom.xml, die pom-Regel schweigt also - nur die alte-String-Regel kann melden.
New-Item -ItemType Directory -Force "$tmp\hagrid" | Out-Null
Set-Content "$tmp\hagrid\pom.xml" '<project><artifactId>old</artifactId></project>' -Encoding ascii
Write-Script "$tmp\runs\lausitz\plarr.ps1" "Set-Location `"`$PSScriptRoot\..\..`"`r`n& mvn @('-pl', 'hagrid', 'exec:java', '-Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner')`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match "alter String '-pl")) 'Exit 1 mit alter-String-Befund fuer Array-Form'
Remove-Item "$tmp\runs\lausitz\plarr.ps1"; Remove-Item "$tmp\hagrid\pom.xml"

Write-Host 'Fall 14: alter Modul-Unterordner (hagrid\target statt hagrid\simulation\target) ist ein Befund'
# Diskriminierend: kein Anfuehrungszeichen hinter hagrid (die Endet-auf-hagrid-Regel schweigt), kein -pl,
# kein cd ins Modul - nur die Regel hagrid[\/](?!simulation|...) kann melden. Bis 2026-09-28 blieb der
# Selbsttest gruen, wenn man genau diese Regel aus check-run-scripts.ps1 entfernte.
Write-Script "$tmp\runs\lausitz\oldsub.bat" "@echo off`r`necho log goes to ..\..\hagrid\target\run.log`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs"
Assert (($LASTEXITCODE -ne 0) -and (($out -join "`n") -match "alter String '\(\?-i\)hagrid\[")) 'Exit 1 mit Befund der Unterordner-Regel'
Remove-Item "$tmp\runs\lausitz\oldsub.bat"

Write-Host 'Fall 15: Allowlist gilt je Muster - erlaubte Datei mit einem zweiten, nicht erlaubten alten Muster'
# Diskriminierend: migrate-module-layout.ps1 darf nur das Unterordner-Muster (hagrid\<x>) als Daten
# fuehren. Enthaelt sie zusaetzlich hagrid-input, ist genau das ein Befund; das erlaubte Muster
# bleibt still. Mit der Allowlist je Datei (bis 2026-11-25) war die ganze Datei ausgenommen.
Remove-Item "$tmp\tools\*" -Force
Write-Script "$tmp\tools\migrate-module-layout.ps1" "`$old = '..\hagrid\target'`r`n`$leak = 'hagrid-input'`r`n"
$out = & $check -RepoRoot $tmp -Scripts "$tmp\runs", "$tmp\tools"
$txt = $out -join "`n"
Assert (($LASTEXITCODE -ne 0) -and ($txt -match "migrate-module-layout\.ps1 : alter String 'hagrid-input'") -and ($txt -notmatch 'hagrid\[')) `
       'erlaubte Datei mit nicht erlaubtem Muster: nur hagrid-input wird gemeldet, das erlaubte Unterordner-Muster nicht'
Remove-Item -Recurse -Force $tmp
if ($fails -gt 0) { exit 1 } else { Write-Host 'alle Pruefungen bestanden'; exit 0 }
