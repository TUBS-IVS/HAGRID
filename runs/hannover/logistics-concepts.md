# Logistikkonzepte und Fehlzustellungen in Hannover

In [logistics-concepts.json](logistics-concepts.json) wählt `run.activeVariants` die Szenarien aus. Für einen Versuch ohne Radnetz eignet sich `["baseline", "white_label", "hub_van"]`. Sieben Varianten sind vorgewählt. Die achte schaltet die flexible Tourdauer für einen direkten Vergleich hinzu. Vor einem regionalen Lauf nur die gewünschten Einträge aktivieren.

Die Dateinamen und die Kennungen der mitgelieferten Varianten sind englisch. Wer eine eigene Datei verwendet, kann die bisherigen Kennungen darin behalten. Beim Wechsel zur aktuellen Vorlage die Einträge in `run.activeVariants` und externe Auswertungspfade anpassen. Der Variantenname steht auch im Ausgabeordner. Bereits berechnete Läufe behalten ihren Namen.

| Variante | Versorgung und Zustellung | Regel nach erfolglosem Hausbesuch |
| --- | --- | --- |
| `baseline` | getrennte Betreiber, Vans | keine Zusatzfahrt |
| `white_label` | gemeinsamer Betreiber über Anderten, Vans | keine Zusatzfahrt |
| `cargo_bike` | getrennte Betreiber, Zubringer nach Linden, Lastenräder und Van-Reserve | keine Zusatzfahrt |
| `combined` | gemeinsamer Betreiber, Zubringer nach Linden, Lastenräder und Van-Reserve | keine Zusatzfahrt |
| `hub_van` | wie kombiniert, mit E-Van ab Mikrohub | keine Zusatzfahrt |
| `second_attempt` | wie kombiniert | höchstens ein zweiter Hausbesuch |
| `parcel_shop` | wie kombiniert | ein Sammelstopp pro Tour und gewähltem Shop |
| `parcel_shop_flex` | wie `parcel_shop`, mit dem Zeitprofil `flex` | dieselbe Shopregel einschließlich Rückkehrreserve |

Der [Stadtversuch](benchmark-parcel-shops-city-2026-12-27.md) und der [Vergleich für die gesamte Region](benchmark-parcel-shops-region-2026-12-27.md) verwenden dieselbe [Anbieterkonfiguration](parcel-shops.json). Der Abschnitt zur Shopwahl beschreibt, wie die vorbereiteten Fußwege in dieselbe Szenariodatei gelangen.

Die Datei ist ein **Rechenbeispiel**. Die beiden Shopzugänge benutzen Teststandorte in Linden und Mitte. Die Abwesenheitsquoten, die Obergrenze von 1.500 m, die Kapazitäten, die Preise und das E-Van-Profil sind Annahmen. Für eine Studie müssen sie durch belegte Werte ersetzt werden.

## Versorgung am Morgen

Für zeitlich gebundene Überführungen setzt das Hannover-Beispiel unter
`run.planning.transfer` den frühesten Start mit `startAt` auf 05:30 Uhr.
`returnReserveMinutes` von 30 verlangt bei der Planung eine Rückkehr bis
07:15 Uhr. jsprit berücksichtigt diese Grenze einschließlich der letzten
Entladung und Rückfahrt. Wenn eine Sammelfahrt zu lange dauert, kann jsprit
bei der vorhandenen unbegrenzten Überführungsflotte weitere Touren planen.
In QSim muss jede Überführung bis 07:45 Uhr zurück sein. Die Zeitprüfung
bleibt auch während der Neuplanung aktiv. Ohne `transfer` gelten wie bisher
06:00 Uhr und keine Reserve. Der Eingang am Vorabend bleibt unverändert.

Der Zubringer nach Linden darf laut `chains.<id>.stages[0].departAt` ab
07:00 Uhr starten, wenn seine Sendungen schon am Vorabend an der Quelle
eingegangen sind. Benötigt die Quelle erst eine morgendliche Überführung,
gilt frühestens 07:45 Uhr. Die Zeit bis zum Entladeende um 08:20 Uhr
kann dann zu kurz sein. QSim prüft die tatsächliche Übergabe und den
Umschlag vor der nächsten Abfahrt.

## Tourdauer, Shop-Puffer und Überstunden

[Regionalvergleich mit dem bisherigen Stand und Flex](benchmark-standard-region-2026-12-27.md) · [Tourdauer nach Gebiet, Betreiber und Shopstopp](benchmark-standard-region-2026-12-27.html)

