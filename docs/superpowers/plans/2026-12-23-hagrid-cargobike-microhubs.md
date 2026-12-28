# HAGRID · Logistikkonzepte in einer Szenariodatei

Umsetzungsplan vom 23.12.2026 für [HAGRID auf `master`, Stand `2312738`](https://github.com/TUBS-IVS/HAGRID/tree/2312738e2a7f97a003b75ac3d0d511f9234fcbb2)

**[Beispieldatei für vier Versuchsvarianten öffnen](2026-12-23-hagrid-scenario.example.json)**

**[Messbericht für die gesamte Region Hannover](2026-12-23-hagrid-network-results.md)** mit getrennten Ergebnissen für die Netzreduktion und die Wiederverwendung statischer Wege bei jsprit 1.8.

Der Anwender bearbeitet eine einzige JSON-Datei. Sie legt fest, wo umgeschlagen wird, welche Paketdienste kooperieren, welche Fahrzeuge fahren und wie die Pakete ans Ziel kommen. Eine neue Kombination bereits unterstützter Bausteine soll ohne Java-Änderung und ohne erneutes Bauen der Anwendung möglich sein.

> Der Abschnitt `network` der Beispieldatei lässt sich für den regionalen Straßenzuschnitt in Schritt 0 verwenden. Der vollständige Szenariostart per `--scenario` und die Radnetzanbindung sind geplant. Die Koordinaten, Flotten, Zeiten und Preise sind Beispielwerte. Für die spätere Umsetzung ist `superpowers:executing-plans` vorgesehen.

## Bedienung im ersten Ausbau

1. Unter `run.activeVariants` die gewünschten Varianten wählen. Im Beispiel ist nur `combined` ausgewählt. Für den vollständigen Vergleich genügt `["baseline", "white_label", "cargo_bike", "combined"]`.
2. Unter `whiteLabel` die kooperierenden Dienste auswählen. Ein optionaler zentraler Umschlaghub und ein Preis je Paket sind unabhängig einstellbar. Der Schalter in jeder Variante entscheidet, ob die Bündelung gilt.
3. Unter `sites` einen oder mehrere Mikrohubs mit Koordinaten, Anschlüssen, Öffnungszeiten, Kapazität, Dauer und Kosten des Umschlags eintragen.
4. Unter `chains` je Transportkette die zugelassenen Pakete, die feste Quelle und Fahrzeuge pro Betreiber sowie die Reihenfolge der Fahrten festlegen. Zur Aktivierung genügt die Kennung der Kette in `activeChains`. Eine leere Liste lässt die normale Van-Zustellung aktiv.
5. Die Datei einmal prüfen und anschließend mit derselben Datei starten. Beide Aufrufe sind geplante Optionen von `HAGRID2MATSimPipelineRunner`. Das bestehende Startskript soll die Argumente durchreichen.

```text
--scenario "C:\HAGRID\versuche\hannover.json" --validate-only
--scenario "C:\HAGRID\versuche\hannover.json"
```

Die Prüfung zeigt vor dem Routing je Variante die verwendeten Anbieter, Quellen, aktiven Standorte, Fahrzeugzahlen, nötigen Netze und Zeitketten. Sie schreibt keine Carrier und startet keine Simulation. Ein fehlerhafter Dateipfad darf nie die eingebaute Versuchsreihe auslösen.

### Was man für einen Versuch ändert

| Fragestellung | Änderung in der Datei |
|---|---|
| Gleiche Zuteilung mit und ohne White Label vergleichen | In zwei Varianten dieselbe Kette aktivieren und jeweils `whiteLabel` auf `true` oder `false` setzen. |
| Lastenräder nur für Hermes, DHL weiter im Verbund | `chains.bike_mitte.eligibility.providers` auf `["hermes"]` setzen. Die White-Label-Gruppe bleibt gleich. |
| Nur in Hannover und Laatzen per Rad zustellen | `eligibility.municipalities` auf `["Hannover", "Laatzen"]` setzen. Zusätzlich gilt die tatsächliche Reichweite im Radnetz. |
| Anderen Standort testen | Den Eintrag unter `sites` ändern. Für einen direkten Vergleich beide Standorte und zwei Ketten unter verschiedenen IDs in derselben Datei führen. |
| Noch einen Mikrohub gleichzeitig nutzen | Weiteren Standort und Kette mit eigener Quelle, Flotte und Priorität definieren. Beide Ketten in derselben Variante aktivieren. |
| Nur White Label mit direkter Depotbelieferung testen | `whiteLabel` in der Variante aktivieren, `activeChains` leer lassen und `whiteLabel.transshipmentHubId` im gemeinsamen Profil weglassen. |

Eine Datei enthält alle **Versuchsentscheidungen**. Straßennetz, Radnetz, bestehende Depot- und Fahrzeugstammdaten, Nachfrage und Geodaten bleiben gemeinsame Eingaben des HAGRID-Projekts. Zusätzliche Szenario-CSVs, Skriptedits oder parallele Schalter in Java entfallen. HAGRID speichert die aufgelösten Einstellungen automatisch beim Lauf. Die Ausgabekopie dient ausschließlich der Nachvollziehbarkeit und dem Start der zugehörigen MATSim-Stufe.

## Architektur

| Bestandteil | Fachliche Aufgabe | Im ersten Ausbau |
|---|---|---|
| `run` | Gebiet, Datum, Seed, Planung, QSim, Auswahl der Varianten | Ein gemeinsamer Versuchsrahmen je Datei |
| `variants` | Aktive Bündelung und Transportketten | Frei benannte Kombinationen, reproduzierbare Reihenfolge |
| `whiteLabel` | Herkunftsanbieter zu einem Betreiber zusammenfassen | Eine Gruppe `wl`, optional mit zentralem Hub |
| `vanDelivery` | Reguläre Zustellung und Van-Reserve | Fahrzeuggröße, Abfahrten und Kundenzeitfenster |
| `sites` | Physische Orte mit ortsbezogenen Grenzen und Netzanschlüssen | Mikrohubs mit getrenntem Straßen- und Radanschluss |
| `chains` | Auswahlregeln und geordnete Transportstufen | Straßenzubringer, Umschlag, Lastenradzustellung |
| `byOperator` | Je ausführendem Betreiber die feste Herkunft und verfügbaren Fahrzeuge | Bei Bündelung gilt die Quelle des gemeinsamen Betreibers |
| `stages` | Die eigentlichen Transportvorgänge mit Modus und Zeitgrenzen | `feeder/car` und `delivery/cargobike` |

Kennungen wie `combined` oder `bike_mitte` sind frei wählbare Namen. Es gibt keine Sonderlogik für diese Namen. Die Bündelung bestimmt **wer** fährt. Eine Zielregel bestimmt **wohin** das Paket gehen soll. Die Transportkette bestimmt **über welche Standorte und mit welchen Verkehrsmitteln** es dorthin gelangt. Gerade deshalb lässt sich etwa eine Packstation später aus einer Van- oder einer Radtour beliefern.

HAGRID wendet die Regeln an. jsprit 1.8 plant je Betreiber, Ausgangspunkt, Stufe und Netzmodus getrennte Touren. MATSim 2025.0 simuliert die gemeinsam genutzten Straßen und die Radwege in einer QSim und prüft die tatsächlichen Übergaben. Die Umsetzung nutzt Java 21, das bestehende MATSim-Freight-Modul, Jackson wie in `CarrierServiceMerger`, Maven, JUnit 5 und AssertJ sowie die vorhandene Python-Auswertung. Die heutige [White-Label-Anleitung](../../../runs/hannover/white-label.md) bleibt für den bisherigen Startweg gültig.

### Grenze zwischen Konfiguration und Modell

Für neue Standorte, andere Teilnehmer, Mengen, Fahrzeugzahlen, Bediengebiete oder Kombinationen genügen neue Werte und Referenzen. Ein neues physikalisches oder betriebliches Verhalten wie ein fester Tramfahrplan benötigt einmalig eine passende Modellierung mit eigenen Prüfungen. Version 1 akzeptiert ausschließlich die beschriebenen Standort- und Stufentypen. Ein unbekannter Typ, eine unbekannte Version oder ein Schreibfehler wird mit Dateipfad und Feld gemeldet. Eine ungültige Kette darf weder als Van-Tour simuliert noch unbemerkt übersprungen werden.

## Festlegungen und Modell

Festgelegt sind konfigurierbare Regeln pro Mikrohub und Anbieter, eine Reichweite auf dem Radnetz, begrenzte Kapazitäten und eine dokumentierte Van-Reserve. Jeder Mikrohub bekommt je ausführendem Betreiber genau eine feste Quelle, etwa ein Depot oder den gemeinsamen White-Label-Hub. Eine eigene Zubringertour liefert die Radmenge an. Erst nach Entladung und Umschlag dürfen die Räder starten.

Die erste Ausbaustufe vergleicht **vorgegebene** Varianten. Standortsuche, optimale Flottengrößen, die wirtschaftlich beste Paketzuweisung und die Optimierung aller Konzeptkombinationen gehören in eine spätere Untersuchung.

### Vier vergleichbare Varianten

| Variante | Ausführender Betreiber | Zustellung |
|---|---|---|
| A · `baseline` | Ursprünglicher Paketdienst | Van |
| B · `white_label` | Ausgewählte Dienste gemeinsam als `wl` | Van |
| C · `cargo_bike` | Ursprünglicher Paketdienst | Rad ab Mikrohub, übrige Pakete per Van |
| D · `combined` | `wl` und unabhängige Paketdienste | Rad oder Van nach den jeweils freigegebenen Regeln |

A gegen C und B gegen D zeigen jeweils die Wirkung der Mikrohub-Zustellung. A gegen B und C gegen D zeigen die Wirkung der Bündelung. Für die Kombination zusätzlich die Wechselwirkung `(D − B) − (C − A)` je Kennzahl berichten. Hub, Kostensatz und alle übrigen Parameter der jeweils verglichenen Versuchspaare festhalten.

### So wird die Beispieldatei ausgewertet

```json
{
  "baseline":    { "whiteLabel": false, "activeChains": [] },
  "white_label": { "whiteLabel": true,  "activeChains": [] },
  "cargo_bike":  { "whiteLabel": false, "activeChains": ["bike_mitte"] },
  "combined":    { "whiteLabel": true,  "activeChains": ["bike_mitte"] }
}
```

Der Ausschnitt zeigt nur das Objekt `variants`. Der Name links identifiziert den Versuch. Der Inhalt rechts bestimmt das Verhalten. Die Auswahl erfolgt ausschließlich über `run.activeVariants`. Im Beispiel sind je acht jsprit-Iterationen in der Planung und eine in der MATSim-Neuplanung für einen kurzen Funktionstest angesetzt. Die Werte sind keine Empfehlung für wissenschaftliche Vergleichsläufe.

- **Gebiet und Identität.** `hannover_region` steht für die 21 Gemeinden der Region Hannover, `hannover_city` für die Stadt. Das Gebiet bestimmt die Nachfrage. Die Kette im Beispiel ist auf Kunden in der Stadt Hannover begrenzt. Außerhalb fahren reguläre Vans. Die Freigabe für eine Gemeinde ersetzt keine Erreichbarkeitsprüfung. Als Laufkennung dienen bestehendes Basiskonzept, Datum und Varianten-ID als Tag. Keine Zufallsziehung darf bei gesetztem Vergleichs-Seed vom Tag abhängen.
- **Betreiber.** Zuerst anhand des ursprünglichen Anbieters prüfen, ob eine Sendung für die Kette infrage kommt. Danach den ausführenden Betreiber der Variante bestimmen. In der Variante `cargo_bike` fahren DHL und Hermes mit je einem Rad ab demselben Mikrohub. DHL speist diesen aus Anderten, Hermes aus Langenhagen. In `combined` übernimmt `wl` beide Mengen mit zusammen zwei Rädern und Quelle Anderten. Die inaktiven Einträge aus `byOperator` belegen keine Fahrzeuge. Amazon gehört im Beispiel zu `wl`, bleibt aber von der Radregel ausgeschlossen. UPS bleibt unabhängig.
- **Standort.** `sites.mh_mitte` beschreibt einen physischen Ort. Seine 60 Tagesplätze gelten gemeinsam für alle aktiven Betreiber. Pro Modus enthält `access` entweder eine explizite `linkId` oder eine maximale Suchdistanz `maxSnapDistanceM`. Im Beispiel sind es 100 m zum Straßen- und 50 m zum Radanschluss. Für die Suche getrennt nach Modus zulässige gerichtete Links verwenden, Hin- und Rückweg prüfen und die Wahl protokollieren. Kein gültiger Anschluss innerhalb der Grenze bedeutet Eingabefehler.
- **Zuteilung.** Alle Bedingungen in `eligibility` gelten gemeinsam. Innerhalb einer Liste reicht ein Treffer. `providers` bezieht sich auf den ursprünglichen Anbieter. `stopTypes` bezieht sich auf das Zustellziel aus der Nachfrage. Die Kette erlaubt zu Hause zugestellte B2B- und B2C-Pakete bis 10 kg. Die Einweggrenze beträgt 3.000 m im Radnetz, die gesamte Radtour höchstens 16.000 m. Eine Paketmenge darf höchstens einer Kette zugeordnet werden. Für Konflikte gilt die Reihenfolge aus Aufgabe 4.
- **Quelle, Flotte und Zeit.** `byOperator[operator].sourceId` verweist auf ein freigegebenes Depot oder den gemeinsamen Umschlaghub. Die Quelle ist unabhängig vom optionalen ersten White-Label-Umschlag. Bei einer Quelle außerhalb des gewählten zentralen Hubs muss die bestehende Versorgung des Depots zeitlich davor liegen. Die erste Stufe beginnt dort. Jede weitere Stufe startet am Zielort ihrer Vorgängerin. Die Übergabe wechselt bei Bedarf den Netzanschluss am selben Standort. `vehicleCounts` referenziert die Stufen über ihre IDs. Die Zahlen begrenzen die verfügbaren Fahrzeuge. Leere Touren entfallen. `vehicleSize` bestimmt den Fahrzeugtyp und seine Kapazität. Pro Hub und Betreiber ist in Version 1 genau eine Quelle und eine Welle vorgesehen. Mehrere gleichzeitig aktive Definitionen für dasselbe Paar sind unzulässig.
- **Kapazitätsbeispiel.** Mit zwei Rädern zu je 23 Paketen können in einer Welle höchstens 46 Pakete mitfahren. Von 50 geeigneten Sendungen gelangen mindestens vier in die Van-Reserve. 46 sind eine Obergrenze. Netz, Schichtzeit und Touren können sie weiter einschränken.
- **Kosten.** Bei 50 gepoolten Paketen und tatsächlich 46 umgeschlagenen Radpaketen entstehen 6,25 EUR für White Label und 4,60 EUR für den Mikrohub. Die vier Van-Pakete verursachen keine Mikrohubgebühr. Fahrzeug- und Fahrkosten der real gefahrenen Stufen kommen hinzu.

### Paketfluss und Zeitlogik

```text
Eingang am Vorabend → White-Label-Hub ┬→ lokale Van-Tour
                                     ├→ Zustelldepot → Van-Tour
                                     ├→ Zustelldepot → Zubringer → Mikrohub → Rad
                                     └→ direkter Zubringer → Mikrohub → Rad
Eigener Paketdienst → eigenes Depot ─┬→ Van-Tour
                                     └→ Zubringer → Mikrohub → Rad
```

Ein Paket nimmt einen dieser Pfade. Ein direkter Zubringer ab Anderten ersetzt für seine Menge den Umweg über ein Zustelldepot. Die Versorgung der übrigen Depots bleibt bestehen. Herkunftsanbieter, Betreiber, Versorgungsquelle und letzter Zustellmodus sind eigenständige Merkmale. Ein Abholpunkt bleibt ein Abholpunkt, auch wenn ihn ein Rad beliefert.

Für die erste Version empfehle ich eine feste Freigabezeit je Hub und Betreiber. Sie muss den geplanten Umschlag abdecken. In jedem Lauf gelten auch für die beobachteten Ereignisse folgende Bedingungen.

- `Quelle verfügbar ≤ Abfahrt Zubringer`. Maßgeblich sind die tatsächlich benötigten Vorgängerstufen. Die bisherigen White-Label-Fenster bleiben erhalten, mit Eingang am Vorabend von 20:00 bis 24:00 Uhr und gegebenenfalls Weitertransport von 06:00 bis 07:45 Uhr. Die bestehende Freigabe um 07:45 Uhr gilt bei zentralem White Label zusätzlich für die letzte Meile.
- `Letztes Entladeende am Mikrohub ≤ unloadBy` und `letztes Entladeende + handlingSeconds ≤ releaseAt ≤ erste Radabfahrt`. Bei mehreren Fahrzeugen zählt das letzte benötigte. Rückkehr des Zubringers und Verfügbarkeit der Ware sind getrennt zu prüfen. Rückfahrt, Schicht, Huböffnung und Kundentermine müssen jeweils passen.
- Beispiel mit Depot als Quelle nach dem morgendlichen Weitertransport. Abfahrt 07:45 Uhr, Entladeende 08:15 Uhr, Umschlag 15 Minuten, Radfreigabe 08:30 Uhr. Eine Rückkehr des Zubringers um 08:40 Uhr ist möglich, wenn sein Schichtende dies zulässt. Ein Entladeende um 08:16 Uhr verletzt diese Freigabe.
- Das Modell prüft die feste Freigabe nach QSim. Es simuliert weder dynamisches Warten noch spontane Umbuchungen während der Fahrt. Bei einem Verstoß gilt die Iteration als ungültig. Ein späterer Optimierer darf solche Ergebnisse nie als günstige Lösung verwenden.

## Globale Anforderungen

- Ein Ursprungspaket bekommt genau einen letzten Zustellauftrag. B2B, B2C, Zustellart, Herkunft und Gewicht bleiben nach Aufteilung und Zusammenlegung nachvollziehbar. Fehlgeschlagene Zustellversuche gehören in eine eigene Kennzahl.
- Je Quelle und je Mikrohub gilt bei einer Tageswelle ohne Restbestand `Eingang = lokale Zustellmenge + ausgehende Zubringermenge`. Dieselbe Sendung darf mehrere Transportabschnitte haben. Im Kundenergebnis zählt sie einmal. Die White-Label-Gebühr entsteht einmal beim Eingang, eine eigene Mikrohubgebühr einmal bei tatsächlichem Mikrohubumschlag. Der Kostensatz aus White Label bleibt ein Auswertungswert.
- Nur freigegebene Netzlinks, vollständige Pläne, gültige Zeitfenster und geschlossene Touren kommen in die Auswertung. Eine Van-Reserve wird vor der finalen Planung ausdrücklich zugeteilt. Fehlendes Radnetz, falscher Modus oder kaputte Quelldaten sind Eingabefehler.
- Konfigurations- und Ergebnisdateien sind laufbezogen. Identische Eingaben und Vergleichs-Seed müssen trotz anderer Tags und Threadzahl dieselbe Grundnachfrage erzeugen. Keine neue Solver-Version, keine neue Abhängigkeit und kein zweiter Simulationslauf pro Verkehrsmittel.
- Keine Änderung am alten lokalen `master` mit eigenen Änderungen. Bei Umsetzung den aktuellen gemeinsamen Stand prüfen. Der Plan bezieht sich auf die oben genannte GitHub-Version.

## Prüfschwerpunkte

| Risiko | Nachweis |
|---|---|
| Auto-Abkürzung, Überlagerung von IDs oder Einbahnstraße ohne Rückweg | Aufgaben 1 und 2 sowie 6 |
| DHL und Hermes teilen denselben Stopp, nur DHL ist zugelassen | Aufgabe 3 |
| Überlappende Einzugsgebiete, zwei Betreiber teilen die letzten freien Plätze | Aufgabe 4 |
| Gleiche Paketmenge doppelt versorgt oder wegen verfrühtem Radstart nicht verfügbar | Aufgaben 5 und 6 |
| Falscher Cache, falsche Fahrzeugklasse oder scheinbarer Kostenvorteil durch fehlende Touren | Aufgaben 2, 6 und 7 |

## Befund am 23.12.2026

| Stelle im aktuellen Stand | Konsequenz für die Umsetzung |
|---|---|
| `HAGRID2MATSimPipelineRunner:42–94,163–170` hält Gebiet, Versuchsreihe und Simulationsparameter in Java. `SimulationBatGenerator` erzeugt den getrennten MATSim-Start. | Die gleiche Szenariodatei muss beide Stufen speisen. Eine reine Änderung der Eingaben in Step A reicht nicht. |
| `NetworkProcessor:69–113` filtert nach `car`. `CarrierGenerator:194,831,906,1022` setzt den Carrier-Modus, ordnet Kunden Autolinks zu und fordert `conventional`. `CarrierVehicleFactory:64–70` setzt selbst bei `bike` den Netzmodus `car`. | Die Größe `bike` ändert die Fahrzeugauswahl. Für echtes Rad-Routing müssen die Standortzuordnung, Skills, Fahrzeugtypen und Kosten gemeinsam stimmen. |
| `CarrierRouter:79–93` übergibt ein Autonetz. `CarrierVehicleReRouter:232–245,354–358` fällt ohne Zonenkosten auf das Autonetz zurück. `ZoneBasedTransportCostsFactory:54–62` baut Kosten für verschiedene Modi auf dem Szenarionetz. `ReplanningStrategies:172` nutzt Auto-Fahrzeiten. | Erstplanung, Netzrouting, Zonenrouting und spätere Neuplanung brauchen dieselbe verbindliche Modusauswahl. |
| `HAGRIDScenarioBuilder:88–98,128` lädt ein separates Radnetz, die QSim startet aber mit dem Autonetz. `HAGRIDSimulationConfig:401–408` verlangt die Radnetzdatei auch für reine Van-Szenarien. | QSim muss die geplanten Radlinks kennen. Ein Van-Lauf soll ohne Radnetz funktionieren. |
| `ParcelCounts:9–21` aggregiert schon nach `wl`. `CarrierGenerator:475–478,811` gruppiert kleine Carrier nach Anbieter und erlaubt unbegrenzte Flotten. `CarrierServiceMerger:207,241,316` nutzt ein einziges Servicenetz, den Skill `cargoBike` und die Kapazität des Betreibers. | Herkunft vor dem Pooling sichern. Radflotten begrenzen. Keine Zusammenlegung über Hub-, Modus- oder Schichtgrenzen. |
| `PipelineExecutor:77–122` erzeugt Supply vor dem optionalen Service-Merge. `SupplyCarrierGenerator:280–346` liest aus Zustell-Carriern ein einzelnes `hubId`. | Die Radmenge muss vor Supply endgültig feststehen. Der Mikrohub ist ein zusätzlicher Umschlagort und benötigt eine Quelle. |
| `FreightEventHandler:134–141` und die Python-Auswertung erkennen Vans und Räder teilweise über ID-Fragmente. `DeliveryGenerator:50` und `CarrierGenerator:89` koppeln Zufall an die Lauf-ID. | Radfahrten können als Van erscheinen. Andere Tags können den Vergleich durch neue Gewichte und Zustellversuche verzerren. |

**Datenlage.** Das für die White-Label-Prüfung verwendete `recovered-basecase-network.xml.gz` enthält genau 544.514 Links mit ausschließlich `car`. In der dort eingesetzten `HAGRID_vehicleTypes2.0.xml` fehlt `ct_cep_bike`. Im archivierten Original sind 23 Pakete, 4,167 m/s, Modus `cargobike` und Skill `conventional` hinterlegt. Das sind Bestandswerte, keine kalibrierten Annahmen für künftige Räder. Das kleine bisherige QSim-Testnetz ist künstlich. Für den Hannover-Nachweis sind ein belastbares gerichtetes Radnetz, geprüfte Mikrohubstandorte und die freigegebenen Fahrzeugdaten erforderlich. Als Erstes die in `HannoverPaths` vorgesehene Datei `cargobike_network_zones_MH_V3_clean.xml.gz` auf Herkunft, Stand, Modi, Geschwindigkeiten, Zufahrten und räumliche Abdeckung prüfen. Kein Umbenennen von Autolinks als Ersatz.

**Stadt und Region getrennt vergleichen.** Der bisherige Runner nutzt `Hannover` und damit die Stadt. Für `hannover_region` die expliziten 21 Gemeinden aus `Region` verwenden. Der Sonderwert `ALL` umgeht in `RegionFilter` die Geometrie- und PLZ-Prüfung. Bei der Netzreduktion zuerst das vollständige Netz als Referenz behalten. Ein untersuchter regionaler Zuschnitt mit 10 km Puffer umfasste 137.289 Straßenlinks und enthielt die vier regionalen Zufahrten und alle bisher geprüften Zubringerwege. Das belegt keine Gleichwertigkeit für neue Standorte oder dynamische Umleitungen. Vor einem Vergleich die Netze für die Vereinigung aller ausgewählten Standorte, Quellen und Relationen aufbereiten und für alle Varianten mit demselben Modus identisch halten.

## Umsetzung in acht überprüfbaren Änderungen

Zuerst den Netzeffekt allein am regionalen Basisfall messen. Erst danach die fachlichen Änderungen 1 bis 7 einzeln aktivieren. Für die spätere Bearbeitung mit einem Agenten die Modellstärke nach Fehlerrisiko wählen. Routinemäßige Ausgaben und Datentabellen mit Skripten prüfen, klar abgegrenzte Anpassungen und Tests mit einem effizienten Codemodell bearbeiten. Für gerichtete Erreichbarkeit, Moduswechsel, Zeitketten, Mengenbilanz und die Bewertung von Abweichungen das stärkste verfügbare Modell einsetzen. Die Abnahmekriterien bleiben gleich.

### Task 0: Straßennetz der Region reduzieren und messen

**Ziel.** Den regionalen Basisfall vom 13.05.2025 mit 21 Gemeinden inklusive aller Depots, Einfahrten und Rückwege gegen das vollständige Straßennetz messen. Ein engerer Zuschnitt mit 5 oder 8 km verliert ohne gesonderte Sicherung mindestens eine Einfahrt. Daher zunächst 10 km über die Regionsgrenze hinaus zulassen. Das vollständige Netz bleibt als Referenz und als Rückfalloption erhalten.

**Reihenfolge der Messungen.** Zuerst A mit dem Originalnetz und B mit dem reduzierten Netz. Bei Speicherdruck den Versuch als Teilvergleich ausweisen. Die für diese Messung definierte Grenze sind drei vollständige Java-Speicherbereinigungen in Folge mit jeweils mehr als 97 % des Maximalheaps danach. Das 12-GiB-Limit ist das gewählte Versuchsbudget auf diesem Rechner. Die übliche Startdatei sieht einen größeren Maximalheap vor. Aus einem Abbruch folgt keine allgemeine Aussage dazu, ob ein Lauf mit mehr RAM erfolgreich wäre. Einen Eingriff in die jsprit-Planung erst in einer getrennten Messung gegen den unveränderten Stand auf demselben Netz prüfen.

**Getrennter Versuch C.** Die gleiche vorbereitete Netzdatei und identische Eingaben wie B verwenden. Als einzige zusätzliche Änderung im `CarrierRouter` statische Wege für denselben Fahrzeugtyp und dieselbe Richtung über alle Abfahrtszeiten teilen. MATSim Freight behält auf Netzen mit Änderungsereignissen die bisherigen 1.800 Sekunden pro Zeitintervall. QSim, Neuplanung, Fahrzeugtypen, Kostenfunktion, jsprit 1.8, Suchstrategie und Suchbudget bleiben unverändert. `PlanningCostTest` muss bei 48 Abfahrtszeiten einen Weg berechnen, Gegenrichtung und anderen Typ trennen und bei einer Geschwindigkeitsänderung den neuen Wert ab der Intervallgrenze verwenden. B und C nur auf demselben Zuschnitt vergleichen. Unterschiede von Zielfunktion, Tourenzahl, Dauer und unzugeteilten Aufträgen einzeln ausweisen.

**Beobachtung zur Qualität.** Die Rohaufträge sind in beiden Läufen bis auf 416 von 117.822 Linkzuordnungen gleich. Bei allen 416 sind beide Straßenlinks erhalten und am gleichen projizierten Punkt exakt gleich weit entfernt. Das betrifft 159 verschiedene Koordinaten und 187 von 390 Zustell-Carriern. Die Zahl der zusammengefassten Stopps steigt von 78.763 auf 78.786. Die Zuordnung zu den Versorgungsfahrten blieb bytegleich. Bei der Auswertung die 203 Carrier mit unveränderten Eingaben gesondert vergleichen. Vor einem späteren Konzeptvergleich Linkgleichstände deterministisch auflösen oder dieselbe vorberechnete Zuordnung verwenden. Diesen zusätzlichen Eingriff aus dem reinen Netzvergleich heraushalten.

**Dateien.** `hannover/demand/NetworkProcessor.java`, `hannover/HannoverPaths.java`, neue Aufbereitung und Tests unter `hannover/demand`, `hannover/demand/Router.java` und die verlinkte JSON-Datei.

**Bedienung heute.** Die JVM-Option `-Dhagrid.network.scenario=<absoluter JSON-Pfad>` aktiviert das Lesen der Netzparameter beim Start von Step A. Die Datei enthält `schemaVersion: 1` und die fünf Werte unter `network`. Ohne Option oder bei `reductionEnabled=false` bleibt das vollständige Netz aktiv. Alle übrigen Szenariowerte einschließlich Gebietswahl stammen bis Aufgabe 3 weiterhin aus dem aufrufenden Java-Programm. Der normale Beispielrunner setzt die Stadt Hannover. Für den Regionsvergleich den separaten [RegionRun](../../../runs/hannover/RegionRun.java) verwenden.

Die Quellen sind `input/hannover/network/car_network_filtered_V2.xml.gz` in EPSG:25832, die zugehörigen `car_network_filtered_V2_change_events.xml.gz`, die Regionsgrenze einschließlich Projektion in `geodata` und die Stammdepots in `hubs/KEP-hubs_v3.csv`. Wenn die Änderungsdatei im Eingabeordner fehlt, wird die bisherige gemeinsame Datei aus `hagrid-output/shared` herangezogen. Vor der ersten Verwendung deren Stand prüfen. Die Aufbereitung schreibt bei aktiver Wiederverwendung einen eigenen Ordner unter `hagrid-output/shared/regional-networks/<Prüfsumme>`. Änderungen am Ausgangsnetz, Ereignissen, Geodaten, Depotbestand, den vier Zufahrten oder Netzparametern erzeugen einen anderen Schlüssel. Beschädigte Treffer beenden den Start. Mit `reuseReducedNetwork=false` entsteht eine neue laufbezogene Aufbereitung. Das Manifest `network-reduction.json` und die zum Netz gehörenden Ereignisse im Netzwerkordner des Laufs zusammen mit dem Netz an Step B weitergeben.

**Reproduktion mit JDK 21, PowerShell 7 und Python ab 3.11.** Aus der Repository-Wurzel getrennte Versuchsverzeichnisse `$A`, `$B` und `$C` mit identischem `input/hannover` verwenden. Die gleiche Kennung `BASECASE_13052025_NETAB` hält die Zufallszahlen für Nachfrage und Zustellversuche konstant. Die gebauten HAGRID-JARs samt Abhängigkeiten je Stand im angegebenen Verzeichnis bereitstellen. A läuft ohne Reduktion mit der ursprünglichen Implementierung und leerer Step-A-Netzkonfiguration. Ohne vorbereiteten Netzcache enthält die Laufzeit auch die Aufbereitung. Für die Messung mit vorbereitetem Netz denselben geprüften Unterordner aus `shared/regional-networks` vor B und C bereitstellen. Die Befehle erzeugen GC-Protokolle. Die oben beschriebene Abbruchgrenze ist separat zu überwachen.

```powershell
$scenario = (Resolve-Path docs/superpowers/plans/2026-12-23-hagrid-scenario.example.json).Path
$originalJar = (Resolve-Path ./2312738/hagrid-1.0-SNAPSHOT.jar).Path
$jar = (Resolve-Path ./7697b6d/hagrid-1.0-SNAPSHOT.jar).Path
$staticJar = (Resolve-Path ./1af9611/hagrid-1.0-SNAPSHOT.jar).Path
$common = @('-Xmx12g', '-XX:ActiveProcessorCount=10', '-Dhagrid.routing.threads=8',
            '-Dhagrid.jsprit.seed=42', '-Djava.awt.headless=true')
java @common "-Dhagrid.pipeline.root=$A" "-Xlog:gc:file=original-gc.log" -cp $originalJar runs/hannover/RegionRun.java *> original.log
java @common "-Dhagrid.pipeline.root=$B" "-Dhagrid.network.scenario=$scenario" "-Xlog:gc:file=reduced-gc.log" -cp $jar runs/hannover/RegionRun.java *> reduced.log
java @common "-Dhagrid.pipeline.root=$C" "-Dhagrid.network.scenario=$scenario" "-Xlog:gc:file=static-gc.log" -cp $staticJar runs/hannover/RegionRun.java *> static.log
$run = 'hagrid-output/BASECASE_13052025_NETAB'
python runs/hannover/compare_networks.py "$A/$run" "$B/$run" --partial-logs original.log reduced.log
python runs/hannover/compare_networks.py "$B/$run" "$C/$run" --partial-logs reduced.log static.log
python runs/hannover/compare_networks.py "$C/$run"
```

Nach zwei erfolgreichen Läufen die Option `--partial-logs` mitsamt den Logpfaden weglassen. [Die Auswertung](../../../runs/hannover/compare_networks.py) kontrolliert dann in beiden XML-Plänen die vollständige Bedienung je Service, Mengenbilanz, Linkfolgen, Zeitfenster und Rückkehr. Mit einem Laufverzeichnis prüft sie einen einzelnen fertigen Plan. Die Länge zählt je Fahrt Zwischenlinks und Ziel, der Ausgangslink wird nicht doppelt gezählt. Bei Teilständen enthält `last_iteration` den letzten jsprit-Stand vor der Kandidatenauswahl. `matsim_tour_conversions` zählt die anschließend erstellten MATSim-Touren einschließlich eventuell verworfener Kandidaten. `tour_s` umfasst die gesamte Zeit von Abfahrt bis Rückkehr, `worker_s` summiert parallele Rechenzeiten und kann die reale Wartezeit übersteigen. Kostenscores enthalten Strafwerte und sind keine Eurobeträge.

**Schnittstellen.** Der Abschnitt `network` gilt für alle Varianten. Bei ausgeschalteter Reduktion bleiben die bisherigen Eingaben aktiv. Das Netz für die Radzustellung erhält in Aufgabe 1 einen eigenen Puffer von 3 km **zusätzlich** zur Vereinigung der Bediengebiete aller aktiven Mikrohubs. Das Fahrstreckenlimit aus den Regeln bleibt unverändert. Zugangswege, Rückwege und gegebenenfalls größere Umfahrungen am vollständigen Radnetz nachweisen.

- [x] Vorabtest mit einer gerichteten Einfahrt außerhalb des Polygons, anderem Rückweg, isolierter Komponente, gemischtem Änderungsereignis, unbekannter Link-ID und fehlerhafter Konfiguration schreiben. Fehler beim Netzladen beenden die Planung sofort.
- [x] Regionsgeometrie in Metern puffern, gerichteten Kern und Anschlüsse auf dem Ausgangsnetz bestimmen, bei Bedarf Verbindungen in beide Richtungen erhalten. Ein fehlender Pflichtanschluss beendet den Lauf.
- [x] Netz und gefilterte Änderungen gemeinsam und nach Eingaben getrennt wiederverwenden. Bei geänderten Daten oder Regeln neu aufbauen. Alte Touren aus anderen Netzen ausschließen. Der Step-B-Pfad verweist für reduzierte Netze auf die laufbezogenen Änderungen.
- [x] A und B in frischen JVMs mit gleicher Nachfrage, Lauf-ID, Flotte, Arbeitszahl, jsprit-Seed und Iterationszahl ohne Tourencache messen. Erstaufbereitung separat messen. Beide Läufe erreichten die Speichergrenze. Für beide nur die gemeinsam abgeschlossenen Carrier vergleichen.
- [x] Statische Wege getrennt testen und C mit bytegleichen Planungsdaten wie B messen.
- [ ] Vor einer allgemeinen Aktivierung des Zuschnitts die Linkgleichstände reproduzierbar auflösen. Vollständige Strecken, Zeitfenster und Touren beider Netze bei gleicher Wegberechnung vergleichen. Die dynamische Prüfung mit den regionalen QSim-Eingaben steht aus.

Die Pfade beginnen unter `hagrid/simulation/src/main/java/hagrid/`, Testpfade unter `hagrid/simulation/src/test/java/hagrid/`. Neue Klassen sind jeweils als neu bezeichnet. Für jede Aufgabe zuerst den genannten Test gegen den Ausgangsstand ausführen, die konkrete Verletzung festhalten, dann die Änderung isoliert prüfen. Vor dem nächsten Schritt jeweils die geprüften Dateien in einem eigenen lokalen Commit sichern. Für die spätere Ausführung mit JDK 21 aus der Repository-Wurzel gilt dieses PowerShell-Schema.

```powershell
$maven = "$HOME/.m2/wrapper/dists/apache-maven-3.9.8/af622e91/bin/mvn.cmd"
function Invoke-HagridChecks([string]$Tests) {
    & $maven -B -ntp -pl hagrid/simulation -am "-Dtest=$Tests" '-Dsurefire.failIfNoSpecifiedTests=false' test
    if ($LASTEXITCODE -ne 0) { throw "HAGRID checks failed" }
}
```

Der lokale Maven-Pfad stammt aus dem bisherigen Build. Bei anderer Installation `mvn.cmd` verwenden. Jeweils die tatsächlich gelaufenen Testklassen in `hagrid/simulation/target/surefire-reports` prüfen, damit ein leerer Testfilter nicht als Erfolg gilt.

### 1 · Ein Rad fährt nachweislich auf dem Radnetz

#### Quelle und Import der Fahrradlinks

**Empfehlung nach dem Importversuch.** Das gerichtete Netz zunächst mit dem [OsmBicycleReader aus MATSim 2025.0](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/osm/src/main/java/org/matsim/contrib/osm/networkReader/OsmBicycleReader.java) aus dem eingefrorenen OSM-Stand ableiten und die Zugangsregeln auf jede Richtung anwenden. **Eclipse SUMO 1.25.0** mit demselben OSM-Stand als unabhängige Kontrolle für Spuren und Fahrbeziehungen verwenden. Der direkte Import vermeidet die beobachteten Verluste beim Konvertieren. Die Vorlage aus [eqasim-bs](https://github.com/TUBS-IVS/eqasim-bs/blob/79354ad6c/matsim/scenario/supply/osm.py) nutzt im hier geprüften Stand `79354ad6c` die Stufe `matsim/scenario/supply/osm.py` mit `pt2matsim.run.Osm2MultimodalNetwork`. Das ist ein weiterer Vergleichsweg. Die Wiederverwendung einer dort bereits fertigen SUMO-Konvertierung ist nicht belegt.

1. Einen mit dem Nachfragejahr verträglichen OSM-Ausschnitt der Region einschließlich Puffer, vollständiger Wege und Abbiegerelationen suchen. Datum, Lizenz, Quelle, Prüfsumme, gewählte Grenzen und Werkzeugversionen protokollieren. Der lokal verfügbare Niedersachsen-Auszug vom 01.01.2026 eignet sich für einen Importversuch. Er ist zeitlich vom Nachfragetag 13.05.2025 zu unterscheiden.
2. Das tatsächlich aufgerufene `netconvert --version` und die Typdateien aus derselben Installation prüfen. Den Versuch mit `--type-files osmNetconvert.typ.xml,osmNetconvertBicycle.typ.xml --osm.bike-access --osm.lane-access --osm.all-attributes --output.original-names --proj.utm --offset.disable-normalization` beginnen. Keine geschätzten Radwege aktivieren. Vor Übernahme die effektive Projektion und den Netzversatz prüfen, genau einmal nach EPSG:25832 transformieren. Die [SUMO-Dokumentation zum OSM-Import](https://sumo.dlr.de/docs/Networks/Import/OpenStreetMap.html) und [Version 1.25.0](https://pypi.org/project/eclipse-sumo/1.25.0/) bilden die Referenz.
3. Die [MATSim-Konvertierung aus SUMO](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/sumo/src/main/java/org/matsim/contrib/sumo/SumoNetworkConverter.java) und den direkten OSM-Import gegen dieselben gerichteten Testfälle prüfen. Der [BicycleOsmNetworkReaderV2](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/network/BicycleOsmNetworkReaderV2.java) ist bereits 2025.0 als veraltet markiert und verweist auf den getesteten `OsmBicycleReader`. Dieser übernimmt unter anderem Oberflächen und Gegenrichtungen. Er speichert `bicycle` auch als Attribut. Die erlaubten Modi allein garantieren hier keine lokale Freigabe.
4. Pro Fahrtrichtung erlaubte SUMO-Spuren und tatsächlich verbundene Fahrbeziehungen gegen OSM prüfen. Aus den geprüften Kanten ein eigenes Lastenradnetz mit stabiler Zuordnung zu den OSM-Wegen und SUMO-Kanten ableiten. Nur zulässige Wege übernehmen. Bei privater Zufahrt, Treppen, Schiebestrecken, Pollern, Breiten und zeitabhängigen Einschränkungen explizite Regeln vorsehen und ungeklärte Fälle ausweisen. Die freie Geschwindigkeit einer Kfz-Spur ist keine Lastenradgeschwindigkeit.
5. Zuerst eine kleine Strecke durch Hannover prüfen. Abweichungen zwischen Quelle, SUMO, MATSim und QSim je Richtung ausgeben, einschließlich Längen, Rückwegen und verlorenen Verbindungen. Bei vertretbarer Abdeckung den gleichen Aufbau für alle vorgesehenen Radgebiete wiederholen und erst dann auf Bediengebiete plus 3 km zuschneiden. Prüfen, dass Netzpuffer und Tourenreichweite unabhängig einstellbar bleiben.

**Erster Versuch mit sieben Prüffällen.** SUMO 1.25.0 und der unveränderte MATSim-Importer 2025.0 wurden mit einem künstlichen Netz mit neun Knoten geprüft. Ein Radweg und das Fahrradverbot einer Wohnstraße blieben erhalten. Ein einseitiger Weg ohne Gegenfreigabe blieb einseitig und die Treppe entfiel. Bei `oneway=yes` mit `oneway:bicycle=no` wurde die von SUMO nur für Räder zugelassene Gegenrichtung im MATSim-XML zu `car`. Der Import übersprang den Fußweg mit `bicycle=yes`. Einen privaten Pfad führten beide als radtauglich, obwohl SUMO das Attribut `access=private` mitlieferte. Diese drei Fehlerfälle sperren die ungeprüfte Übernahme. Der Test belegt noch keine Überlegenheit eines Importwegs im Regionalnetz.

**Praxistest Hannover-Mitte.** 8.026 OSM-Wege mit `highway` und erstem Knoten in 9,71–9,76° Ost und 52,36–52,39° Nord, mit zugehörigen Knoten, ohne Abbiegerelationen. Quelle © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright), Auszug `niedersachsen-260101.osm.pbf`. SUMO mit den genannten Schaltern und `--no-internal-links`, anschließend `SumoNetworkConverter --from-crs EPSG:32632 --to-crs EPSG:25832`. Der direkte Reader erhielt die gleichen Eingaben im PBF-Format. Die Messung betrachtet importierte gerichtete Abschnitte. Unterschiede der Segmentierung und der Bereinigung am Rand verhindern einen direkten Vergleich der Netzlänge oder vollständigen Erreichbarkeit.

| Prüffall | SUMO 1.25.0 | Nach Standardkonvertierung in MATSim 2025.0 | MATSim 2025.0 direkt aus OSM |
|---|---:|---:|---:|
| Für Rad freigegebene gerichtete Links | 15.661 | 4.979, davon 4.913 mit gleicher SUMO-ID bereits freigegeben | 25.380 |
| Gegenrichtung bei `oneway=yes` und `oneway:bicycle=no` | 294 | 83 | 294 |
| Freigegebener Fußweg mit `bicycle=yes/designated` | 525 | 0 | 506 |
| Trotz `bicycle=no` mit Radmodus | 2 | 2 | 668 |
| `access=private` mit Radmodus, gesondert prüfen | 1.227 | 266 | 1.447 |

Für SUMO und dessen Konvertierung nach derselben Kanten-ID vergleichen und die Spurberechtigungen `allow` und `disallow` auswerten. Im direkten Reader die OSM-Tags beim Linkaufbau mitführen und auch generierte Rückrichtungen nachträglich prüfen. Erst nach Richtungs-, Zugangs- und Erreichbarkeitsprüfung `cargobike` freigeben. Die Zahlen messen Importverhalten. Sie reichen für eine Freigabe des gesamten Radnetzes noch nicht aus.

**Dateien**

Neu in `core/routing/` sind `ModeNetworks.java` und `ModeRoutingContext.java`. Zu ändern in `hannover/demand/` sind `NetworkProcessor.java`, `CarrierVehicleFactory.java`, `CarrierRouter.java` und `Router.java`. Hinzu kommen `hannover/HannoverPaths.java`, `core/simulation/HAGRIDScenarioBuilder.java` und `HAGRIDSimulationConfig.java`. Neuer Test in `core/simulation/CargoBikeNetworkTest.java`.

- [ ] **Erst den kleinsten vollständigen Fall bauen.** `bikeShortcutSurvivesJspritXmlAndQSim()` legt zwei gerichtete Schleifen mit getrennten Hin- und Rückwegen an. Eine kurze reine Autokante konkurriert mit einem längeren Radweg. Einen Rad- und einen Van-Carrier von Hand anlegen. Ein zweiter Test macht den Radweg in Gegenrichtung unpassierbar. Der heutige Autopfad muss den ersten Test scheitern lassen.
- [ ] **Netzvertrag herstellen.** `ModeNetworks.forMode(String mode)` liefert einen `ModeRoutingContext` mit Routingnetz, zulässigen Service-Links und Netzkennung. `ModeNetworks.simulationNetwork()` liefert das gemeinsame Netz. Aus einer konsistenten multimodalen Quelle die Modusnetze ableiten. Bei getrennten Dateien einmalig eine stabile ID-Zuordnung herstellen. Gleiche Kanten nur bei übereinstimmender Geometrie, Richtung und kompatiblen Attributen zusammenführen. Bei baulich getrenntem Radweg und Fahrbahn getrennte Kanten und Kapazitäten verwenden. Eine gemeinsam genutzte Straße nur einmal in QSim führen. Ungeklärte ID-Konflikte ablehnen. Straßenbezogene Änderungsereignisse und vorhandene Auto-IDs erhalten. Radgeschwindigkeit durch Link und Fahrzeug begrenzen.
- [ ] **Rad und Van vollständig trennen.** Ein Carrier hat genau einen MATSim-Modus, `car` oder `cargobike`. Der bestehende Alias `bike` und benutzerdefinierte Varianten wie `50_bike` erzeugen Radtypen mit passendem Skill `cargoBike`. Keine gemeinsam genutzten Fahrzeugtypen nachträglich umschalten. Kundenlink, Heimatlink, VRP-Netz, Kosten und alle Routenkanten stammen aus demselben Modus. Das QSim-Netz enthält alle referenzierten Links. Basisszenarien laden nur benötigte Netze.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'CargoBikeNetworkTest,NetworkBasedTransportCostsGuardTest,RoutingIntegrityTest'`. Bei einer Fahrt über einen reinen Radlink muss dessen ID im gerouteten Plan, nach XML-Rücklesen und in einem echten QSim-Linkereignis des Rads vorkommen. Kein Van darf ihn nutzen. Zusätzlich reine Van-Konfiguration ohne Raddatei, kollidierende IDs und fehlenden Rückweg prüfen. Erst nach diesem Nachweis die Paketlogik anbinden.

### 2 · Netz, Kosten und Neuplanung konsistent halten

**Dateien**

`core/routing/ZoneBasedTransportCostsFactory.java`, `ZoneBasedTransportCosts.java`, `RoutingSolutions.java`, `core/simulation/CarrierVehicleReRouter.java`, `ReplanningStrategies.java`, `HAGRIDSimulationModule.java` und `hannover/demand/Router.java`. Zu ergänzen in `core/simulation/CarrierVehicleReRouterRegressionTest.java` und `core/routing/RoutingCacheRegressionTest.java`.

- [ ] **Fehlleitung reproduzieren.** `bikeModeSurvivesReplanning(boolean zoneCaching)` erzwingt beide Neuplanungswege mit und ohne Zonen und prüft die tatsächliche Moduswahl. `changedBikeNetworkInvalidatesRoute()` ändert bei gleicher Link-ID die Freigabe. Prüfen, dass ein alter Plan verworfen wird.
- [ ] **Einen Zugriffspunkt verwenden.** `ModeRoutingContext.costs()` liefert die zu den Moduslinks passenden `VRPTransportCosts`. Für die erste Version auf dem Radnetz exakte Netzzeiten verwenden, auch wenn Auto-Zonencaching eingeschaltet ist. Den Zonenschätzer fürs Rad erst nach eigenem Genauigkeitsvergleich freischalten. Den zeitverschiebenden MATSim-Rerouter ebenfalls mit modalen Netzen versorgen. Bleibt ein Kandidat unvollständig, nur einen erneut vollständig geprüften Plan desselben Modus verwenden.
- [ ] **Zeit und Speicher begrenzen.** Netz und unveränderliche Vorverarbeitung je aktivem Modus und Lauf teilen. Den vorhandenen Worker-Pool wiederverwenden. Keinen Graphen je Hub erzeugen. Cache-Schlüssel um Modus, Netzinhaltskennung, Kostenmodell, Quelle, Zielhub, Freigabe, Schicht, Fahrzeug- und Flottengrenzen ergänzen. Auch Treffer gegen die aktuellen Jobs und Linkfreigaben prüfen.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'CarrierVehicleReRouterRegressionTest,RoutingCacheRegressionTest,ParallelRoutingTest,CargoBikeNetworkTest'`. Erzwungene Neuplanung, kalter und warmer Cache sowie ein und mehrere Worker müssen zulässige Wege und identische Auftragsmengen liefern. Fehlende Radkosten führen zu einer Fehlermeldung samt Carrier und Modus.

### 3 · Eine Szenariodatei einlesen und die Paketherkunft erhalten

**Dateien**

Neu in `hannover/pipeline/` sind `ScenarioFile.java` und `ScenarioFileLoader.java`. Die erste Klasse beschreibt die versionierte Dateistruktur mit typisierten Einträgen für Standorte, Transportketten und Stufen. Die zweite liest und prüft die Datei und übersetzt jede aktive Variante in die vorhandene Laufkonfiguration. Neu in `core/` sind `CargoBikeConfig.java`, `MicroHub.java` und `MicroHubRule.java` für die aufgelösten fachlichen Angaben.

Zu ändern sind `hannover/HAGRID2MATSimPipelineRunner.java`, `hannover/pipeline/ScenarioConfig.java`, `ScenarioRunner.java`, `hannover/util/SimulationBatGenerator.java`, `core/HagridConfig.java`, `core/util/Delivery.java`, `WeightGenerator.java` und in `hannover/demand/` die Klassen `LogisticsDataProcessor.java`, `ParcelCounts.java`, `DemandProcessor.java`, `DeliveryGenerator.java` und `CarrierGenerator.java`. Den Einstieg in `runs/hannover/run_stepA_v2dev.bat` ab Repository-Wurzel um die Argumentübergabe erweitern. Tests in `hannover/pipeline/ScenarioFileLoaderTest.java` (neu), `ScenarioConfigTest.java` und `hannover/demand/WhiteLabelDemandTest.java`.

- [ ] **Vier Varianten aus einer Datei testen.** `resolvesSameChainForSingleAndPooledOperators()` prüft die vier Varianten aus dem Beispiel. A und B haben keine Radflotte. C ergibt die Quellen Anderten und Langenhagen und je ein Rad. D ergibt einmal Anderten und zwei Räder. `unusedBikeDataIsNotRequiredForBasecase()` startet A ohne Radnetz. `unknownTypeNeverStartsBasecase()` und `unknownVariantNeverStartsSweep()` prüfen den Abbruch ohne veröffentlichte Dateien.
- [ ] **Laden und prüfen.** `ScenarioFileLoader.read(Path file)` liefert ein `ScenarioFile`. Jackson mit strikter Prüfung doppelter Schlüssel, unbekannter Felder, Datentypen und überzähliger Eingaben verwenden. Nur `schemaVersion=1` akzeptieren. Varianten-, Standort-, Ketten- und Stufen-IDs sind stabile Schlüssel. Listen der aktiven Varianten und Stufen dürfen keine Duplikate enthalten. Zeiten in `HH:mm` prüfen, Mengen und Kosten auf zulässige Werte prüfen. Ein Fehler benennt z. B. `chains.bike_mitte.stages[0].toSite` und die unbekannte ID.
- [ ] **Varianten auflösen.** `ScenarioFileLoader.resolve(ScenarioFile file)` liefert ein `ResolvedExperiment` (Record in `ScenarioFileLoader`) mit den ausgewählten `ScenarioConfig`-Instanzen in der angegebenen Reihenfolge und den gemeinsamen `SimulationBatGenerator.SimulationSettings`. Den vorhandenen `ScenarioConfig.Builder` mit `cargoBike(CargoBikeConfig)` und `comparisonSeed(long)` ergänzen. Das bisherige Basiskonzept wird einmalig aus der Variante abgeleitet. Intern die bestehende White-Label-Konfiguration wiederverwenden. Bei deaktivierter Bündelung sind Hub und Gebühr der Gruppe wirkungslos. Keine neue Enumeration für jede Kombination anlegen.
- [ ] **Quellen und Transportstufen prüfen.** Alle Referenzen innerhalb der Datei auflösen. Für aktive Kombinationen außerdem Stammdaten, Gebiet, Fahrzeuge und Netze prüfen. Eine gültige Kette in Version 1 hat einen Straßenzubringer zum Mikrohub und anschließend genau eine Radzustellung ab diesem Standort. Unbekannte Betreiber, widersprüchliche Quellen, fehlende Fahrzeuge, unerreichbare Anschlüsse, ungültige Zeitsprünge oder Zyklen verhindern den Start. Für die Zeitprüfung muss bereits `unloadBy + handlingSeconds ≤ releaseAt` gelten. Für A und B keine Radressourcen einlesen.
- [ ] **Ein Startweg für beide Stufen.** `--scenario <Pfad>` übergibt die aufgelösten Varianten an `HAGRID.run(...)` und die Simulationswerte an `SimulationBatGenerator.generate(...)`. Die Einstellungen der Datei gelten durchgängig für Step A und Step B. Den Dateipfad vor einem eventuellen Verzeichniswechsel im Startskript auflösen. Für konfigurierbare Werte ohne explizite Angabe die dokumentierten Standardwerte zusammen mit der aufgelösten Variante speichern. Keine versteckten Überschreibungen durch das bisherige Java-Beispiel. Der bestehende Aufruf ohne Szenarioargument bleibt erhalten. `--validate-only` benötigt eine Datei, führt die Prüfungen aus und beendet den Prozess vor der Planung. Pfade mit Leerzeichen und den Fall einer fehlenden Datei testen.
- [ ] **Gleiche Ausgangsdaten sichern.** `poolingRetainsProviderEligibility()` verwendet vier DHL-B2B-, sechs Hermes-B2C- und drei UPS-B2C-Pakete am selben Stopp. Nur DHL ist in diesem Test für das Rad zugelassen. Bei DHL und Hermes im Verbund müssen vier Radkandidaten, sechs weitere `wl`-Pakete und drei UPS-Pakete entstehen. `configOrderAndTagDoNotChangeDemand()` vertauscht die Reihenfolge der JSON-Schlüssel und ändert den Tag bei gleichem Vergleichs-Seed.
- [ ] **Paketidentität vor der Bündelung bewahren.** Pro Eingabestopp, Herkunftsanbieter und Segment die Mengen separat lesen, dann den Betreiber abbilden. Bei Bedarf kompakte Bereiche mit stabilem Paketindex statt eines neuen Objekts pro Paket verwenden. `wl_tag` ist weiter nur Prüfsumme. Vergleichsläufe ziehen Gewichte und Zufallszahlen stabil nach Datum, Stopp, ursprünglichem Anbieter, Segment, Paketindex und Verwendungszweck. Legacy-Seeds bleiben ohne expliziten Vergleichs-Seed erhalten.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'ScenarioFileLoaderTest,ScenarioConfigTest,WhiteLabelDemandTest,ScenarioConceptStartStringTest,RunOutputCollisionTest'`. Zusätzlich `oneFileReachesBothStages()` gegen die erzeugten MATSim-Startargumente prüfen. Pro Lauf die effektiven Einstellungen, Eingangsdaten und Netzkennungen sichern. Bei Namenskollision mit abweichenden Einstellungen den bestehenden Lauf schützen. Ein geänderter Hub oder eine geänderte Kette darf keinen alten Plan aus dem Cache übernehmen.

### 4 · Regelbasierte Zuteilung und begrenzte Radflotte

**Dateien**

Neu in `hannover/demand/` sind `MicroHubAllocator.java`, `AllocationPlan.java` und `CargoBikeRangeConstraint.java`. Zu ändern in diesem Paket sind `CarrierGenerator.java`, `CarrierVehicleFactory.java`, `CarrierServiceMerger.java`, `Router.java`. Dazu `core/routing/HAGRIDRouterUtils.java`, `RoutingSolutions.java`, `core/simulation/CarrierVehicleReRouter.java`. Neue Tests in `hannover/demand/MicroHubAllocatorTest.java` und `CargoBikeTourTest.java`.

- [ ] **Grenzfall aufbauen.** `sharedCapacityIsReservedOnce()` gibt zwei Betreibern zusammen fünf geeignete Pakete für vier freie Plätze. Exakt vier gehen aufs Rad und eines mit Grund `HUB_CAPACITY` in die Van-Reserve. Eingabereihenfolge und Workerzahl ändern das Ergebnis nicht. Separat einen nahen Kunden auf der anderen Flussseite mit zu langem Radweg und einen erreichbaren Kunden ohne Rückweg prüfen.
- [ ] **Zulassung vor dem Carrier-Merge umsetzen.** `MicroHubAllocator.allocate(List<Delivery> deliveries, CargoBikeConfig config, ModeRoutingContext bike)` liefert einen `AllocationPlan` mit Radaufträgen, regulären Van-Aufträgen, Reserve einschließlich Grund und Mengen je Quelle. Anbieter, Betreiber, Segment, Zustellart, Einzelgewicht und zulässige Andienung prüfen. Der kürzeste gerichtete Weg in Metern vom Radanschluss zum Kunden und zurück muss jeweils innerhalb von `maxOneWayM` liegen. Zusätzlich eine mögliche Rückkehr innerhalb der Schicht prüfen. Für reine Erreichbarkeit je Hub eine begrenzte Vorwärts- und Rückwärtssuche über die relevanten Kundenlinks verwenden. Keine vollständige Distanzmatrix.
- [ ] **Eindeutige Vergabe festlegen.** Als erste Regel die niedrigere Prioritätszahl zuerst verwenden, danach kürzere Hin- und Rückstrecke, Hub-ID, Ketten-ID und stabile Paket-ID. Im Konflikt den nächsten zulässigen Hub versuchen, sonst die Reserve. Standortplätze über Betreiber hinweg einmal abbuchen. Die Priorität ist als Versuchseinstellung auszuweisen. Das Zuordnungsprotokoll nennt Ursprung, Betreiber, Hub, genutzten Modus und bei Reserve einen Grund wie `OUT_OF_RANGE`, `NO_RETURN_PATH`, `PARCEL_WEIGHT`, `HUB_CAPACITY` oder `FLEET_CAPACITY`. Reguläre Van-Zustellung und ausgeschöpfte Radkapazität getrennt zählen.
- [ ] **Reale Flotte und Lasten einhalten.** Carrier nach Betreiber, Quelle, Mikrohub, Stufe, Modus und Welle gruppieren. `FleetSize.FINITE` mit eindeutiger Fahrzeug-ID je Rad und Zubringer. Eine Fahrt pro Fahrzeug in der ersten Welle. Die derzeitige Kapazität ist eine Paketanzahl. `eligibility.maxParcelKg` begrenzt das Einzelpaket. Falls eine Gesamtnutzlast in kg angegeben ist, diese als zusätzliche harte Bedingung über die tatsächlichen Gewichte prüfen. Der aktuelle Freight-Adapter bildet Paketanzahl über Dimension 0 ab. Gewichte niemals als Paketanzahl behandeln. Immer zulässige Paketanzahl, effektive Tourlänge einschließlich Rückfahrt, Zeitfenster und Gewichte nach jsprit und nach Neuplanung nachprüfen.
- [ ] **Zusammenlegung absichern.** Ein `carrierMode` an einem Service bezeichnet heute zum Teil die Zustellart. Den Transportmodus getrennt führen. Nur kompatible Stopps am selben Netzanschluss und mit vereinbaren Zeitfenstern zusammenlegen. Die Schnittmenge der Zeitfenster, Gewichte, ursprünglichen Pakete und Segmente erhalten. Ein Radauftrag mit 24 Paketen bei 23 Plätzen muss aufgeteilt oder der Überhang vor der finalen Planung der Reserve zugeordnet werden.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'MicroHubAllocatorTest,CargoBikeTourTest,CarrierServiceMergerSplitTest,RoutingRegressionTest'`. Zusätzlich `oneWayLimitDoesNotReplaceTourLimit()`, `overweightParcelGoesToVan()` und `smallCarriersNeverMergeAcrossHubs()`. Kein Radplan darf durch die bisher unbegrenzte Van-Flotte künstlich weitere Räder erhalten.

### 5 · Zubringer aus der festen Quelle und Mengenbilanz

**Dateien**

Neu in `hannover/demand/` sind `MicroHubFeederGenerator.java` und `ParcelFlowBalance.java`. Zu ändern in diesem Paket sind `SupplyCarrierGenerator.java`, `CarrierGenerator.java`, `CarrierRouter.java`, dazu `hannover/pipeline/PipelineExecutor.java` und `core/WhiteLabelStage.java`. Tests in `hannover/demand/MicroHubSupplyTest.java` und `WhiteLabelSupplyTest.java`.

- [ ] **Abrechnung vorgeben.** `directGatewayDoesNotDoubleSupply()` bekommt 100 gepoolte Pakete. 30 gehen direkt vom Gateway zum Mikrohub, 70 zum Zustelldepot. Erwartet werden 100 im Eingang, 70 im bisherigen Transfer, 30 auf dem eigenen Zubringer und 100 letzte Zustellungen. `viaDepotFeedsFromThatDepot()` nimmt stattdessen das Zustelldepot als Quelle. Jetzt gehen 100 im Transfer zum Depot und 30 davon weiter. Bei 0,125 EUR pro White-Label-Paket und beispielhaft 0,10 EUR pro Mikrohub-Paket kosten beide Umschläge zusammen 15,50 EUR in beiden Varianten.
- [ ] **Reihenfolge für aktive Radläufe ändern.** In allen Einstiegspunkten dieselbe Reihenfolge nutzen. Nach der Nachfrage kommen Zuteilung, Radservices und Zusammenlegung, Radplanung, endgültige Aufteilung auf Van und Rad, Bildung der Van-Touren und der Versorgung sowie Prüfung der gesamten Kette. Radpläne im abschließenden Router nicht erneut mit Autokosten bearbeiten. Ein Lauf mit `runRouting(false)` darf nur eine ausdrücklich vorläufige Zuteilung exportieren. Keine ungeprüfte Variante als fertigen MATSim-Lauf ausgeben.
- [ ] **Reserve begrenzen.** Schon vor dem Routing abgewiesene Pakete mit Entscheidung und Grund erfassen. Bleibt ein Rad-Carrier trotz gültiger Eingaben ohne vollständigen Plan, als konservative erste Regel die betroffene Hub-Betreiber-Welle einmal gesammelt zur Van-Reserve verschieben und die Versorgung aus der neuen Aufteilung ableiten. Die Menge separat als `BIKE_PLAN_INFEASIBLE` melden und im Bericht von einem regulär fahrbaren Radplan unterscheiden. Ein erfolgloser Suchlauf beweist keine generelle Unmöglichkeit. Keine automatischen Wiederholungsschleifen. Fehlende Ressourcen, technische Fehler, unmögliche Zubringertouren oder auch per Van nicht zustellbare Mengen brechen den Lauf mit Diagnose ab. Ein Lauf mit null Radpaketen muss als solcher sichtbar bleiben.
- [ ] **Versorgung erzeugen.** `MicroHubFeederGenerator.create(AllocationPlan plan)` erzeugt eigene Straßen-Carrier mit `supplyStage=microhub_feeder`, `sourceId`, `destinationHub`, `operator` und Welle. Leere Hubpaare erzeugen keine Fahrten. Die bisherige Richtungsaufteilung bleibt auf den externen Eingang begrenzt. Der neue Zubringer startet am Straßenlink seiner festen Quelle und kehrt dorthin zurück. Seine Flotte, Kapazität und Kosten getrennt von den Zustell-Vans führen.
- [ ] **Herkunft sichern.** `ParcelFlowBalance.verify(Carriers deliveries, Carriers supply, AllocationPlan plan)` prüft Mengen pro Quelle, Hub, Betreiber und Segment sowie den eindeutigen letzten Auftrag je Ursprungspaket. Die zugehörigen Mengen in der normalen Depotversorgung mitführen. Bei konventionellen Betreibern die Verfügbarkeit für die tatsächlich genutzte Quelle explizit planen. Eine frei gewählte frühe oder späte Schicht reicht bei abhängiger Radbelieferung nicht. Unbeteiligte Betreiber behalten ihre bisherigen Schichten.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'MicroHubSupplyTest,WhiteLabelSupplyTest,WhiteLabelDemandTest'`. Die Bilanz vor und nach XML sowie nach einer Reserve-Umbuchung vergleichen. Absichtlich eine Doppelbuchung bei identisch bleibender Gesamtzahl einschleusen und anhand der Herkunft erkennen.

### 6 · Übergaben in QSim, Datenexport und Auswertung

**Dateien**

Neu in `core/simulation/` ist `MicroHubTiming.java`. Zu ergänzen in diesem Paket sind `WhiteLabelTiming.java`, `HAGRIDSimulationModule.java`, `HAGRIDScenarioBuilder.java`, `ReplanningStrategies.java`, `ScoringFunctions.java` und `RunMetadataWriter.java`. Dazu `core/analysis/FreightEventHandler.java`, `DashboardGenerator.java`, `hannover/pipeline/PipelineStatistics.java`, `ScenarioSummaryWriter.java` sowie unter `hagrid/simulation/src/hagrid_output_analysis/` die Dateien `parsers.py`, `utils.py` und `tests/test_utils.py`. Neuer Test in `core/simulation/MicroHubTimingTest.java`.

- [ ] **Zeitfehler gezielt erzeugen.** `lastFeederControlsBikeRelease()` lässt zwei Fahrzeuge um 08:10 und 08:15 Uhr entladen. 900 Sekunden Umschlag erlauben 08:30 Uhr. 08:29:59 Uhr ist zu früh. Fehlendes Entladeende, zu später Eingang an der Quelle oder eine fehlende geplante Radtour machen die Iteration ungültig. Eine spätere, schichtkonforme Zubringerrückkehr ist zulässig.
- [ ] **Plan und Ereignisse verbinden.** Pro Quelle, Hub, Betreiber und Welle die erwarteten Services und Mengen aus dem XML ableiten. Tourbeginn, Ende der relevanten Entlade-Services und Rückkehr anhand von Carrier-, Tour- und Service-ID zuordnen. Zeitpunkte über `serviceDayOffset` auf denselben Zustelltag beziehen. Alle erwarteten Ereignisse genau einmal verlangen, Zustand je Iteration zurücksetzen und Verstöße mit IDs, Zeitgrenze, Istzeit und Menge melden. Bei der Neuplanung die festen Abfahrten und Routen der Zubringer beibehalten. Für Rad-Neuplanung nur gültige, zeitlich freigegebene Kandidaten akzeptieren.
- [ ] **Ergebnisvertrag festlegen.** Pro Lauf eine maschinenlesbare Szenariobeschreibung mit effektiven Einstellungen, Eingangsdaten, Seed, Status und Gründen speichern. Je Hub und Betreiber Eingangsmenge, Entladeende, Freigabe, Reservemenge nach Grund, B2B/B2C, Auslastung und Kosten ausgeben. Fahrzeugtyp und Stufe aus Planattributen und Fahrzeugzuordnung lesen. Nur für alte Ergebnisse ID-Heuristiken verwenden. Ein Mikrohubstopp ist keine Kundenzustellung. Den Typ `ct_cep_50_bike` in Java und Python gleich klassifizieren. Kosten je ursächlichem Vorgang einmal erfassen und mit der bestehenden Score-Ausgabe abgleichen.
- [ ] **Prüfen mit** `Invoke-HagridChecks 'MicroHubTimingTest,WhiteLabelTimingTest,RunMetadataWriterTest,RoutingIntegrityTest'` sowie `python -m pytest hagrid/simulation/src/hagrid_output_analysis/tests`. Bei einem Ereignissatz müssen Java, Python und Szenariobericht dieselbe Paketmenge, Radfahrzeugzahl und Zubringerzahl ausgeben. Ein Abbruch darf keinen erfolgreichen Laufmarker hinterlassen.

### 7 · Vergleichsläufe und Freigabe für Hannover

**Dateien**

`hannover/HAGRID2MATSimPipelineRunner.java`, `hannover/pipeline/CONFIG_OPTIONS.md`, neu `runs/hannover/cargobike-microhubs.md` ab Repository-Wurzel und `hannover/pipeline/CargoBikeScenarioTest.java` unter den Tests. Die kleinen Netz- und Nachfragebeispiele gehören in reproduzierbare Testdaten. Reale Eingabedateien getrennt halten.

- [ ] **Klein anfangen.** `runsAllFourVariantsWithIdenticalDemand()` lädt die [Beispieldatei](2026-12-23-hagrid-scenario.example.json) mit allen vier aktiven Varianten und kontrolliert identische Eingabepakete. Ein ergänzender kleiner Fall enthält zwei sich überschneidende Mikrohubgebiete, einen unbeteiligten Betreiber, eine Radabkürzung, eine reine Auto-Abkürzung, einen unerreichbaren Stopp und einen Kapazitätsüberhang. Je Variante Carrier schreiben, erneut einlesen und mit Neuplanung simulieren. Stufen und Netzwege anhand der Ereignisse belegen.
- [ ] **Regression prüfen.** `Invoke-HagridChecks 'hagrid/**/*Test'` und vor einer späteren Veröffentlichung den vollständigen Reaktor mit `& $maven -B -ntp -pl hagrid/simulation -am test` prüfen. Der Ausgangsstand hat 391 HAGRID-Tests. Für unveränderte Van- und White-Label-Szenarien die Ergebnisse mit dem Ausgangsstand unter identischen Eingaben abgleichen. Für neue Modi nur auf zulässigen Netzen messen.
- [ ] **Hannover stufenweise prüfen.** Zuerst ein belegter Standort, ein Betreiber und eine vollständige Kette mit echten Radlinks. Danach alle vier Varianten am 13.05.2025 für die gesamte Region Hannover mit gleicher Nachfrage, Seeds, Fahrzeugdaten der unveränderten Flotten, identischen Iterationszahlen und Rechnergrenzen. Beim geprüften Datenstand ergeben die 21 Gemeinden nach Geometrie- und PLZ-Filter 201.725 Pakete. Die früheren 89.852 Gesamtpakete und 61.966 gepoolten Pakete für DHL, Hermes und Amazon gelten ausschließlich für die Stadt. Die früheren isolierten Zubringerfahrten ersetzen keinen Gesamtlauf.
- [ ] **Messung dokumentieren.** Gesamtzeit vom Start der Generierung bis zu den überprüften QSim-Ausgaben, Spitzenwert des Prozessspeichers und Java-Heap in MiB zuerst berichten. Dazu je Stufe Laufzeit, Touren, Fahrzeuge, gefahrene Kilometer, Fahrzeugstunden, Pünktlichkeit, Zeitreserve, fehlende oder doppelte Aufträge, Radanteil, Van-Reserve und Umschlagkosten. Kalten und warmen Cache separat messen. Nur vergleichbare Läufe gegenüberstellen. Keine konkurrierenden Großläufe auf demselben Rechner.
- [ ] **Freigabekriterium.** Keine unzulässigen Links, negativen Bestände, unerklärten Mengenabweichungen, Kapazitätsverletzungen oder verfrühten Abfahrten in den geprüften Iterationen. Der kombinierte Testfall enthält nachweislich Radzustellungen und Van-Reserve. Bei Regressionen die erste abweichende Stufe isolieren, bevor weitere Varianten oder längere Solverläufe gestartet werden.

## Erweiterungen nach der ersten Version

Die folgenden Beispiele sind Entwürfe für spätere Schema-Versionen. Sie gehören noch nicht in eine ausführbare Datei der Version 1. Neue Typen erhalten eine eigene Prüfung, eine fachliche Umsetzung und einen kleinen Testfall. Die vorhandenen Varianten A bis D bleiben unverändert lesbar.

### Packstationen und Paketshops als Ziele

Ein bestehendes Feld wie `stop_type=locker` beschreibt bereits einen vorgegebenen Zustellort. Eine neue Packstation anzulegen und Pakete dorthin umzulenken erfordert zusätzlich eine Regel dafür, wer welches Ziel benutzen darf. Die Variante kann später unter `activeDestinationRules` die passenden Regeln auswählen. Ein möglicher Ausschnitt aus derselben Datei sieht so aus.

```json
{
  "sites": {
    "locker_north": {
      "type": "parcelLocker",
      "location": { "crs": "EPSG:25832", "x": 550250, "y": 5800800 },
      "access": { "car": { "maxSnapDistanceM": 100 }, "cargobike": { "maxSnapDistanceM": 30 } },
      "compartments": { "small": 40, "medium": 20, "large": 8 }
    }
  },
  "destinationRules": {
    "pickup_north": {
      "providers": ["dhl", "hermes"],
      "segments": ["B2C"],
      "eligibleStopTypes": ["home"],
      "targetSite": "locker_north",
      "maxWalkingDistanceM": 600,
      "onFull": "originalDestination"
    }
  }
}
```

Die Zielwahl liegt nach der Erzeugung der Nachfrage und vor der Aufteilung auf Van und Rad. Ursprüngliches Ziel und gewähltes Ziel bleiben nachvollziehbar. Die Reichweite für Kunden bezieht sich auf den Fußweg. Die Zustelltour folgt dem jeweils zulässigen Fahrzeugnetz. Annahmebereitschaft, Paketgröße, Fachbelegung und Abholung brauchen Daten oder ausdrücklich ausgewiesene Modellannahmen. Ein Fach kann erst nach Abholung wieder belegt werden. Eine Station kann nicht durch eine zweite Transportkette zusätzliche Fächer erhalten. Optional mehrere Pakete am selben Standort zu einem Halt bündeln.

**Abnahmetest für später.** Zwei zulässige Pakete konkurrieren um das letzte passende Fach. Genau eines geht an die Station. Das andere behält sein ursprüngliches Ziel. Beide Pakete sind unabhängig vom Zustellfahrzeug genau einmal in der Mengenbilanz.

### Cargo-Tram als fahrplangebundene Transportstufe

```text
Depot → Straßen-Zubringer → Verladestelle → Cargo-Tram → Entladestelle → Mikrohub → Rad oder Van
```

Ein Standort kann mehrere Funktionen übernehmen. Liegen Entladestelle und Mikrohub am selben Ort, erfolgt dort eine Übergabe. Liegen sie auseinander, ist ein eigener Transportabschnitt mit Zeit und Kosten erforderlich. Die Haltestellen brauchen Bahnzugang und die Anschlüsse der anschließenden Fahrzeuge. Als künftiger Eintrag in `stages` ist etwa Folgendes denkbar.

```json
{
  "id": "early_tram",
  "type": "scheduledTransport",
  "mode": "cargoTram",
  "toSite": "transfer_mitte",
  "lineId": "testlinie",
  "departures": [
    { "tripId": "t1", "departAt": "07:10", "arriveAt": "07:35", "capacityParcels": 200 },
    { "tripId": "t2", "departAt": "07:40", "arriveAt": "08:05", "capacityParcels": 200 }
  ],
  "onMissedDeparture": "nextFeasibleTrip"
}
```

Die Verladestelle ergibt sich aus der vorherigen Stufe. Die Fahrt muss zur Linie und zum Schienennetz passen. Die Fahrplankapazität gilt je physischer Fahrt über alle Betreiber und Ketten. HAGRID reserviert Plätze erst nach dem rechtzeitigen Beladen. jsprit optimiert die flexiblen Vor- und Nachläufe. Die Tram folgt dem Fahrplan. Für QSim ist später festzulegen, wie die Bahnfahrten und ihre tatsächlichen Ankünfte abgebildet werden. Auch bei einer dedizierten Cargo-Tram ist die Gleisnutzung zu berücksichtigen. Ein Mittransport im Personenverkehr braucht zusätzlich die verfügbare Restkapazität.

**Abnahmetest für später.** Das Paket ist um 07:11 Uhr verladebereit. Die Fahrt um 07:10 Uhr scheidet aus. Die zweite Fahrt erreicht das Ziel um 08:05 Uhr. Mit 15 Minuten Umschlag ist eine Radabfahrt frühestens um 08:20 Uhr möglich. Ist diese Fahrt ausgebucht oder geht der Anschluss verloren, muss die konfigurierte Ersatzregel greifen oder der Lauf als ungültig enden.

### Weitere Konzepte und Optimierung

Andere Kombinationen wie ein Stadtverteilzentrum mit E-Vans, Paketshops am Mikrohub oder eine zusätzliche Zustellwelle lassen sich auf dieselben Fragen zurückführen. Wer kooperiert, welches Ziel ist zulässig, welche Stationen werden besucht, wie wird gefahren und welche Ressourcen werden geteilt? Eine zweite Welle braucht beispielsweise eine Fahrzeug- und Bestandsfortschreibung. Ein weiterer Standort desselben unterstützten Typs braucht lediglich einen zusätzlichen Eintrag.

Ein späterer Optimierer kann Kandidaten in diesem Format erzeugen und denselben Prüfer und Simulator für mehrere Tage und Seeds aufrufen. Erst nach fachlicher Validierung der Einzelkonzepte kommen Standortwahl, Flottengrößen, Bediengebiete, Kooperationen, Quellen und Wellen als Entscheidungsvariablen infrage. Vorher Zielgrößen und Grenzen festlegen, etwa Kosten je erfolgreicher Zustellung, Kilometer, Emissionen, Servicequalität und maximal zulässige Van-Reserve. Einen Vergleich mit MATSim Freight Logistics/LSP dann prüfen, wenn die gemeinsame Optimierung der Transportstufen benötigt wird.
