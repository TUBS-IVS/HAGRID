# HAGRID Routing und Parallelisierung – Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Work in a single session unless the user authorizes delegation.

**Goal** – Ein gemessener Ausführungsweg für die parallele Tourenplanung mit jsprit 1.8. Jeder weitere Eingriff muss bei gleicher Nachfrage und Sucharbeit einzeln überprüfbar sein.

**Architecture** – Der bestehende `Router` koordiniert die Gruppen und das Laden und Schreiben der Touren. Ein begrenzter Pool bearbeitet unabhängige Carrier. Pro Carrier bleiben jsprit-Suchzustand und Zufallsgenerator lokal. Step B bekommt erst nach einem eigenen Vergleich denselben Mechanismus mit eigenem Lebenszyklus und eigenen zeitabhängigen Kosten.

**Tech Stack** – Java 21, jsprit 1.8, MATSim Freight 2025.0, JUnit 5 und Python zur Auswertung.

**Spec** – [Entscheidungsregeln](#entscheidungsregeln), [Hannover-Referenz](2026-12-23-hagrid-network-results.md), [Logistikkonzepte](2026-12-23-hagrid-cargobike-microhubs.md) und [Szenariodatei](2026-12-23-hagrid-scenario.example.json).

## Entscheidungsregeln

- Korrektheit vor Geschwindigkeit. Nur vollständige Läufe mit gleichen Jobs, Suchparametern und identischen ausgewählten Plänen einschließlich Scores, Fahrzeugen, Servicefolge, Links und Zeiten kommen infrage. Einen abweichenden Carrier zuerst einzeln reproduzieren. Vor Klärung scheidet die Variante aus.
- Pro Vergleich genau einen Faktor ändern. Ohne Tourencache, mit gleichem vorbereiteten Netz, Kostenmodell, Seed, JVM-Limit, Logging und denselben Eingangsdaten arbeiten. Die JVM pro Durchlauf neu starten. Varianten nacheinander messen. Status, Prozesszeit, Laufzeit, Spitze des Windows-Arbeitssatzes in MiB und GC-Protokoll getrennt aufzeichnen.
- Den schnellsten stabilen Weg anhand der Laufzeit vom Start bis zum fertigen Ergebnis wählen. Bei überlappender Streuung der Finalisten Speicherbedarf, wiederverwendbare Worker und Einfachheit berücksichtigen. Keine Beschleunigung aus einem Einzelwert ableiten. Bei einem erheblichen Zielkonflikt zwischen RAM und Zeit vor dem Wechsel entscheiden lassen.
- Den Serienlauf als Kontrollmessung führen. Nur eine produktive Pool-Implementierung behalten. Frühere Namen dürfen als Eingabewerte auf denselben Mechanismus verweisen. Die Zahl der Worker bleibt getrennt einstellbar.
- Keine zusätzliche Parallelisierung innerhalb von jsprit. Netzwerkzustand, Depots, Fahrzeuge, Zeitfenster, U-Turn-Kosten, `REGRET_INSERTION`, `FAST_REGRET=false` und Abbruchkriterium bleiben konstant. Bei einem Speicherabbruch den letzten vollständigen Stand dokumentieren.
- Keine Änderung am externen MATSim-Checkout oder an laufenden Szenarien. Änderungen getrennt prüfen und committen. Veröffentlichung auf `master` separat behandeln.

## Review Focus

1. Unterschiedliche Suchbudgets können wie ein Zeitgewinn aussehen. Alle Aufrufvarianten müssen im Test tatsächlich acht Iterationen ausführen.
2. Ein fehlgeschlagener Carrier darf keinen vollständigen Plan vortäuschen und keine Worker nach der Rückkehr weiterarbeiten lassen.
3. Ein Lauf mit weniger Jobs als Threads oder ausschließlich Cachetreffern muss ohne unnötige Worker enden.
4. Eine White-Label-Übergabe muss die getrennten Kosten und die Reihenfolge Vorabend, Morgen und Zustellung behalten.
5. Ein geändertes Zeitprofil in der nächsten MATSim-Iteration muss neue Wege liefern, auch beim Wiederverwenden der Threads.

## Messfall und Prüfbefehle

Ausgangsstand `6469776` im jsprit-1.8-Worktree. Alle Java-Pfade ab `hagrid/simulation/src/main/java/hagrid`, Testpfade ab `hagrid/simulation/src/test/java/hagrid`. [Referenz E](2026-12-23-hagrid-network-results.md) vom 23.12.2026 mit `BASECASE_13052025_NETAB`, 10 km Straßenpuffer, 137.289 Links, 160_l, Amazon +1 h, White Label aus, ohne Tourencache. Bei 8 Workern, 8 Iterationen, Seed 42 und 12 GiB maximalem Heap dauerten die 390 Zustell- und 49 Versorgungs-Carrier einschließlich der übrigen Step-A-Arbeit 993,65 s. Spitzenwert 5.150,1 MiB. Erwartet werden 1.556 + 130 Touren und 201.725 Pakete. Die 14.209 modellierten Fehlzustellungen sind keine unzugewiesenen Jobs.

Die regionale Zustellung belegte im Mittel 7,83 von 8 Workerplätzen. Das entspricht rund 97,8 % Belegung, ohne Aussage über CPU-Auslastung. Bei konstantem Arbeitsaufwand ergibt sich durch gleichmäßigere Verteilung rechnerisch höchstens rund 20 s Spielraum in diesem Abschnitt. Zusätzliche Threads und weniger Wegsuchen sind eigene Versuche.

Die folgenden Befehle gelten ab dem Worktree-Stamm. Die lokale Messung verwendet JDK 21, den vorhandenen Maven-Testklassenpfad und den JUnit-Launcher. Mit Maven lassen sich die Tests so wiederholen.

```powershell
$maven = "$HOME/.m2/wrapper/dists/apache-maven-3.9.8/af622e91/bin/mvn.cmd"
if (-not (Test-Path $maven)) { $maven = "mvn.cmd" }
function Test-HagridRouting([string]$Tests) {
    & $maven -B -ntp -pl hagrid/simulation -am "-Dtest=$Tests" "-Dsurefire.failIfNoSpecifiedTests=false" test
    if ($LASTEXITCODE -ne 0) { throw "Routing tests failed" }
    foreach ($name in $Tests.Split(',')) {
        $report = Get-ChildItem hagrid/simulation/target/surefire-reports -Filter "TEST-*.$name.xml"
        if (-not $report -or ([xml](Get-Content $report.FullName -Raw)).testsuite.tests -lt 1) {
            throw "Missing tests for $name"
        }
    }
}
Test-HagridRouting 'ParallelRoutingTest,RoutingIntegrityTest,WhiteLabelSupplyTest,PlanningCostTest,RoutingCacheRegressionTest'
```

### 1. Gleiche Sucharbeit herstellen und messen

- [x] In `hannover/demand/ParallelRoutingTest.java` den parametrisierten Test `honorsConfiguredSearchBudgetAndReportsEveryCarrier` gegen alle fünf historischen Namen ausführen. Für jeden Carrier gilt `assertEquals(8, CarriersUtils.getJspritIterations(carrier))`. Die vollständige Abdeckung und eine Metrik pro Carrier prüfen.
- [x] Den Fehler isolieren. Acht Tests grün, einer rot. Der alte Pfad über `JspritCarrierTask` führte nur einen Suchschritt aus und schrieb den Zähler nicht. Der bisherige Pipeline-Standard `COMPLETABLE_FUTURE` war davon nicht betroffen.
- [x] Für den Messaufbau im `Router` bei `MAT_SIM_THREAD_POOL` den Aufruf von `task.run()` durch denselben `routeCarrier`-Aufruf wie beim Standard ersetzen. Der erneute Test ergibt neun erfolgreiche Fälle. Das löst zugleich die abweichende Behandlung von Metriken und Status.
- [x] Aus E die 390 Zeilen mit `carrierType=delivery` nach numerischer Servicezahl und Carrier-ID aufsteigend sortieren. Für i von 0 bis 23 die nullbasierte Position `floor((i + 0.5) * 390 / 24)` wählen. Aus der Datei `*_delivery_carriers_merged.xml` diese 24 Carrier in XML-Reihenfolge übernehmen. Alle 49 Carrier aus `*_supply_carriers_split_unrouted.xml`, dieselben Fahrzeugtypen und das vollständige gefilterte Netz laden.
- [x] Je Variante in einer eigenen JVM mit `-Xmx12g -XX:ActiveProcessorCount=10 -Dhagrid.routing.threads=8 -Dhagrid.jsprit.seed=42` ausführen. Den Timer für den Routingteil um `Router.routeDeliveryAndSupply` setzen. Das gesamte Lesen, die Suche und das Schreiben beider XML-Dateien separat ab Prozessstart messen. `SINGLE_THREAD` ist die serielle Funktionskontrolle ohne eigenen konkurrierenden Pool.
- [x] Je Gruppe und Carrier genau einen ausgewählten Plan verlangen. Mit `RoutingSolutions.coversAllJobs` jeden Job prüfen und das gesamte ausgewählte XML-Element einschließlich Score mit dem bisherigen Standard vergleichen. Das Abbruchkriterium gilt weiter. Bei der Probe für `dhl_30900_1` meldete der Listener drei beendete Iterationen. Deshalb pro Carrier die Zahl der beendeten Iterationen gegen den Standard prüfen. Abweichungen vor einer Auswahl untersuchen.


### Ergebnis des Poolvergleichs am 24.12.2026

**Entscheidung für Step A** – Ein fester Java-Pool mit `ExecutorService.submit` und `Future.get`. Der bisherige Name `MAT_SIM_THREAD_POOL` bezeichnete in diesem Vergleich nach Korrektur des Suchbudgets diesen Weg. Er verwendet denselben Java-Pool wie der frühere Standard `COMPLETABLE_FUTURE`. Die neue Bezeichnung lautet `FIXED_THREAD_POOL`.

Jeder Lauf enthält dieselben 4.852 Zustellservices und 130 Versorgungsservices. Die 73 ausgewählten Pläne, 233 Touren und die Zahl der beendeten Iterationen je Carrier stimmen in allen Läufen des Vergleichs überein. Alle Jobs sind zugewiesen.

| Ausführung | Gesamtlauf 1 / 2 in s | Mittel in s | Routing 1 / 2 in s | Spitzen-RAM 1 / 2 in MiB |
|---|---:|---:|---:|---:|
| Fest mit direktem `submit` | 122,18 / 113,71 | 117,95 | 72,92 / 73,25 | 3.865,1 / 3.524,5 |
| Fest mit `CompletableFuture` | 153,19 / 103,65 | 128,42 | 134,90 / 81,24 | 3.162,8 / 3.545,6 |
| Fork/Join | 134,44 / 157,56 | 146,00 | 100,99 / 98,18 | 3.648,2 / 3.933,8 |
| Reactor | 156,46 / 324,30 | 240,38 | 118,31 / 256,51 | 3.568,3 / 3.310,5 |
| Seriell, ein Kontrolllauf | 265,32 | 265,32 | 215,18 | 1.423,6 |

Der erste Durchgang lief in der Reihenfolge `COMPLETABLE_FUTURE`, `FORK_JOIN_POOL`, `REACTOR`, `MAT_SIM_THREAD_POOL`, der zweite rückwärts. Die serielle Kontrolle folgte danach. Der Rechner war gleichzeitig stark ausgelastet. Alle Vergleichsprozesse waren auf dieselben logischen CPUs 0, 1, 10–13, 20 und 21 beschränkt. Der erste Probelauf vor der Korrektur der Iterationsprüfung zählt nicht mit.

Im ersten Vergleich lieferte die direkte Einreichung die niedrigste mittlere Laufzeit und zweimal die kürzeste Routingzeit. Im zweiten Durchgang war `CompletableFuture` ab Prozessstart schneller. Das Mittel der RAM-Spitzen lag bei direkter Einreichung um 340,6 MiB höher. Beim festen Pool kamen 8 verschiedene Routing-Worker über beide Stufen zum Einsatz, bei Fork/Join 16 und bei Reactor 10. Das sind unterschiedliche Thread-Identitäten über den Lauf, keine gleichzeitigen Spitzenwerte. Bei zwei Läufen und schwankender Fremdlast ist die Größe des Zeitvorteils unsicher. Ein RAM-Vorteil ist gegenüber dem bisherigen Standard nicht belegt.

Die Wiederholung aus den gespeicherten XML-Eingaben misst Einlesen, Tourenplanung und Schreiben der Ergebnisse. Die Dateieingabe kann von der ursprünglichen Übergabe im Speicher abweichen. Beispielsweise wich der Score von `dhl_30900_1` schon im Vorversuch von E ab. Deshalb erfolgt der Planvergleich innerhalb derselben Messreihe. Für den Nachweis über alle 439 Carrier ab Nachfrageerstellung gilt die Abschlussprüfung unten.

### 2. Einen produktiven Pool behalten

- [x] In `ParallelRoutingTest.deliveryAndSupplyReuseWorkersAndReleaseThemBeforeReturning` alle fünf alten Namen prüfen. Die Anzahl unterschiedlicher Router-Threads über beide Gruppen zusammen darf das Workerlimit nie überschreiten. Für den seriellen Aufruf muss es genau einer sein. Nach der Rückkehr dürfen keine Worker mehr laufen.
- [x] Vor dem Umbau schlugen drei Fälle fehl. Fork/Join nutzte für zwei Gruppen vier statt zwei verschiedene Threads. Reactor ließ seine globalen Threads bestehen. Die serielle Variante lief auf dem aufrufenden Thread, der naturgemäß nach dem Aufruf weiterlebt. Die beiden Wege mit festem Pool bestanden.
- [x] `hannover/demand/Router.java`, `hannover/demand/CarrierRouter.java`, `hannover/pipeline/PipelineExecutor.java` und `core/routing/ThreadingType.java` auf genau einen Weg reduzieren. Bestehende Java-Aufrufe bleiben kompatibel. Ein Thread bedeutet denselben Weg mit Parallelität eins. `SINGLE_THREAD` blockiert weiterhin bis zum Ergebnis und führt den Solver nun auf einem eigenen Worker aus. Keine Schalter für konkurrierende Implementierungen.
- [x] Aufrufer der übrigen Implementierungen im Repository prüfen und ungenutzte Aufgabenklassen und direkte Bibliotheksabhängigkeiten entfernen. Entfernt wurden `JspritTreadPoolExecutor`, `CustomFutureTask`, `PrioritizedRunnable`, `GatedCarrierTask`, `JspritCarrierTask` und die direkte Abhängigkeit von `reactor-core` in `hagrid/simulation/pom.xml`. Externe Java-Programme, die diese Hilfsklassen direkt instanziieren, müssen auf den Router umstellen. Keine Änderung der Cacheversion allein wegen der Ausführung. Der alte Spezialpfad umging auch die Cachepersistenz.
- [x] Dieselben Tests einschließlich `RoutingIntegrityTest.rejectsUnassignedCarrier` gegen den Endstand ausführen. Fehler müssen Carrier-ID und Ursache erhalten. Erst nach vollständigem Abschluss der Zustellung darf die Versorgung beginnen. Danach den Messfall erneut vollständig vergleichen.

### Nachprüfung der beiden bereinigten Varianten

Der feste Pool mit direktem `submit` bleibt als einzige Implementierung für Step A erhalten. Beide geprüften Varianten verwenden denselben Gruppenablauf ohne die übrigen Ausführungspfade. Verändert wurde zwischen ihnen ausschließlich die Einreichung der Aufgaben und das Warten auf die Ergebnisse.

| Ausführung nach dem Umbau | Gesamtlauf 1 / 2 in s | Mittel in s | Routing 1 / 2 in s | Spitzen-RAM 1 / 2 in MiB |
|---|---:|---:|---:|---:|
| Fest mit direktem `submit` | 148,00 / 140,74 | **144,37** | 123,71 / 123,38 | 3.470,2 / 3.226,0 |
| Fest mit `CompletableFuture` | 194,70 / 184,01 | 189,36 | 162,87 / 133,57 | 3.343,3 / 3.601,6 |

Die direkte Variante benötigte im Mittel 44,98 s weniger Zeit und erreichte eine um 124,4 MiB niedrigere mittlere RAM-Spitze als die bereinigte Variante mit `CompletableFuture`. Damit hatte sie sowohl im Poolvergleich als auch nach dem Umbau die kürzere mittlere Laufzeit. Zwischen den beiden Reihen lief ein zusätzlicher Kontrollversuch mit dem alten Standard. Er brauchte 124,82 s, davon 105,33 s für das Routing, und erreichte 3.386,6 MiB.

**Grenze der Aussage** – Gegenüber den ersten beiden Läufen des bisherigen Standards mit 128,42 s und 3.354,2 MiB betrug die Änderung des gewählten Endstands **+15,96 s (+12,4 %) und −6,1 MiB (−0,2 %)**. Die Fremdlast schwankte stark. Die CPU-Zeit für direktes `submit` lag im ersten Vergleich bei 443,88 und 413,27 s und nach dem Umbau bei 543,94 und 554,92 s. Aus diesen Messungen folgt kein gesicherter Geschwindigkeits- oder RAM-Gewinn gegenüber dem bisherigen Produktivstand. Die Auswahl beschränkt sich auf die getesteten Varianten. Die Threadzahl bleibt unverändert.

### Verifikation

Alle 14 ausgewerteten Läufe umfassen identische Pläne und Iterationszahlen je Carrier. Pro Lauf sind für jeden der 73 Carrier genau ein START und ein DONE ohne ERROR zu prüfen. Der Endstand verwendet die bereits gemessene bereinigte `submit`-Variante. Gegen den Endstand sind 434 HAGRID-Tests in 81 frischen Maven-Berichten ohne Fehler oder übersprungene Tests geprüft, davon 14 in `ParallelRoutingTest`, 28 in `RoutingIntegrityTest` und 9 in `WhiteLabelSupplyTest`.

```powershell
& $maven -o -B -ntp -pl hagrid/simulation -am '-Dtest=hagrid.**.*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test
git diff --check
```

## Weitere Arbeit in unabhängigen Schritten

Die folgenden Schritte sind eingeplant und noch offen. Ein Wechsel des Pools allein ändert weder Flotten noch Logistikkonzepte.

### 3. Suche und Status vereinfachen

- [ ] In `hannover/demand/ParallelRoutingTest.java` den Test `oneStatusClockForAllCarriers` ergänzen. Zwei gleichzeitig blockierte Carrier dürfen zusammen höchstens einen Status-Thread und keinen Thread mit Präfix `Heartbeat-` haben. Nach Freigabe müssen je Carrier ein START und genau ein DONE oder ERROR vorhanden sein. Erzwungener Abbruch muss die ursprüngliche Carrier-ID erhalten. Vorherigen Fehler nachweisen.
- [ ] In `hannover/demand/Router.java` die vorhandene Liste aktiver Carrier und den gemeinsamen Zeitgeber nutzen. Die Meldungen alle 120 s und die Zusammenfassung alle 10 min aus demselben Zeitgeber schreiben. Den Eintrag beim Abschluss in `finally` entfernen, den Zeitgeber bei Erfolg und Fehler schließen. Keine verspätete Meldung hinter DONE oder ERROR.
- [ ] Mit `ParallelRoutingTest,RoutingIntegrityTest,WhiteLabelSupplyTest` verifizieren. Danach denselben Messfall aus Schritt 1 ausführen. Zeit und RAM isoliert dokumentieren. Getrennt als `Share the routing status clock` sichern.
- [ ] Erst wenn beide Stufen dieselbe Operation benötigen, in `core/routing/CarrierSolver.java` die Einzelsuche `solve(Carrier, Network, VRPTransportCosts, int iterations, double uTurnPenalty)` auslagern. In `core/routing/HAGRIDRouterUtils.java` die bisherige Algorithmuskonfiguration behalten. `RoutingSolutions.completePlan` entscheidet weiterhin über Vollständigkeit. Die Eingangsparameter mit einem neuen `core/routing/JspritConstructionHeuristicTest` und `RoutingIntegrityTest` festschreiben. Keine versteckte Änderung der Heuristik in der Reorganisation.

### 4. Step B separat absichern

- [ ] In `core/simulation/CarrierVehicleReRouterUTurnTest.java` und `core/routing/RoutingCacheRegressionTest.java` zwei aufeinanderfolgende Runden mit geänderten Fahrzeiten und einen fehlerhaften ersten Versuch testen. Vor dem Umbau eine Referenz der ausgewählten Carrier, Abfahrten, Scores und Routen sichern.
- [ ] In `core/simulation/CarrierVehicleReRouter.java` die Markierung `hadFirstReplanning` erst bei erfolgreicher Planung setzen. Beim Fehler den bisherigen ausgewählten Plan erhalten und den Carrier beim nächsten Versuch zulassen. Mit einem Test belegen, dass derselbe Carrier nach Erfolg wie bisher ausscheidet. Die Grenze von 16 und die Auswahlregel beibehalten.
- [ ] Erst nach dem Fehlerfix die Lebensdauer des Executors am MATSim-Lauf ausrichten. In `core/simulation/ReplanningStrategies.java` und `core/simulation/HAGRIDSimulationModule.java` die Instanz je Lauf binden und per Shutdown-Listener schließen. Den nächsten Batch erst nach Abschluss des vorherigen starten. Keine blockierende Unteraufgabe in demselben Pool abwarten.
- [ ] Die dynamischen Kosten in `core/routing/ZoneBasedTransportCosts.java` pro Iteration erneuern. Die vorhandene Abgrenzung nach Modus, Zeitfenster und Fahrzeugtyp erhalten. In `CarrierVehicleReRouter.java` das eigene Suchprofil und die Abfahrtsoptimierung bewahren. Pro Änderung die Tests und einen QSim-Vergleich mit passenden Zonen und Events ausführen. Keine Aussage über die gesamte QSim aus Step A ableiten.
- [ ] Fehlerfix und Wiederverwendung einzeln als `Mark successful replanning only` und `Scope replanning workers to the MATSim run` sichern, wenn alle Prüffälle bestehen.

### 5. Threadzahl und Reihenfolge einzeln messen

- [ ] In `runs/hannover/RegionRun.java` den bestehenden Fall unverändert ausführen. Für die Threadreihe zunächst nur die JVM-Sicht von 10 auf 22 Prozessoren erhöhen und mit 8 Workern neu messen. Vor jedem Lauf mindestens 20 sichtbare Prozessoren prüfen. Wenn die JVM weniger meldet, nicht erreichbare Werte als solche kennzeichnen. JVM-Limit und Routing-Threads separat protokollieren.
- [ ] Jeweils nur `-Dhagrid.routing.threads` variieren. Mit 4, 6, 8, 10, 12, 16 und 20 beginnen und nur aussichtsreiche Varianten unter vergleichbarer Last wiederholen. Keine parallelen Versuche. Den bisherigen Standard erst bei nachgewiesenem Vorteil im Regionalvergleich ändern.
- [ ] Für die gewählte Threadzahl die bestehende Reihenfolge prüfen. Ein großer Carrier ab 350 Services wird mit bis zu `threads - 1` kleinen kombiniert. Mit `largestFirst` separat testen, ob die letzten Worker früher fertig werden und wie viel zusätzlicher RAM durch gleichzeitig große Carrier entsteht. Auftragsmenge, Seed und Cache unverändert lassen. Nur den überzeugenden Standard weiterverwenden.
- [ ] In `runs/hannover/compare_networks.py` zuerst einen Test mit genau einer geänderten Route und mit einem fehlenden Carrier hinzufügen. Der Vergleich muss auch dann fehlschlagen, wenn die Tourenzahl gleich bleibt. Die Ausgabe für Scores, ausgewählte Pläne und fehlende Jobs ergänzen. `python -B -m pytest runs/hannover/test_compare_networks.py` und den Vergleich mit zwei identischen Eingaben ausführen. Als `Verify routing comparisons and record thread scaling` sichern.

### 6. Mehrfachberechnungen belegen

- [ ] In einem gesonderten Diagnoselauf JFR und Zähler für Anfragen, Treffer, echte Wegsuchen, konkurrierende Berechnungen desselben Schlüssels und Wartezeiten erheben. Bei Kosten, Zeit und Distanz denselben vollständigen Schlüssel aus Start, Ziel, Typ, Modus und Zeitabschnitt betrachten. Gemeinsame Links allein beweisen keine doppelte Berechnung.
- [ ] In `hannover/demand/PlanningCostTest.java` und `core/routing/RoutingCacheRegressionTest.java` gleichzeitige Anfragen für einen Schlüssel, entgegengesetzte Richtungen, verschiedene Fahrzeugtypen, zwei Zeitabschnitte und die Wiederholung nach Fehler prüfen. Für Step A nur bei statischen Kosten eine Zeitscheibe über den Tag verwenden. Für dynamische Kosten weiterhin 1.800 s und für Transfers den eigenen schnellsten Weg nutzen.
- [ ] Nur bei relevantem gemessenem Aufwand einen einzelnen Versuch zur Bündelung gleichzeitiger Fehlzugriffe machen. Keine zweite dauerhaft wachsende Tabelle. Unterschiedliche Schlüssel müssen parallel bleiben. Step B nutzt bereits `computeIfAbsent`. Falls nur ein Eingriff in MATSim die Doppelarbeit beseitigt, diesen separat abstimmen. Messungen mit Diagnoseoptionen nicht in der Laufzeitreihe verwenden.
- [ ] Die isolierte Änderung mit denselben Qualitätsprüfungen, ohne JFR und mit identischen Eingaben testen. Bei fehlendem Vorteil nur Befund und Regressionstests als `Document concurrent path computation` sichern.

### 7. Eine Szenariodatei für spätere Konzepte

- [ ] In `hannover/demand/RegionalNetworkTest.java` und einem Test für `hannover/pipeline/ScenarioConfig.java` die bestehende JSON-Datei ohne Routingabschnitt, fehlerhafte Felder und überschreibende Parameter prüfen. Ein falsch geschriebener Schlüssel muss sichtbar abgewiesen werden. Für bestehende Szenarien bleiben alle bisherigen Standardwerte erhalten.
- [ ] Im vorhandenen [JSON-Beispiel](2026-12-23-hagrid-scenario.example.json) folgenden optionalen Abschnitt auf oberster Ebene vorsehen. Keine Pool-Auswahl in die Konfiguration aufnehmen.

```json
{
  "routing": {
    "threads": 8,
    "jsprit": { "iterations": 8, "seed": 42 }
  }
}
```

- [ ] In `hannover/demand/RegionalNetwork.java` die strenge Prüfung der Netzwerkfelder behalten. Routing separat einlesen und mit `core/HagridConfig.java` verbinden. Positive ganze Zahlen für Threads und Iterationen, Seed als Java-`long`. Systemparameter für Threads und Seed und explizite Iterationen der jeweiligen Stufe haben Vorrang vor JSON, anschließend greifen bisherige Standardwerte. Effektive Werte je Lauf dokumentieren. Eine ungeprüfte Voreinstellung darf keinen expliziten JSON-Wert überschreiben.
- [ ] Das Beispiel ohne Abschnitt und mit gleichwertigen expliziten Parametern gegeneinander prüfen. Der Seed wird je Carrier angewendet. Nur routingwirksame Änderungen an der Suche oder an den Kosten ändern die Cachegültigkeit. Als `Read optional routing settings from the Hannover scenario` sichern.
- [ ] Danach im [Konzeptplan](2026-12-23-hagrid-cargobike-microhubs.md) mit SUMO 1.25 und dem Radnetz fortfahren. Für White Label Anbietergruppen, optionalen Umschlag und Paketkosten erhalten. Je Mikrohub und Betreiber eine feste Quelle, eigene Zubringertour und Übergabe vor dem Radstart modellieren. Radnetz-Reichweite, Kapazität und dokumentierte Van-Reserve regeln die Zuteilung. jsprit plant die Touren. Packstationen, Cargo-Tram mit Fahrplan und spätere Optimierung von Kombinationen bleiben eigene Schritte.

## Abschlussprüfung

- [ ] Für jeden übernommenen Eingriff die vollständige Java-Testsuite und die betroffenen Python-Tests prüfen. Die Testzahl aus den Berichten ablesen und Ausnahmen prüfen.
- [ ] Den finalen Step-A-Lauf mit allen 439 Carriern gegen die regionale Referenz vergleichen. Bei abweichenden Ressourcen zusätzlich den Ausgangsstand unter denselben Bedingungen messen. Für jede Abweichung betroffene Carrier und Ursache ausweisen. Ein abgebrochener Lauf bleibt als unvollständig gekennzeichnet.
- [ ] Mit einem White-Label-Fall die Paketbilanz, B2B/B2C, Umschlagkosten, Zeitfenster und planmäßige Übergaben prüfen. Für QSim mit passendem Netz, Zonen und Events zusätzlich auf steckengebliebene Fahrzeuge und fehlende Services prüfen.