Alle Einstellungen stehen in [logistics-concepts.json](logistics-concepts.json). Für eine Zustelltour zählt die gesamte Zeit von der Abfahrt bis zur Rückkehr einschließlich Warten, Bedienung und zusätzlicher Stopps.

| Feld | Vorgabe und Wirkung |
| --- | --- |
| `defaultOvertimeProfile` | `standard` für alle Varianten ohne eigene Auswahl. Mit `flex` wechseln alle diese Varianten gemeinsam. |
| `variants.<Variante>.overtimeProfile` | Überschreibt die allgemeine Auswahl. `parcel_shop_flex` wählt `flex`. Zum Vergleichen unter `run.activeVariants` die Liste `["parcel_shop", "parcel_shop_flex"]` setzen. |
| `overtimeProfiles.<Profil>.flexible` | `false` begrenzt jsprit auf `regularHours` einschließlich Rückfahrt. Bei `true` darf jsprit bis `maxHours` planen und berücksichtigt die Zuschläge. |
| `defaultRule.regularHours` | 7 Stunden reguläre Tourzeit. Bei tatsächlicher Mehrzeit berechnet MATSim in beiden Profilen einen Zuschlag. |
| `defaultRule.shopBufferMinutes` | Im Standard 30 Minuten ab der regulären Grenze für die prognostizierte Rückkehr über einen Shop. 0 deaktiviert den Puffer. Zweitversuche erhalten keinen Puffer. Bei Flex gilt für beides die Flex-Grenze. |
| `defaultRule.secondTierHours`, `firstPercent`, `secondPercent` | 25 % auf den Zeitanteil zwischen 7 und 8 Stunden, danach 50 %. |
| `defaultRule.maxHours` | 9 Stunden als Flex-Planungsgrenze und äußerste Grenze für den Shop-Puffer. Tatsächliche Verzögerungen darüber werden weiter abgerechnet. |
| `shopPreparation.defaults.reserveSeconds` | 600 Sekunden Rückkehrreserve bei vorbereiteten Anbieterverträgen. |
| `shopPreparation.defaults.maxDetourSeconds` | Höchstens 900 Sekunden zusätzlicher Aufwand gegenüber direkter Rückkehr, einschließlich Bedienung. Auch `shopPreparation.recovery.maxDetourSeconds` gilt als gemeinsame Obergrenze. |

Die Felder unter `defaultRule` gehören jeweils zu `overtimeProfiles.standard` oder `overtimeProfiles.flex`. Beide Profile sind unabhängig einstellbar. Ohne Auswahl eines Standardprofils gelten die eingebauten Standardwerte. Ältere ausdrücklich gewählte Profile ohne `flexible` behalten das bisherige Flex-Verhalten. Bereits erzeugte Carrier-Dateien enthalten ihre bisherigen Regeln. Nach Änderungen den Plan neu erzeugen.

**Beispiel für einen Shopstopp.** Bei 7 Stunden plus 30 Minuten Puffer und 10 Minuten Reserve muss die voraussichtliche Rückkehr innerhalb von 7 Stunden 20 Minuten liegen. Würde der Fahrer ohne Shop nach 7 Stunden 12 Minuten zurückkehren, bleiben 8 Minuten für Umweg und Übergabe zusammen. Bei einer direkten Rückkehr nach 6 Stunden 50 Minuten greift das Umweglimit von 15 Minuten. Ein früheres Fahrzeugende oder ein früherer Hubschluss begrenzt die Rückkehr zusätzlich. Bei mehreren Stopps gilt die Grenze für die gesamte Rückfahrt. Die beiden Testshops ohne Anbieterverträge verwenden nur die einfachen Grenzen aus `destinationRules.shop`.

Bei einer Zuschlagsbasis von 20 €/h entstehen die folgenden **zusätzlichen** Kosten.

| Dauer | Mehrkosten | Rechnung |
| --- | ---: | --- |
| 7 h | 0 € | reguläre Zeit |
| 7 h 30 min | 2,50 € | 30 min zu 25 % |
| 8 h 30 min | 10 € | 60 min zu 25 % und 30 min zu 50 % |
| 9 h | 15 € | jeweils eine Stunde zu 25 % und 50 % |

Für Ausnahmen im jeweiligen Profil unter `byProvider` nur die geänderten Felder eintragen, etwa `"shopBufferMinutes": 15` im Standard. Das folgende Beispiel unter `byProvider` ändert für den gesamten Transportertyp die Berechnungsbasis und begrenzt beim gemeinsamen Betreiber die Radtouren auf 8,5 Stunden.

```json
{
  "*": { "ct_cep_160_l": { "hourlyRateEur": 28.8 } },
  "wl": { "ct_cep_bike_linden40": { "maxHours": 8.5 } }
}
```

HAGRID übernimmt je Feld zuerst den Standard, dann die Ausnahme für den Fahrzeugtyp bei allen Betreibern, die Ausnahme des Betreibers für `"*"` und zuletzt dessen fahrzeugspezifische Ausnahme. Die Fahrzeugtyp-ID steht in der Flottendatei. Für gemeinsame White-Label-Touren zählt der Betreiber `wl`. Die Vertragsregeln der Paketshops beziehen sich weiterhin auf den ursprünglichen Anbieter des Pakets. Zubringer und Fernverkehr behalten ihre eigenen Fahrpläne.

`hourlyRateEur` steuert ausschließlich die Zuschlagsbasis. Fehlt der Wert, gilt der zeitabhängige Fahrkostensatz des Fahrzeugtyps. Bei null gilt der bestehende HAGRID-Servicesatz von 0,008 €/s (28,80 €/h). Die Beispielwerte sind Modellannahmen. Fixkosten und Grundkosten werden weiter separat berechnet.

Bei Flex vergleicht jsprit beim Einfügen eines Stopps den erwarteten Zuschlag mit den Kosten eines zusätzlichen Fahrzeugs. Für die fertige Lösung zählt der gesamte Zuschlag je Tour. Die nachträgliche Verschiebung der Abfahrt in MATSim wird verworfen, wenn der neue Plan die Grenzen verletzt. Fahrzeugverfügbarkeit, Kundenfenster und Hubschluss gelten weiter.

Die Simulation kann durch Verzögerungen über die Planungsgrenze hinauslaufen. MATSim rechnet die tatsächliche Mehrzeit bis zur Rückkehr weiter zum letzten Zuschlag ab. In den Carrier-Attributen stehen `overtimeSeconds` für die summierte Mehrzeit in Sekunden, `overLimitTours` für die Zahl der Touren über `maxHours` und `costOvertime` für den Zuschlag in Euro. `costTotal` enthält diesen Betrag bereits. Die Python-Auswertung liest die gebuchten Eurobeträge aus `overtimeByVehicle` in der bewerteten `output_carriers.xml.gz`. Für alte Läufe ohne Zeitprofil behält sie die bisherige Schätzung bei.

## Start und Vergleich

Der [Regionalvergleich für alle vier Grundvarianten](benchmark-acceptance-region-2026-12-28.md) enthält Laufzeiten, RAM-Spitzen, Touren, Betriebskosten und Abweichungen von den Zeitfenstern.
Für identische Wiederholungen in derselben Ausgabe kann `run.planning.routingCache` auf `true` gesetzt werden. Der erste Lauf baut den Cache auf. Ältere Cacheversionen werden neu berechnet. Die Simulation und ihre Neuplanung bleiben aktiv. Bei einer geänderten Szenariokonfiguration eine neue Ausgabe wählen.

Mit Java 21 das Projekt ab der Wurzel samt lokalem Freight-Modul bauen. Für das dynamische Einfügen benötigt HAGRID die Erweiterung von `CarrierAgentTracker` und `CarrierDriverAgent` im MATSim-Submodul. Beim Wechsel auf einen anderen Stand beide Repositories gemeinsam übernehmen. Den [Hannover-Datensatz und das Radnetz](cargobike-microhubs.md) bereitstellen.

```powershell
mvn -pl hagrid/simulation -am -DskipTests package
$scenario = (Resolve-Path 'runs/hannover/logistics-concepts.json').Path
& .\runs\hannover\run_stepA_v2dev.bat --scenario $scenario --validate-only
```

Die Vorprüfung löst die Varianten auf und prüft unter anderem die Quellen, Fahrzeugtypen, Zugänge und Zeitketten. Sie prüft keine tatsächlich gefahrene Tour. Zur Planung den letzten Befehl ohne `--validate-only` verwenden. Danach in `hagrid/simulation` die erzeugte `run_hagrid_sim.bat` ausführen. Für einen Vergleich Datum, Gebiet, Netz, Eingabedateien, Seeds, jsprit-Iterationen und Ressourcen konstant halten. Die Datei enthält die Parameter für jsprit 1.8. Die Planung und das reguläre MATSim-Replanning bleiben aktiv.

## Eine Variante konfigurieren

- Version 1 bleibt lesbar. In Version 2 ersetzt `activeCooperations` den bisherigen Schalter `whiteLabel`. Die Liste ist leer oder nennt genau eine unter `cooperations` definierte Gruppe. Weitere Anbieter liefern getrennt. Pro Variante steht bisher ein gemeinsamer Betreiber `wl` zur Verfügung.
- `activeChains` wählt geordnete Ketten aus. Eine Kette enthält einen Straßenzubringer und die Zustellung ab einem Mikrohub. `eligibility`, `priority` und `byOperator` bestimmen Teilnahme, Reihenfolge, die feste Quelle und Fahrzeugzahlen. Die Flächenkapazität gilt je physischem Hub. Bei konkurrierenden Wellen sind Freigabe, Rückkehr und Nachladung einzuhalten. Nicht zugeteilte Pakete bleiben bei der Van-Zustellung.
- `vehicleProfiles` beschreibt Van-Kapazität, Nutzlast, Länge, Geschwindigkeit, Bedienzeiten und Kosten. Für `mode: car` kann die Zustellstufe ein Fahrzeug aus der Fahrzeugdatei oder `vehicleSize: van` bzw. `electricVan` mit `vehicleProfile` wählen. Das Elektroprofil setzt die Antriebsart. Batterie, Reichweite, Strom und Laden sind offen. Radprofile stehen unter `bikeProfiles`.
- `activeDestinationRules` ist optional und wählt höchstens eine Regel aus `destinationRules`. Eine leere Liste lässt das bisherige Verhalten aktiv. Die Regel greift nur bei B2C-Hauszustellungen, auch auf der Van-Reserve. Bereits geplante Shops, Schließfächer und B2B bleiben unverändert. Eine generelle Umleitung vor dem ersten Versuch gehört zum folgenden Arbeitspaket.

## Shopwahl je Tour und Anbieter

1. Vor dem Losfahren betrachtet HAGRID alle geplanten privaten Hausstopps. Ein Anbieter und eine ursprüngliche Adresse zählen zusammen einmal, unabhängig von der Paketmenge. Es zählen nur vertraglich zugelassene Shops mit passendem Fahrzeugzugang und einem hinterlegten Fußweg innerhalb der Grenze. Der Shop mit der größten Abdeckung wird Hauptshop. Bei Gleichstand entscheiden die kürzere Summe der Fußwege und dann die Shop-ID.
2. Wenn zugelassen, wird ein zweiter Shop vorgemerkt. Vorrang hat die Zahl der zusätzlich abgedeckten Adressen. Danach zählen Gesamtabdeckung, Fußwege und ID. Bei kompletter Überdeckung kann der zweite Shop den ersten ersetzen, etwa wenn dieser voll ist. Die Auswahl kennt die späteren Fehlschläge und die später freie Kapazität noch nicht. Sie gilt für die ganze Tour, auch bei White Label.
3. Am letzten regulären Stopp prüft HAGRID die tatsächlichen Fehlschläge. Die verfügbaren Plätze gehen in Tourreihenfolge an geeignete Pakete. Der erste angefahrene Shop darf auch ein einziges Paket annehmen. Ein weiterer Stopp muss die Schwelle der beteiligten Anbieter erreichen. Die Schwelle gilt für die gesamte zusätzliche Ladung. Übrige Pakete fahren zum Depot zurück. Es gibt keine Suche nach einem dritten Shop.
4. Eine geplante Abgabe muss einschließlich eventueller Wartezeit bis Ladenschluss fertig sein. Die feste Stoppzeit gilt einmal, dazu kommt die Zeit je Paket. Bei gemischter Ladung gelten die längste feste Stoppzeit, das engste Zeitbudget und die größte Schichtreserve der beteiligten Verträge. Beide Stopps zusammen müssen mit Rückweg ins Budget passen. Die Tageskapazität ist für alle Nutzer desselben physischen Shops gemeinsam. Sie wird je Iteration zurückgesetzt.

### Eingabe für Stadt oder Region Hannover vorbereiten

[prepare_shops.py](prepare_shops.py) liest die ursprünglichen Adressen und die gefilterten Fahrzeugnetze eines vorhandenen Planlaufs. Erforderlich sind Python mit GeoPandas, PyArrow, NumPy, SciPy, pyproj und osmium. Als Eingabe dient ein Plan für dasselbe Datum, dieselbe Nachfrage, dieselben Netze und denselben Logistikaufbau. `$plan` bezeichnet den Ordner mit `scenario.json`, `summary` und `network`, `$scenario` eine Szenariodatei mit der Variante `parcel_shop`. Die Gemeindeauswahl im Plan bestimmt das Shopgebiet. Sie muss zu `run.area` passen, entweder `hannover_city` oder `hannover_region` mit allen 21 Kommunen. Teilgebiete werden zurückgewiesen. Die übrigen Pfade zeigen auf die OSM-Paketpunkte, die Gemeindegrenzen und den regionalen OSM-Auszug mit Straßen und Fußwegen.

```powershell
python runs/hannover/prepare_shops.py --plan $plan --points $points --boundary $boundary `
  --highways $highways --scenario $scenario `
  --output hannover-shops.json
.\runs\hannover\run_stepA_v2dev.bat --scenario (Resolve-Path hannover-shops.json).Path --validate-only
```

Die neue Datei enthält die aktive Variante `parcel_shop` und die vollständig aufgelöste Regel `destinationRules.shop`. Die Vorbereitung liest `shopPreparation` und ersetzt diesen Abschnitt durch die wirksamen Shopregeln. Änderungen an den Anbieterverträgen erfordern eine neue Vorbereitung. Ein explizites `--template` überschreibt die Vorbereitungseinstellungen für ältere Aufrufe und erlaubt auch die Ausgabe einer einzelnen Regel ohne `--scenario`. Die Fußwege werden vorab berechnet. Bei geänderten Adressen, Netzen, Standorten oder größerem Suchradius die Tabelle neu erzeugen.

| Einstellung unter `shopPreparation` in [logistics-concepts.json](logistics-concepts.json) | Wirkung |
| --- | --- |
| `recovery.maxStops` | 1 für nur Hauptshop, 2 für höchstens zwei Shops insgesamt |
| `recovery.absenceProbability` | effektive Fehlzustellungsquote, im Versuch 0,10 |
| `providerRules.<Anbieter>.acceptedNetworks` | zugelassene Shopnetze, leere Liste für keine Abgabe. Maßgeblich ist der ursprüngliche Paketdienst |
| `providerRules.<Anbieter>.overrides` | überschreibt einzelne Werte aus `defaults` oder die Fehlzustellungsquote. Beispiel `{"allowFallback": false, "maxShopDistanceM": 1000}` |
| `allowFallback`, `minAdditionalParcels` | Nutzung des Ausweichshops und Mindestmenge für den zweiten tatsächlichen Stopp |
| `maxShopDistanceM` | maximale Fußwegstrecke in Metern zur Abholung |
| `maxDetourSeconds`, `reserveSeconds` | zusätzliche Zeit gegenüber der geplanten direkten Rückfahrt und Restzeit vor Schichtende. Die globale Obergrenze in `recovery` gilt ebenfalls |
| `serviceSeconds`, `secondsPerParcel` | feste Stoppzeit und zusätzliche Zeit je Paket |
| `shop`, `shopOverrides.<Shop-ID>` | gemeinsame Öffnungszeit, Schließzeit und Kapazität, bei Bedarf standortspezifisch überschrieben |

Die erzeugte Regel enthält direkt editierbare Listen `providerRules.<Anbieter>.shops` mit physischen IDs. Jeder Shop enthält einen Zugang je verfügbarem Fahrzeugmodus und eine Tabelle `walkingMetres` nach ursprünglicher Stopp-ID. Fehlende Anbieter, Fußwege oder Zugänge erlauben keine Abgabe. Fehlende Anbieter behalten die globale Fehlzustellungsquote. Die Wahl der Fußwege ist eine Näherung über das zusammenhängende, ungerichtete Wegenetz mit Luftlinienanschlüssen an die nächsten Knoten. Die Berechnung erfasst keine vollständigen Querungs- und Barriereinformationen. Quelle der Weg- und Standortdaten sind [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright), ODbL 1.0.

## Was während der Fahrt geschieht

Für jede ursprüngliche B2C-Hausadresse bestimmt `run.comparisonSeed` denselben Zufallswert über alle Varianten. `absenceProbability` ist die effektive Fehlzustellungswahrscheinlichkeit einschließlich Nachbarn und Ablageorten. Bei gleichen Quoten haben alle Pakete einer Adresse dasselbe Ergebnis. Unterschiedliche Anbieterquoten werden mit demselben Zufallswert verglichen. Die Shopregel braucht nur das Ja oder Nein des Erstversuchs. Nur die eigenständige Variante `retry` nutzt für den zweiten Besuch `retryAbsenceProbability`.

Beim letzten regulären Stopp sammelt HAGRID nur die Fehlschläge der bereits erreichten Adressen dieser Tour. Vor dem nächsten Simulationsschritt wird ausschließlich die anstehende Rückfahrt des Fahrers geändert. Die QSim führt die zusätzlichen Fahrt- und Serviceabschnitte aus. Der ursprüngliche jsprit-Plan bleibt für die nächste Iteration erhalten. Es gibt keinen weiteren VRP-Aufruf für einen Fehlschlag.

- `retry` bündelt je ursprünglichem Zustelllink. Der zweite Besuch darf frühestens nach `retryDelaySeconds` und innerhalb des Kundenzeitfensters stattfinden. Auch für die letzte Adresse erfordert ein erneuter Besuch eine Fahrt. Bei erneuter Abwesenheit geht das Paket zurück.
- Die frühere Regel `shop` ohne `providerRules` wählt je fehlgeschlagenem Zustelllink den nächsten erreichbaren Shop nach gerichteten Netzmetern des Fahrzeugs. `maxShopDistanceM` begrenzt diese Entfernung optional. Shopzeiten sind Sekunden ab Mitternacht. Unter `links` steht für jeden zugelassenen Modus ein gerichteter Link. `capacityParcels` gilt über alle Fahrzeuge und Modi einer Iteration. Plätze werden bei der Touränderung reserviert. Bei gleichzeitigem Bedarf entscheidet die Fahrzeug-ID. Pakete verschiedener Fahrzeuge bleiben getrennt. In einer Gruppe überzählige Pakete kehren zurück.
- `maxStops` begrenzt Zusatzstopps pro Tour. `maxDetourSeconds` begrenzt die geplante Mehrzeit einschließlich Warten und `serviceSeconds` je Stopp. Die Suche prüft die verbleibende Schicht, die Rückfahrt und vorhandene Tourlängenlimits. Bei der alten Regel ohne Anbieterwahl werden Kandidaten in der Reihenfolge der ursprünglichen Besuche geprüft.
- Die Wegsuche verwendet die zulässigen Links, freien Geschwindigkeiten und das Fahrzeuglimit. Reale Staus können die Fahrt verzögern. Ein tatsächlich zu spät beendeter Shopbesuch zählt als Rücklauf. Es gibt keine laufende Umverteilung an andere Fahrzeuge. Die Empfängerabholung ab Shop wird nicht simuliert.

## Ergebnisse lesen

1. `summary/microhub-allocation.json` in Step A enthält auch reine Van-Fälle. Für jedes Paket stehen dort unter anderem Herkunft, ursprüngliches Ziel, Kundenlink, Gewicht, Modus und gegebenenfalls Welle oder Reservegrund. Die Prüfung gleicht die IDs mit der Versorgung ab.
2. `parcel-events.jsonl.gz` im QSim-Ausgabeverzeichnis enthält die Ereignisse der letzten Iteration. Die Zeilen stehen in Ausgabereihenfolge. Für eine Zeitachse nach `seconds` sortieren und über `parcelIds` verbinden. Negative Zeiten bezeichnen den Vorabend. `failed` enthält den erfolglosen Anteil eines Sammelstopps.
3. `parcel-outcomes.json` bilanziert Erstzustellung, Zweitversuch, Shop, Rücklauf und Zusatzstopps. Bei aktiver Regel ergibt die Summe der vier Paketmengen die ursprüngliche Nachfrage. Bei `policy = disabled` bezeichnet `firstDelivered` abgeschlossene Planservices. Die bisherige statistische Fehlzustellungszählung begründet dann keine Zusatzfahrt und ist separat zu interpretieren.
4. `microhub-timing.json` kontrolliert die Übergaben. [compare_hubs.py](bike/compare_hubs.py) prüft Nachfrage und Zustellungen vor einem Vergleich. Varianten mit Rückläufen gehen nicht als vollständig bediente Varianten ins Kostenranking ein. Ihre Servicequalität lässt sich in `parcel-outcomes.json` ablesen. Für Zusatzstopps sind die QSim-Ereignisse maßgeblich. Das gespeicherte Tourengerüst bleibt unverändert.
5. Bei Anbieterregeln enthält `shop-plans.json` für jedes Zustellfahrzeug der letzten Iteration die vorab gewählten Shops in Rangfolge. Ein Eintrag in dieser Datei belegt noch keine Abgabe. Tatsächliche Besuche und Rückläufe stehen in `parcel-events.jsonl.gz`.
