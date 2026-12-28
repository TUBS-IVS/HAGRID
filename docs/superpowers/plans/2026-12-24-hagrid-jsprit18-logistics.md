# HAGRID – Logistikkonzepte konfigurieren, simulieren und vergleichen

**Ziel** ist eine Szenariodatei, in der sich die unterstützten Konzepte
unabhängig auswählen und kombinieren lassen. Ein Versuch kann nur Vans
enthalten. Ein anderer bündelt Dienste, liefert über ein Stadtverteilzentrum
und verteilt an Haustüren, Paketshops und Packstationen. Änderungen an
Standorten, Teilnehmern, Mengen, Flotten oder Kombinationen sollen ohne
Java-Änderung möglich sein.

## Wie ein Versuch aussehen soll

Der gemeinsame Ausgangspunkt ist dieselbe Paketnachfrage. Für jedes Paket
beantwortet eine Variante drei getrennte Fragen.

1. **Wer führt den Auftrag aus?** Der Herkunftsanbieter bleibt gespeichert.
   Eine Kooperation kann die Ausführung für ausgewählte Anbieter übernehmen.
   Die übrigen Dienste arbeiten wie bisher.
2. **Wohin wird zugestellt?** Das ursprüngliche Ziel bleibt erhalten. Eine
   aktive Regel kann ein geeignetes Paket zu einem Abholort umlenken.
3. **Wie kommt das Paket dorthin?** Eine Transportkette bestimmt Quelle,
   Zwischenstationen, Umschläge, Verkehrsmittel und letzte Zustellung.
   Sowohl Van als auch Lastenrad können dasselbe Ziel bedienen, sofern der
   jeweilige Zugang und die Betriebsregeln es erlauben.

Zum Beispiel lässt sich die Wirkung einer neuen Packstation zuerst mit
getrennten Paketdiensten und derselben Van-Flotte
untersuchen. Danach kann man bei derselben Stationsregel White Label
einschalten. Erst ein dritter Vergleich ändert die Fahrzeugwahl. In jedem
Versuch werden die tatsächlich nötigen Touren neu geplant.

| Entscheidung in der Szenariodatei | Heute in Version 1 | Nächster Ausbau |
| --- | --- | --- |
| Versuchsrahmen und Varianten | `run.activeVariants`, Datum, Gebiet, Seeds, Planung und QSim. Pro Variante `whiteLabel` und `activeChains`. | Betreibergruppen, Zielregeln und Ketten je Variante unabhängig referenzieren. |
| Anbieter und Kooperation | Eine gemeinsame Gruppe `wl` aus ausgewählten Anbietern. Optionaler Umschlaghub und Kosten je Paket. | Mehrere benannte Gruppen und direkte oder gebündelte Versorgung je Variante. Widersprüchliche Zuständigkeit für dasselbe Paket ablehnen. |
| Orte und Anschlüsse | Bestehende Depots aus Stammdaten, `sites` für Mikrohubs mit Straßen- und Radzugang. | Standorte mit mehreren Funktionen, etwa Stadtverteilzentrum, Umschlagstelle, Shop, Packstation oder Tramhalt. Lager und Kapazitäten je realem Ort teilen. |
| Ziel und Teilnahme | `home`, `shop` und `locker` aus der Nachfrage dienen als Filter. | Abholorte mit Einzugsgebiet, Annahmebereitschaft, Paketgröße, Öffnung und Belegung auswählen. |
| Wege, Flotten und Betrieb | `vanDelivery`, Rad- und Hubprofile, je Betreiber feste Quelle, Fahrzeuge, Zeitfenster und Wellen. Zusätzliche Ketten bestehen aus Straßenzubringer und Radzustellung. | Unterstützte Stufen in Reihenfolge verbinden. Fahrzeugprofile für Lkw, Van, E-Van und Rad, später fahrplangebundene Fahrten. Straße, Rad und Schiene getrennt prüfen. |
| Kosten und Ersatzregeln | Fahrzeugkosten, Umschläge, Standortkosten und begründete Van-Reserve im bisherigen Modell. | Zeit, Personal, Fahrzeuge, Flächen und Übergaben über die ganze Kette bilanzieren. Ersatz bei vollem Ziel, fehlendem Fahrzeug oder verpasstem Anschluss getrennt definieren. |

Netze, Fahrpläne, Depotstammdaten, Geodaten und Nachfrage bleiben referenzierte
Eingaben. In der Szenariodatei stehen alle Versuchsentscheidungen. Die
aufgelöste Konfiguration und Eingabestände werden pro Variante festgehalten.
So kann ein Lauf aus denselben Daten reproduziert werden.

### Bereits heute konfigurierbar

Die [Beispieldatei](2026-12-23-hagrid-scenario.example.json) definiert vier
Grundvarianten. In der [Hannover-Profildatei](../../../runs/hannover/bike/hannover-profiles.json)
erlaubt die Gruppe `wl` DHL, Hermes und Amazon. Die Kette `linden40` lässt
nur DHL und Hermes zu. Ein Amazon-Paket kann also gemeinsam per Van zugestellt
werden, obwohl es für diese Radkette ausscheidet.

Die Grenze liegt in [ScenarioFileLoader.java](../../../hagrid/simulation/src/main/java/hagrid/hannover/pipeline/ScenarioFileLoader.java).
`validateChain` verlangt genau zwei Stufen, `feeder/car` und
`delivery/cargobike`, mit `vanDelivery` als Rückfall. `resolveRules`
übersetzt die Auswahl in Radregeln. Mehrere Einträge in `activeChains`
aktivieren alternative Ketten. Sie hängen deren Stufen nicht aneinander.

### Beispiel für den Ausbau

Für eine neue Packstation sollen dieselbe Zielregel und derselbe Standort
in mehreren Varianten verwendbar sein. Die neuen Namen sind Entwürfe für
die nächste Schemaversion. Die zusätzlichen Regeln sind in Version 1
noch nicht ausführbar.

| Variante | Ausführung | Zielregel | Transport der ausgewählten Pakete |
| --- | --- | --- | --- |
| `baseline` | Getrennt | Originalziel | Depot → Van |
| `station` | Getrennt | Abholung Nord | Depot → Van |
| `station_wl` | Gemeinsame Gruppe | Abholung Nord | Gemeinsame Versorgung → Depot → Van |
| `station_wl_ev` | Gleiche Gruppe | Abholung Nord | Gleiche Versorgung → Depot → E-Van |
| `station_wl_microhub` | Gleiche Gruppe | Abholung Nord | Zubringer → Mikrohub → Rad oder Van |
| `station_wl_tram` | Gleiche Gruppe | Abholung Nord | Zubringer → Verladung → Cargo-Tram → Umschlag am Mikrohub → Rad oder Van |

**Entwurf für den Abschnitt `variants` einer künftigen Datei.** Drei der
Varianten zeigen, welche Einstellungen sich beim Vergleich ändern. Die
referenzierten Gruppen, Regeln und Ketten würden einmal in derselben Datei
definiert. Ohne aktive Zusatzkette gilt die reguläre Van-Zustellung.

```json
{
  "variants": {
    "station": {
      "activeCooperations": [],
      "activeDestinationRules": ["pickup_north"],
      "activeChains": []
    },
    "station_wl": {
      "activeCooperations": ["alliance"],
      "activeDestinationRules": ["pickup_north"],
      "activeChains": []
    },
    "station_wl_tram": {
      "activeCooperations": ["alliance"],
      "activeDestinationRules": ["pickup_north"],
      "activeChains": ["tram_with_delivery"]
    }
  }
}
```

In diesem Beispiel bestimmt `alliance` die teilnehmenden Anbieter und den
optionalen gemeinsamen Umschlag. `pickup_north` verweist auf die Station
und bestimmt die zulässigen Pakete. `tram_with_delivery` enthält die geordnete
Folge der Transportstufen. Beim Wechsel zu einer anderen Packstation
ändert sich die Standortreferenz der Zielregel. Die Kooperation und die
Transportkette können gleich bleiben, sofern die neue Station erreichbar ist.

Bei nicht teilnehmenden Kunden bleibt das ursprüngliche Ziel bestehen.
Ist ein Fach voll, greift die Zielregel. Ist das Paket für das Rad zu
schwer, kann ein Van dieselbe Packstation beliefern. Der Wechsel des
Fahrzeugs darf keine zweite Fachreservierung oder Zustellung erzeugen.

## Gemeinsamer Umsetzungsplan

Die Arbeitspakete knüpfen an die [frühere Konzeptplanung](2026-12-23-hagrid-cargobike-microhubs.md) an.
Die dortigen Entwürfe für Zielregeln und fahrplangebundene Stufen werden
weiterverwendet. Der [Routingplan](2026-12-24-hagrid-routing-parallelism.md)
und die [Messungen zum Radnetz](2026-12-26-hagrid-bicycle.md) behandeln
technische Teilaufgaben. Stand der folgenden Planung ist `4e1583b`.

### Stand der Arbeitspakete 01 bis 03 am 26. Dezember

[Konfiguration und Bedienung](../../../runs/hannover/logistics-concepts.md) und
[Beispiel mit sieben Varianten](../../../runs/hannover/logistics-concepts.json)
liegen neben den Hannover-Startskripten. Die Nummerierung unten bleibt erhalten.

- **01** Version 2 löst benannte Kooperationen, Ketten, Profile und eine optionale Regel für erfolglose Hausbesuche auf. Die vier alten Varianten liefern beim Laden dieselben fachlichen Regeln. Pro Variante bleibt es bei höchstens einem Verbund und einer Fehlzustellungsregel. Ein regionaler Ergebnisvergleich beider Dateiversionen steht aus.
- **02** Die Paketbilanz erfasst auch reine Van-Fälle. Der Kundenlink wird nach dem Laden aus XML geprüft. Die letzte Iteration liefert die Serviceereignisse und Ausgänge einschließlich Rückläufen. Kosten werden je Carrier, Umschlag und reservierter Flotte ausgewiesen. Es gibt keine anteilige Kostenzuordnung zu Einzelpaketen.
- **03** Zubringer und Übergabe funktionieren im kleinen QSim-Fall mit einem E-Van ab Hub ohne Radnetz. Rad- und Straßenwellen teilen die Standortkapazität. Im E-Van-Profil sind Kosten und Fahrzeugdaten konfigurierbar. Batterie und Laden bleiben offen.
- **Fehlzustellung** Die Varianten ändern die Rückfahrt des betroffenen Fahrers beim letzten planmäßigen Stopp. Das erfordert eine kleine Erweiterung des lokalen MATSim-Freight-Submoduls. Der reguläre Suchlauf mit jsprit 1.8 bleibt unverändert. Die vorab geplante Zielwahl aus 04 ist weiterhin offen.

#### Kleiner Systemtest zur Rückfahrt

Je zwei frische JVMs in der Reihenfolge Referenz, Shop, Zweitversuch und umgekehrt. Je Prozess derselbe synthetische Ring, drei Pakete, White Label, Zubringer, ein Hub-Van und ein regulärer Van. Gemessen wurden der Prozessstart, die Planung, XML und die QSim-Iterationen 24 bis 26 gemeinsam. Java 21, vier sichtbare Prozessoren, zwei Routing-Threads, Heaplimit 1.500 MiB, Seed 42. Der Spitzenwert ist der Windows-Arbeitsspeicher des Prozesses einschließlich JVM. Die Messung erfolgte vor Ergänzung der optionalen, hier nicht bindenden Shop-Entfernungsgrenze.

| Fall | Laufzeit in s | Spitzen-RAM in MiB | Touren inkl. Versorgung | Zustell-km | Zusatzstopps | Ergebnis |
| --- | --- | --- | --- | --- | --- | --- |
| Referenz | 14,66 / 13,43 | 502,5 / 501,7 | 5 | 0,8 | 0 | 3 regulär |
| Shop auf der Rückfahrt | 14,49 / 13,74 | 441,0 / 567,4 | 5 | 0,8 | 2 | 3 im Shop |
| Beide Versuche erfolglos | 13,71 / 14,07 | 474,6 / 534,4 | 5 | 1,6 | 2 | 3 zurück |

Die Versorgung fuhr stets 1,2 km. Alle Fahrten endeten. Die drei fehlgeschlagenen Pakete blieben auf ihren beiden Zustellfahrzeugen. Separate QSim-Tests prüfen die erfolgreiche Wiederholung mit Rad und Van, den letzten freien Shopplatz sowie unzureichende Zeit. Der Ring misst keinen regionalen Leistungsunterschied. Für die Region fehlen insbesondere die Verteilung der Abwesenheiten, reale Shopzugänge und ein Vergleich der Rechenzeit bei vielen gleichzeitigen Fehlschlägen.

- [ ] **01 · Szenariodatei verallgemeinern.** Bestehende Dateien weiterhin
  lesen. Für die nächste Version benannte Kooperationen, Zielregeln, Orte,
  Fahrzeugprofile und geordnete Stufen auflösen. Eine Variante referenziert
  nur die benötigten Einträge. `--validate-only` soll pro Variante die
  tatsächlichen Betreiber, Quellen, Zugänge, benötigten Netze, Kapazitäten
  und Zeitketten zeigen. Fehlende Referenzen, unzulässige Übergänge und
  mehrdeutige Zuordnungen vor der Tourenplanung melden. Die vier alten
  Grundvarianten müssen mit beiden Darstellungen dieselben Ergebnisse liefern.
- [ ] **02 · Den Paketweg von der Nachfrage bis zum Ereignis verfolgen.**
  Vor der Bündelung ID, Anbieter, B2B/B2C, Ziel, Zeitfenster und Gewicht
  sichern. Je Variante Betreiber, gewähltes Ziel, zulässige Kette und
  gegebenenfalls Ersatzentscheidung festhalten. Pro Stufe Zugang, Abgang,
  Zeit, Kapazität und Kosten abgleichen. Van-Fälle ohne Radbericht in die
  gemeinsame Auswertung aufnehmen. Ein vertauschtes Ziel bei gleicher ID
  oder eine doppelte Zustellung müssen im Test auffallen.
- [ ] **03 · Bestehende Transporte unabhängig vom letzten Fahrzeug nutzen.**
  Den heutigen Zubringer und Umschlag zuerst mit einer Van-Zustellung ab
  demselben Hub prüfen. Dieser Fall muss ohne Radnetz funktionieren.
  Quelle pro Hub und Betreiber, Vorabendmodell, Wellen, Öffnungszeiten
  und Übergaben beibehalten. Gemeinsame Fahrzeuge und Flächen nur einmal
  buchen. E-Vans als eigenes Profil erproben. Reichweite, Laden und Energie
  erst mit passenden Betriebsdaten modellieren.
- [ ] **04 · Packstationen und Shops ergänzen.** Nach der Nachfrageerzeugung
  und vor der Tourenzuteilung das Ziel auswählen. Fußweg der Empfänger
  und Lieferweg getrennt prüfen. Fächer nach Größe bis zur Abholung
  reservieren, Shop-Annahme nach Öffnungszeit und Kapazität prüfen.
  Beim letzten freien Fach über zwei Anbieter und zwei Ketten darf nur ein
  Paket gewinnen. Das andere behält gemäß Beispielregel das Originalziel.
  Eine tatsächliche Abholfahrt der Empfänger ist eine eigene Modellannahme.
- [ ] **05 · Mehrstufige Transporte und Cargo-Tram ergänzen.** Transport
  zwischen getrennten Orten ausdrücklich mit Zeit und Kosten abbilden.
  Fahrplan, Schienenzugang und verfügbare Plätze je realer Fahrt prüfen.
  Bei Verladebereitschaft um 07:11 Uhr darf keine Buchung um 07:10 Uhr
  entstehen. Bei Ankunft um 08:05 Uhr und 15 Minuten Umschlag ist der
  Anschluss frühestens um 08:20 Uhr erlaubt. Verpassten Anschluss gemäß
  konfigurierter Regel behandeln oder die Variante als undurchführbar melden.
- [ ] **06 · Konzepte einzeln und in Kombination vergleichen.** Jede neue
  Funktion mit einer passenden Referenz und identischer Ausgangsnachfrage
  testen. Erst die vier Grundvarianten, danach Zielwechsel, zusätzliche
  Stufen und Kombinationen. Kosten, Zeiten, Auslastung und motorisierte
  Kilometer einschließlich sämtlicher Zubringer ausweisen. Bei Packstationen
  den zusätzlich betrachteten oder fehlenden Abholverkehr kenntlich machen.
  Reine Teststandorte und angenommene Preise als solche ausweisen.
- [ ] **07 · Später Konfigurationen optimieren.** Zuerst eine kleine Menge
  zulässiger Varianten vollständig durchrechnen. Dann Standorte,
  Kooperationen, Quellen, Zielregeln, Gebiete, Flotten und Wellen variieren.
  Eine Vorauswahl nach FOCA gegen die vollständige Suche testen. Varianten
  über weitere Tage und Seeds prüfen. Kosten je Zustellung, Servicequalität,
  Van-Reserve und motorisierte Kilometer als getrennte Ziele zeigen.
  Energie und Emissionen nur mit belastbaren Verbrauchswerten ergänzen.
  Das Ergebnis sind wiederverwendbare Szenariodateien für die besten
  geprüften Kombinationen. Eine Gewichtung der Ziele bleibt offen.

**Aufgabenteilung.** HAGRID löst die Regeln auf und führt die Paketbilanz.
jsprit 1.8 plant die flexiblen Touren. Bei der Tram gilt der Fahrplan.
MATSim Freight und QSim liefern die tatsächlichen Fahrten für die Prüfung
der Übergaben. Die Abbildung des Schienenbetriebs in QSim ist beim Ausbau
festzulegen. MATSim Freight Logistics/LSP wird relevant, wenn mehrere
Transportstufen gemeinsam geplant werden sollen. Neues Betriebsverhalten
benötigt jeweils eine Implementierung und einen Test. Weitere Kombinationen
bereits unterstützter Bausteine sollen allein mit der JSON-Datei auskommen.

**Laufzeit und RAM** werden bei jeder Änderung einzeln mitgemessen.
Für eine technische Optimierung bleiben Suchbudget und Tourenqualität
gleich. Bei einer neuen Logistikvariante dürfen sich Touren ändern.
Die ursprüngliche Nachfrage und die vollständige Zustellung bleiben
verbindlich. Die [Prüfungen für den regionalen Vergleich](2026-12-26-hagrid-bicycle.md#technische-prüfungen-für-den-regionalen-vergleich)
beschreiben Messbedingungen und Gegenproben.

## Bisherige Umsetzung und Messungen mit jsprit 1.8

Die nachfolgenden Einträge dokumentieren den ersten Ausbau und seine
Prüfungen. Für neue Logistikkonzepte gilt der gemeinsame Umsetzungsplan oben.

> **For agentic workers:** Use superpowers:executing-plans for each implementation session. Track changes and checks in this document. Keep benchmark runs sequential.

## Arbeitsstand des ersten Ausbaus

Ausgangsstand auf `codex/jsprit-18-hagrid-fixes` ist `5f7de94`. Die Schritte sind nach Abhängigkeiten geordnet. Unabhängige Entwicklung ist möglich, wenn jede Messung mit einem isolierten Build und ohne gleichzeitigen Benchmark erfolgt. Ein Häkchen bedeutet, dass auch die zugehörigen Prüfungen bestanden sind.

| Stand | Paket | Zuordnung und Ergebnis |
|---|---|---|
| [x] | Straßen und statische Wege | Konzept 0, [Messung E](2026-12-23-hagrid-network-results.md). 10 km Straßenpuffer, 137.289 Links, 201.725 Pakete. Dynamische Kosten bleiben zeitabhängig. |
| [x] | Gemeinsamer Worker-Pool | Routing 1 und 2. Gleiche Suchbudgets und ein fester Pool für Zustellung und Versorgung. Getrennte Kosten für Transfers. |
| [x] | Status und Suche | Routing 3. Gemeinsamer Zeitgeber, keine Heartbeat-Threads pro Carrier. Einzelsuche nur bei gleicher fachlicher Operation gemeinsam nutzen. |
| [x] | Prüfung und Skalierung | Routing 5 und 6. Geänderte Pläne sicher erkennen. Threadzahl und Reihenfolge einzeln vergleichen. Konkurrierende Wegsuchen messen, Kosten nur bei belegter Doppelarbeit ändern. |
| [x] | Neuplanung | Routing 4 und Konzept 2. Erfolg erst nach gültigem Plan markieren. Worker je Lauf, Kosten je Iteration und Modus. Erster Fehlversuch, Wiederholung, Shutdown und geänderte Fahrzeiten sind eigene Prüffälle. |
| [x] | Szenariostart | Routing 7 und Konzept 3. [Eine JSON-Datei](2026-12-23-hagrid-scenario.example.json), strikte Prüfung und Übergabe an beide Stufen. Varianten ohne Rad bleiben ohne Radnetz lauffähig. |
| [x] | Radnetz | Konzept 1 und 2. Modusnetze, exakte Radkosten, gültige Hin- und Rückwege, konsistente IDs bis QSim. Quelle, Richtung und Zugang unabhängig vom Modusfeld prüfen. Geprüft für den lokalen Ausschnitt. Die regionale Datengrundlage gehört zur Abnahme. |
| [x] | Paketherkunft und Zuteilung | Konzept 3 und 4. Herkunft, Segment, Gewicht und stabile Paketidentität vor der Bündelung sichern. Geteilte Kapazitäten nur einmal verbuchen. |
| [x] | Radplanung und Reserve | Konzept 4 und 5. Endliche Flotten, eine Tour pro Fahrzeug und Welle, Schicht, Zeitfenster und Reichweite einschließlich Rückweg. Bei fachlich erfolgloser Suche die betroffene Gruppe einmalig zur Van-Reserve umbuchen. Technische Fehler abbrechen. |
| [x] | Versorgung und Bilanz | Konzept 5. Erst nach endgültiger Radplanung Zubringer und Van-Versorgung aufbauen. Eingänge, Weitertransport und letzte Zustellung pro Paket und Betreiber abgleichen. |
| [x] | Übergabe und Ergebnis | Konzept 6. Vorabend, Morgen und Zustellung in Modellzeit abgleichen. Letztes Entladeende plus Bearbeitung bestimmt den frühesten Radstart. Java, Python und Bericht müssen Mengen, Fahrzeuge und einmalige Kosten gleich ausweisen. |
| [ ] | Abnahme | Konzept 7 und Routing-Abschluss. Vier Varianten mit identischer Nachfrage, vollständiger Kette, XML-Rundlauf, QSim und Neuplanung. Vergleich des vollständigen Regionalfalls gegen E. |

## Zentrale Festlegungen

- `run.activeVariants` bestimmt die Reihenfolge. Eine Variante schaltet die Bündelung und die aktiven Ketten unabhängig. Jeder Standort, Betreiber und jede Stufe haben eine stabile Identität. Unbekannte Typen und mehrdeutige Zuordnungen sind Eingabefehler.
- Priorität für Suchparameter haben explizite Angaben der Stufe bzw. die dokumentierten JVM-Optionen, gefolgt von den optionalen gemeinsamen Routingwerten und den bestehenden Vorgaben. Die gewählten Werte werden pro Lauf festgehalten. Der Vergleichs-Seed für die Nachfrage darf unabhängig vom Such-Seed bleiben.
- Die Zuteilung verwendet Herkunftsanbieter und zustellenden Betreiber getrennt. Niedrigere Prioritätszahl, kürzerer zulässiger Hin- und Rückweg und stabile IDs lösen Konflikte. Radwegpuffer 3 km und tatsächliche Einsatzreichweite sind getrennte Größen.
- Bei 100 gepoolten Paketen und 30 Radpaketen erzeugt die direkte Quelle am Gateway 70 Weitertransporte zum Depot. Liegt die Quelle am Depot, kommen dort 100 an. Beide Fälle enthalten 30 Zubringerpakete, genau 100 letzte Zustellungen und bei 0,125 EUR bzw. 0,10 EUR genau 15,50 EUR Umschlagkosten.
- Künftige Packstationen und Paketshops sind alternative Ziele, eine Cargo-Tram ist eine fahrplangebundene Transportstufe. Die Erweiterungsgrenzen aus dem Konzeptplan bleiben erhalten. Die gemeinsame Optimierung der Konzepte folgt später.

## Prüfung jeder Änderung

1. Einen fehlschlagenden gezielten Test oder den konkreten Messbedarf festhalten. Nur den betreffenden Produktionsschritt ändern. Eingabestand, JVM-Limits, Workerzahl, Seed, Iterationen und Cachezustand dokumentieren.
2. Die Tests des Schritts und den passenden Messfall ausführen. Prozesslaufzeit in Sekunden, höchsten Windows-Arbeitssatz in MiB und Tourenqualität gegenüber dem vorigen vergleichbaren Stand ausweisen. Beim Wechsel der fachlichen Aufteilung die geänderten Touren nach Stufe und die unveränderte Paketbilanz belegen. Reine Parser-, Prüf- oder Importzeiten separat benennen.
3. Für unveränderte Tourenplanung die 73 Carrier aus dem Routingplan mit 4.982 Services verwenden. Gleiche ausgewählte Pläne einschließlich Fahrzeugen, Servicefolge, Links, Zeiten, Scores und tatsächlich beendeter Iterationen verlangen. Für Neuplanung, Kosten und neue Transportketten zusätzlich repräsentative Fälle der betroffenen Stufe ausführen. Bei Abweichungen die erste betroffene Stufe untersuchen.
4. Über 439 Carrier ab Nachfrageerstellung gilt E mit 993,65 s, 5.150,1 MiB und 1.686 Touren als historische Referenz. Die damalige Rechnerlast ist nicht reproduzierbar. Den 73-Carrier-Fall, einen einzelnen QSim-Test und den Regionaldurchlauf getrennt ausweisen. Kein Geschwindigkeitsversprechen bei unstabilen Laufzeiten.
5. Keine Freigabe mit fehlenden oder doppelten Paketen, falschen Verkehrsmitteln, unerlaubten Abfahrten, Überlastung, fehlenden Services oder stehen gebliebenen Fahrzeugen. Bei unzureichenden Realdaten den geprüften Bereich und die noch fehlenden Eingaben benennen. Testdaten sind keine freigegebenen Standorte oder Fahrzeugdaten.

## Messprotokoll

Der stabile Pool-Ausgangsstand wurde mit 434 HAGRID-Tests und den dokumentierten [vierzehn Poolläufen](2026-12-24-hagrid-routing-parallelism.md) geprüft. Die beiden ausgewählten Läufe benötigten 148,00 und 140,74 s, der Spitzenwert lag bei 3.470,2 und 3.226,0 MiB. Alle 233 Touren waren gleich.

### Messreihe vom 24. Dezember

Für die folgenden Vergleichsläufe wurden derselbe Ausschnitt der 24 Zustell- und 49 Versorgungs-Carrier aus E, jsprit 1.8 mit acht maximalen Iterationen, Seed 42 und 12 GiB Java-Heap verwendet. Es gab keinen warmen Carrier-Cache. Gemessen wurden die gesamte Prozesslaufzeit und der höchste Windows-Arbeitssatz des Java-Prozesses. Für jeden Lauf waren die 4.982 Services, 233 Touren, alle ausgewählten Pläne und die tatsächlich beendeten Iterationen identisch. Die Rechnerlast schwankte. Es handelt sich um einzelne Beobachtungen.

| JVM-Prozessoren | Worker | Laufzeit [s] | Routing [s] | Peak [MiB] | CPU [s] |
|---:|---:|---:|---:|---:|---:|
| 10 | 8 | 195,969 | 179,470 | 3.323,3 | 370,39 |
| 22 | 4 | 93,343 | 80,636 | 1.930,6 | 329,84 |
| 22 | 6 | 77,656 | 65,016 | 2.194,9 | 343,94 |
| 22 | 8 | 86,257 | 72,709 | 2.700,3 | 447,34 |
| 22 | 10 | 64,951 | 53,642 | 3.164,9 | 410,86 |
| 22 | 12 | 65,448 | 52,865 | 3.529,6 | 416,59 |
| 22 | 16 | 62,706 | 52,213 | 3.490,2 | 397,72 |
| 22 | 20 | 66,781 | 54,780 | 3.543,9 | 420,02 |

Der erste Lauf ersetzt die einzelnen Heartbeats durch einen gemeinsamen Zeitgeber. Bei derselben CPU-Affinität wie im bisherigen Poolvergleich ist kein Zeitgewinn belegt. Für die Threadreihe mit 22 sichtbaren Prozessoren wurde auch die Bindung an acht logische Prozessoren aufgehoben. Deshalb eignet sich die erste Zeile nicht als Referenz für den Effekt der Workerzahl. Die 16 Worker waren einmalig am schnellsten, sechs hatten unter den Läufen unter 80 s den kleinsten Speicherbedarf.

Eine getrennte instrumentierte Messung mit JFR in der ersten Umgebung dauerte 184,396 s und benötigte 3.215,8 MiB. Bei 1.158.588.252 Cachezugriffen führten 1.191.720 Fehltreffer zu **null** verworfenen parallelen Berechnungen desselben Schlüssels. Für zusätzliche Sperren oder einen anderen Cache gibt es hier keinen Befund. Ein Vergleich der Laufzeit ist wegen der zusätzlichen Messinstrumentierung unzulässig.

Die beiden Suchprofile bleiben erhalten. Die gemeinsame Prüfung vollständiger Pläne liegt in `RoutingSolutions`. Step A nutzt statische Netzpreise und die konfigurierte Konstruktionsheuristik. Step B setzt zusätzlich Aktivitätskosten, dynamische Fahrzeiten, eigene Abbruchkriterien und eine Rückfallprüfung ein. Die beiden Konfigurationen zusammenzulegen würde die geprüfte Sucharbeit verändern.

### Getrennte Funktionsmessungen

Jede Zeile verwendet einen frischen Prozess. Zeit und RAM betreffen nur den angegebenen Prüffall inklusive JVM-Start. Die Messwerte lassen sich weder addieren noch auf die Gesamtregion hochrechnen.

| Änderung | s | MiB | Beobachtung |
|---|---:|---:|---|
| Szenariostart vor JSON | 5,043 | 153,6 | 2 Touren, je −210 Score |
| Felder und Prüfung | 4,589 | 153,5 | gleich |
| Auflösung der Variante | 4,947 | 157,6 | gleich |
| Start und Parameterübergabe | 4,722 | 153,3 | gleich |
| JSON ohne optionale Suchwerte | 4,281 | 158,4 | gleich |
| JSON mit gleichen expliziten Suchwerten | 5,364 | 157,0 | gleich |
| Zwei Modusschleifen vor der Korrektur | 4,929 | 152,73 | Van 200 m in 20 s, Rad irrtümlich als Auto 200 m in 40 s |
| Korrigierter Fahrzeugtyp | 4,463 | 152,68 | Rad nutzt weiterhin Autokanten |
| Mit XML-Eingaben, altes Netz | 5,265 | 158,38 | 2 Touren, beide auf Autokanten |
| Mit XML-Eingaben und getrennten Netzen | 5,201 | 158,54 | Van unverändert, Rad 440 m in 88 s auf Radkanten |
| Pakettest vor Herkunftserfassung | 5,633 | 165,7 | 104 Van-Pakete, 699,44 kg, 3 Touren |
| Mit Herkunft und stabilem Index | 5,619 | 166,7 | gleiche Paketdaten und 3 Touren |
| Mit vorbereitetem Ringnetz | 4,856 | 167,0 | 104 Van-Pakete, 699,44 kg, 3 Touren |
| Vergleichs-Seed 42 | 5,006 | 167,5 | 104 Van-Pakete, 529,13 kg, 3 Touren |
| Mit Zuteilung | 5,127 | 166,7 | 84 Van- und 20 Radpakete, 529,13 kg, 2 Van- und 2 Radtouren |
| Erzwungene Rückstufung | 5,354 | 165,7 | 104 Van-Pakete, 529,13 kg, 3 Touren |

Die Modellvergleiche blieben ohne offene Aufträge. Der Pakettest nutzt acht Stopps mit je vier DHL-, sechs Hermes- und drei UPS-Paketen sowie euklidische Tourkosten. Ab dem Vergleichs-Seed bleiben die Gewichte identisch. Der Wechsel vom bisherigen Zufallsstrom zum Vergleichs-Seed ändert die einzelnen Gewichte absichtlich. Die zwei zusätzlichen Radtouren ersetzen eine Van-Tour. Zubringer sind in diesem isolierten Prüffall noch nicht enthalten.

Im [Netztest am Almstadtweg](../../../runs/hannover/bike/README.md) waren 156 von 156 gerichteten Knotenpaaren erreichbar. Der direkte Import benötigte 2,314 s und 442,6 MiB, die Zugangsprüfung 2,763 s und 445,9 MiB, der Abgleich mit Export 2,901 s und 468,7 MiB. Vier unzulässige Richtungen der kleinen Negativprobe wurden entfernt. Die Prüfung deckt 24 gerichtete Links in Hannover-Linden ab. Die Daten eignen sich nur für einen lokalen Versuch.

### Weitere Routingvergleiche

Auf dem 73-Carrier-Ausschnitt mit 22 sichtbaren Prozessoren blieben in diesen drei Messungen alle Pläne, 4.982 Services, 233 Touren und die Anzahl ausgeführter Iterationen gleich.

| Änderung | Worker | Laufzeit [s] | Routing [s] | Peak [MiB] | CPU [s] |
|---|---:|---:|---:|---:|---:|
| Seed und Suchoptionen über gemeinsame Einstellungen | 8 | 75,423 | 64,998 | 2.469,9 | 390,64 |
| Versuchsweise größte Carrier zuerst | 10 | 69,155 | 57,600 | 2.690,7 | 446,62 |
| Kontrolle mit bisherigem Wechsel großer und kleiner Carrier | 10 | 67,067 | 55,597 | 3.115,6 | 413,45 |

Der Sortierversuch brachte keinen Zeitgewinn. Die bisherige Reihenfolge und der feste Worker-Pool bleiben bestehen. Die Dateieinstellung `routing.threads` begrenzt dessen Größe.

### Neuplanung in Step B

Jede Zeile enthält zwei erzwungene Neuplanungsrunden mit je 16 Carriern und 10 bzw. 15 s je Link sowie die QSim-Iterationen 24 bis 26 mit 32 Auto-Carriern. Verwendet wurden vier sichtbare Prozessoren, 1.500 MiB maximaler Heap, Seed 42 und maximal acht Suchiterationen. Die Vergleichsgrößen sind 64 Planprotokolle und 896 Ereignisse je QSim-Iteration. Bei gleichzeitig eintretenden Ereignissen darf sich die Ausgabe-Reihenfolge unterscheiden. Insgesamt 19 Carrier wurden während QSim erneut durch jsprit geplant. Alle Touren und Services endeten. MATSim hat auch in der Referenz einmal die Endzeit der letzten Fahreraktivität auf unendlich korrigiert.

| Stand und Verzeichnis | Zeit in s | CPU in s | Peak in MiB | Planabweichungen | Abweichende Ereignisse nach Sortierung |
| --- | ---: | ---: | ---: | ---: | ---: |
| Referenz `reference` | 12,517 | 12,266 | 249,95 | 0 | 0 |
| Fehlerbehandlung `mark2` | 12,503 | 12,391 | 257,57 | 0 | 0 |
| Zubringerausschluss `feeder` | 12,180 | 12,250 | 256,58 | 0 | 0 |
| Modale Kosten und Neuplanung `modal` | 10,844 | 10,812 | 215,99 | 0 | 0 |
| Pool je Controller `pool` | 10,546 | 10,891 | 256,62 | 0 | 0 |
| Kontrolle mit einem Worker `serial` | 10,529 | 10,656 | 256,50 | 0 | 0 |
| Gemeinsamer Stand einschließlich Reichweite und Seed-Option, `combined` | 10,045 | 10,609 | 253,80 | 0 | 0 |

Bei erfolgloser Neuplanung bleibt die alte Auswahl erhalten. Die Erfolgsmarkierung wird erst nach gültigem Plan gesetzt. Der Fehler wird gemeldet. Die erzwungenen Tests für den Radmodus mit und ohne Auto-Zonencache, die Rückfahrt und den Ausschluss der Zubringer sind separat von diesen Zeitmessungen.

### Versorgung mit und ohne Radpakete

Fester Bedarf, zwei Straßenknoten, 1 GiB maximaler Heap, vier sichtbare Prozessoren, ein Routing-Worker, acht Iterationen und Seed 42. Der Abschnitt umfasst Versorgungsaufbau, XML-Ausgabe, gegebenenfalls Mengenprüfung und Routing der Versorgung. Zustellfahrten und QSim sind hier ausgeklammert.

| Fall und Messordner | JVM s | Abschnitt s | Peak MiB | Eingang / Transfer / Zubringer in Paketen | Aufträge / Touren | Strecke m | Fahrzeit s |
| --- | ---: | ---: | ---: | --- | --- | ---: | ---: |
| WL vorher, legacy | 7,714 | 1,404 | 164,2 | 100 / 100 / 0 | 2 / 2 | 600 | 62 |
| WL nach Fahrzeugtyp, red-source | 5,624 | 1,059 | 164,9 | 100 / 100 / 0 | 2 / 2 | 600 | 62 |
| WL nach Versorgung, source-ready | 4,843 | 0,878 | 162,5 | 100 / 100 / 0 | 2 / 2 | 600 | 62 |
| WL nach Bilanz, balanced | 4,705 | 0,781 | 163,5 | 100 / 100 / 0 | 2 / 2 | 600 | 62 |
| Gemischt vorher, mixed-before | 5,712 | 1,057 | 167,0 | 70 / 70 / 0 | 2 / 2 | 400 | 42 |
| Gemischt nach Versorgung, source-ready | 4,979 | 0,986 | 165,3 | 100 / 100 / 30 | 4 / 4 | 800 | 82 |
| Gemischt mit Bilanz, balanced | 4,483 | 0,919 | 165,0 | 100 / 100 / 30 | 4 / 4 | 800 | 82 |

Die frühere gemischte Versorgung unterschlug die 30 Radpakete schon beim Eingang. Die zwei zusätzlichen Touren bringen 20 und 10 Pakete vom Depot zum Mikrohub. Bei direkter Quelle am Gateway fahren 70 Pakete zum Depot. Beide geprüften Ketten haben 100 Eingänge, 100 letzte Zustellungen und 15,50 EUR Umschlagkosten. Nach vollständiger Rückstufung entfallen Zubringer und Mikrohubgebühr.

### Zeitkette und Auswertung

Die folgenden Messungen arbeiten mit feststehenden Touren und enthalten den jeweiligen Prozessstart. Die Java-Prozesse verwenden vier sichtbare Prozessoren und 512 MiB Heap.

| Fall | Sekunden vorher → nachher | MiB vorher → nachher | Qualität |
| --- | ---: | ---: | --- |
| QSim mit XML-Rundlauf, ein Tag, 2 Zubringer und 1 Rad | 8,731 → 9,524 | 201,2 → 195,9 | Alle 18 Freight- und Linkereignisse einschließlich IDs, Reihenfolge und Zeiten identisch. 3 Tourenden, 3 Serviceenden, 6 Linkeintritte auf je 100 m, kein steckengebliebener Agent. |
| 500 identische Ereignisfolgen über den MATSim EventsManager | 3,742 → 3,481 | 112,0 → 117,9 | Je 3 Touren. Abfahrten 27.900 / 27.900 / 30.600 s, 3 + 2 Pakete auf den Zubringern, 5 auf dem Rad. Vorher kein Mikrohubnachweis, danach 500 erfolgreiche Prüfungen mit Reset. |
| 500 Kostenberechnungen und ein Szenariobericht | 4,934 → 4,172 | 131,1 → 129,4 | 3 Touren, 5 B2C-Pakete. Zusätzlicher Score 0 → −1,00 bei 5 × 0,20 EUR, keine zweite Gebühr am Rad. |
| Java-Dashboard, 4.000 Linkeintritte auf zwei festen Touren | 3,244 → 3,230 | 109,8 → 111,4 | Vorher alle 4.000 Ereignisse der Zustellung zugeordnet, danach je 2.000 für Rad und Zubringer. |
| Python-Ereignisauswertung derselben zwei Touren | 1,970 → 1,951 | 100,9 → 101,0 | Gleiche Korrektur. Ein Kundenfahrzeug statt zwei, 5 Pakete. |

### Radplanung und Rückfall auf Vans

Die Reichweite wird während der Einfügung in jsprit und nach dem Routing mit Rückfahrt geprüft. Im Grenzfall sind 400 m zulässig und bei 399 m bleibt ein Auftrag offen. Die letzte isolierte Prüfung vor der Einfügegrenze ergab 37 von 38 bestandenen Tests in 7,685 s bei 167,0 MiB. Danach bestanden alle 38 in 7,874 s bei 166,9 MiB. Mit den Parallelitätstests bestanden 46 Prüfungen in 7,943 s bei 167,3 MiB. Die 55 Prüfungen der Suchoptionen benötigten 9,230 s und 170,1 MiB.

Zwei Fälle mit sehr kleinen Van-Mengen belegen, dass die Restmenge weder gelöscht noch über Depotgrenzen hinweg zusammengelegt wird (5,094 s, 167,5 MiB). Beim Kundenabstand sind 50 m zulässig. Bei 50,01 m bleibt das Paket mit `NO_SERVICE_LINK` beim Van (19 Prüfungen, 5,971 s, 167,4 MiB).

jsprit 1.8 normalisiert die Anforderung `cargoBike` zu `cargobike`. Die frühere strikte Zeichenkettenprüfung verwarf hierdurch vollständige Radtouren. Vor der Korrektur scheiterten drei der acht Integrationsfälle, danach bestanden alle acht in 23,471 s bei 561,7 MiB. Ein weiterer Test erzwingt eine Schicht, die für ein einzelnes Paket reicht, aber für den gemeinsamen Stopp zu kurz ist. Beide Radpakete kommen mit `BIKE_PLAN_INFEASIBLE` zum Van, das schwere Paket behält `PARCEL_WEIGHT`. Die Versorgung enthält keinen Zubringer. Alle neun Fälle bestanden in 51,603 s bei 240,9 MiB. Die beiden Testmengen unterscheiden sich.

### Vier Varianten auf einem kurzen Netz

Einzelprozesse mit maximal 2 GiB Heap, vier sichtbaren Prozessoren, zwei Workern, Seed 42, acht Suchiterationen und einer QSim-Iteration einschließlich XML-Rundlauf. Geprüft sind die drei gleichen Paket-IDs mit 1, 2 und 12 kg, zwei Anbieter, ein synthetischer Straßenring und das reale Radteilstück am Almstadtweg. Die Radvarianten verwenden den archivierten Fahrzeugtyp mit 23 Plätzen und rund 15 km/h. Flotte, Straßenring und Standort sind Testannahmen. Das OSM-Netz stammt vom 1. Januar 2026 und der Nachfragetag vom 13. Mai 2025.

| Variante | Laufzeit [s] | Peak [MiB] | Van / Rad | Eingang / Weitertransport / Zubringer | Geplante Strecke über alle Stufen [m] |
|---|---:|---:|---:|---:|---:|
| Basis | 11,983 | 210,8 | 2 / 0 | 2 / 0 / 0 | 1.600,00 |
| White Label | 13,870 | 225,5 | 2 / 0 | 1 / 1 / 0 | 1.600,00 |
| Lastenrad | 12,651 | 207,8 | 1 / 1 | 2 / 0 / 1 | 2.037,96 |
| Kombination | 13,890 | 211,0 | 1 / 1 | 1 / 1 / 1 | 2.037,96 |

Der Zustellplan enthielt jede der drei Paket-IDs genau einmal. Jede geplante Tour und jeder Service endete in QSim, kein Fahrzeug blieb stehen. Das Rad ersetzte eine Van-Tour, der Zubringer kam hinzu. Auf beiden Radläufen endete die Entladung um 07:49:22 Uhr. Der Umschlag dauerte 900 s und kostete 0,20 EUR für zwei Pakete. Bis zum Radstart um 08:30 Uhr blieben nach der Bearbeitung 25 min 38 s. Der Zubringer nutzte 2 von 160 Plätzen und das Rad 2 von 23. Wegen dieser kleinen Auslastung und des künstlichen Straßennetzes erlaubt der Test keine Aussage über den wirtschaftlichen Vorteil einer Variante in Hannover.

### Regionaler Abgleich E gegen F

Gemessen wurde Step A von der Generierung bis zu den gerouteten XML-Dateien. Der Regionallauf enthält keine QSim. Die Referenz E stammt vom 23. Dezember. F verwendet den gemeinsamen Build mit korrigierter Modusprüfung, Mengenbilanz und Kostenfabrik. Der Aufruf `RegionRun` wählt ausdrücklich alle 21 Gemeinden und das Basiskonzept ohne White Label und Rad. Die späteren Änderungen am JSON-Gebietsfilter und an den Rad-Zwischenständen sind separat geprüft. Der Referenzfall verwendet weder den JSON-Gebietsfilter noch Radzuweisungen.

Gleich waren der 13. Mai 2025, das vorbereitete Straßennetz mit 137.289 Links, die Eingabedateien, die Laufkennung `BASECASE_13052025_NETAB`, Fahrzeuggröße `160_l`, der Amazon-Versatz um eine Stunde, Seed 42 für jsprit, acht Suchiterationen, acht Routing-Worker, zehn der JVM gemeldete Prozessoren, 12 GiB maximaler Heap und deaktivierter Carrier-Cache.

| Messgröße | E | F |
|---|---:|---:|
| Laufzeit [s] | 993,65 | 2.190,66 |
| Prozess-CPU [s] | 7.228,64 | 9.660,48 |
| Höchster Windows-Arbeitssatz [MiB] | 5.150,1 | 4.780,6 |
| Höchste beobachtete Heap-Belegung vor GC [MiB] | 4.573 | 4.245 |
| Zustell-/Versorgungstouren | 1.556 / 130 | 1.556 / 130 |
| Kundenservices / Pakete | 78.786 / 201.725 | 78.786 / 201.725 |
| Zustellung [km] | 84.851,192 | 84.836,703 |
| Versorgung [km] | 8.755,317 | 8.755,317 |
| Fahrzeit Zustellung [s] | 8.202.451 | 8.201.161 |
| jsprit-Score Zustellung | −327.106,461 | −327.100,862 |
| jsprit-Score Versorgung | −85.271,804 | −85.271,804 |
| Frühe Abfahrten / verspätete Bedienungen / späte Rückkehr im Plan | 0 / 0 / 0 | 0 / 0 / 0 |

F brauchte 1.197,01 s länger (+120,5 %) und 369,5 MiB weniger Prozessspeicher (−7,2 %). Die CPU-Zeit stieg um 33,6 %. Pro Sekunde Laufzeit verbrauchte F im Mittel 4,41 CPU-Sekunden und E 7,28. Ein Teil der Laufzeitdifferenz fällt mit deutlich geringerer effektiver Parallelität zusammen. Die historische Messung isoliert deren Ursache nicht. Der Befund belegt keine Beschleunigung.

**Die Pläne sind nicht vollständig identisch.** `compare_networks.py` meldete einen Unterschied und beendete sich mit Code 1. Beide Einzelprüfungen waren vollständig und die Mengen an 21 Depots ausgeglichen. Der erste Unterschied liegt in der Zusammenlegung kleiner Carrier vor der Tourensuche. In den ungerouteten XML-Dateien sind 388 von 390 Zustell-Carriern bytegleich. Genau der Service `service_B2B_dhl_30669_0` mit acht Paketen, 900 s Bedienzeit und Link `158242` wechselte von `dhl_30855_0` (Garbsen) zu `dhl_30855_1` (Wedemark). Alle Merkmale einschließlich der Gewichte blieben erhalten. Das gilt auch nach der Stoppzusammenlegung.

Die alte Zusammenlegung nach Anbieter konnte den vorab bestimmten Standort wechseln. Jetzt müssen Anbieter und bereits zugewiesenes Depot übereinstimmen. Das ist eine gewollte fachliche Korrektur. Zwei Versorgungsaufträge ändern ihre Mengen um jeweils acht. Garbsen erhält im betroffenen Auftrag 1.210 statt 1.218 Pakete und Wedemark 126 statt 118. Alle 49 ausgewählten Versorgungspläne behalten Fahrzeug, Bedienfolge, Routen, Zeiten und Score. Der Unterschied von 14,489 km tritt bei den zwei betroffenen Zustell-Carriern auf. Der strenge Planvergleich bleibt aktiv.

### Gemeinsame Szenarioprüfung

Der JSON-Start für `hannover_region` wendet jetzt den Geometrie- und PLZ-Filter auf alle 21 explizit genannten Gemeinden an. Das frühere `ALL` umging die Filterung. Im Messdatensatz stehen 201.747 Pakete vor und 201.725 nach der Filterung. Die Stadt bleibt auf Hannover beschränkt.

Im ersten Radlauf erschienen lediglich die Van-Pakete in den beiden XML-Zwischenständen. Die korrigierten Momentaufnahmen vor und nach dem Zusammenfassen der Stopps schließen die Radservices ohne Touren ein. Die Versorgung plant weiterhin auf der endgültigen Zuteilung. Ausgefallene Radwellen sind aus beiden Momentaufnahmen entfernt.

Die vier gemeinsamen Tests lesen die ausgelieferte Beispieldatei mit allen vier Varianten. Die Zugänge werden auf das Testnetz gesetzt. Jeder Fall prüft dieselben drei Paket-IDs vor und nach der Zusammenfassung sowie im ausgewählten Plan. In beiden Radfällen bleiben zwei Pakete auf dem Rad und das 12-kg-Paket in der Van-Reserve. Die Simulation läuft in den Iterationen 24 bis 26 bei den Strategiegrenzen eines 100-Iterationen-Laufs. Die eigene Radstrategie wird zusätzlich separat mit und ohne Zonencache erzwungen. Mit der Schicht-, Depot- und Netzprüfung bestanden 11 Fälle in 69,569 s bei 263,4 MiB.

Die Eingabeprüfung mit `--validate-only` brauchte für die vier Varianten zusammen 38,719 s und 944,3 MiB. Sie verwendete eine separate Kopie der regionalen Fahrzeugdatei mit dem archivierten Radtyp, das regionale Straßennetz und den lokalen Radabschnitt. Die Prüfstelle bei 548525,355 / 5803087,887 m (EPSG:25832) fand Straßenlink `1717174` und Radlink `cb_139151589_1524991337_25529748`. Die Prüfung schrieb nur ein Log. Sie belegt keine reale Mikrohubnutzung an diesem Standort.

### Direkter Vorher-nachher-Vergleich der Tourensuche

Um die veränderte Rechnerlast und den Modellunterschied beim kleinen DHL-Carrier vom Einfluss der Suche zu trennen, wurden die Java-Quellen von `5f7de94` und der Endstand separat kompiliert und unmittelbar nacheinander ausgeführt. Beide Starts nutzten dieselben ungerouteten Eingaben aus E mit 24 Zustell- und 49 Versorgungs-Carriern. Die acht Worker liefen ohne zusätzliche CPU-Bindung mit zehn der JVM gemeldeten Prozessoren, 12 GiB maximalem Heap, acht Suchiterationen, Seed 42 und kaltem Carrier-Cache.

| Stand | Prozess [s] | Routing [s] | CPU [s] | Peak [MiB] | Services | Touren |
|---|---:|---:|---:|---:|---:|---:|
| `5f7de94` | 128,856 | 102,922 | 516,09 | 3.339,1 | 4.982 | 233 |
| Gemeinsamer Stand | 148,846 | 126,340 | 537,53 | 2.874,9 | 4.982 | 233 |

Die ausgewählten Pläne aller 73 Carrier einschließlich der tatsächlich beendeten Suchiterationen stimmten in beiden Läufen mit dem bisherigen Poolvergleich überein. Das Paar ergab 464,2 MiB weniger Spitzenverbrauch (−13,9 %), 19,990 s mehr Prozesslaufzeit (+15,5 %) und 21,44 s mehr CPU-Zeit (+4,2 %). Wegen der schwankenden Rechnerlast lässt sich aus einem Paar kein stabiler Effekt ableiten. Es bleibt beim einzigen festen Worker-Pool. Weder der Pool noch die jsprit-Sucharbeit wurden anhand dieser zwei Läufe verändert.

### Zwischenstände und Netzzuschnitt separat nachgemessen

Zur Kontrolle der beiden späteren Eingriffe wurden die beiden Radvarianten des Almstadtweg-Versuchs mit derselben eingefrorenen Testklasse, identischen JVM-Grenzen, acht Suchiterationen und einer QSim-Iteration erneut gemessen. Die XML-Kontrolle nach dem Prozess prüft die drei IDs im ungerouteten, zusammengefassten und gerouteten Zustand.

| Variante | Ausgang [s / MiB] | Vollständige XML-Zwischenstände [s / MiB] | Zusätzlich Zuschnitt und XML-Schreiben [s / MiB] |
|---|---:|---:|---:|
| Lastenrad | 12,651 / 207,8 | 26,244 / 210,2 | 26,057 / 210,7 |
| Kombination | 13,890 / 211,0 | 23,061 / 265,6 | 26,913 / 212,1 |

Fahrzeugarten, Tourenzahl, Paket-IDs im Endplan, Scores, Distanzen und beobachtete Übergabezeiten blieben je Variante gleich. Die beiden Zwischenstände enthalten nun auch die Radpakete. Die 24 Kanten liegen alle innerhalb des Bediengebiets. Das Beispiel prüft den Aufwand des Zuschnitts und das unveränderte Ergebnis. Die tatsächliche Entfernung einer Außenkante, die Vereinigung zweier Standorte, eine Umfahrung außerhalb des Puffers und die Übergabe der laufbezogenen Datei an Step B sind gesonderte Regressionstests. Eine regionale Radnetz-Ersparnis ist damit nicht gemessen.

### Stand der Abnahme

Für eine regionale Radstudie fehlen eine geprüfte Quelle über die Einzugsgebiete der tatsächlich vorgesehenen Standorte, bestätigte Mikrohub- und Flottendaten sowie ein kalibrierter Radtyp. Der regionale Standarddatensatz enthält weder das erforderliche Radnetz noch `ct_cep_bike`. Der Versuchsdatensatz enthält einen archivierten Typ mit 23 Plätzen und einer eingetragenen Länge von 7,5 m. Dieser Wert ist ungeprüft. Der Testpunkt in Linden ist kein bestätigter Betriebsstandort. Die Originaleingaben wurden nicht geändert. Die vier regionalen Durchläufe bis zu den QSim-Ereignissen einschließlich kaltem und warmem Cache bleiben offen. Die [Bedienungsanleitung](../../../runs/hannover/cargobike-microhubs.md) beschreibt Dateistart, Netz, Rollen, Rückfall und Auswertung.

Die Prüfung auf ein leeres Radnetz liegt am Einstieg der aktiven Radplanung. Ein leerer Netzcontainer ohne Fahrzeuge bleibt ladbar. Eine zwischenzeitlich geleerte Quelle überschreibt das vorbereitete Netz des Laufs nicht. Vor dieser Korrektur bestanden drei der vier isolierten Netztests in 22,243 s bei 158,6 MiB, danach alle vier in 16,521 s bei 160,4 MiB. Diese Fälle planen keine Touren.

**Abschlussprüfung vom 24. Dezember 2026.** Der HAGRID-Testlauf im Maven-Reaktor lieferte 94 aktuelle Berichte mit 522 Tests, ohne Fehler oder übersprungene Tests. Die Python-Auswertung und Hannover-Werkzeuge bestanden 143 Tests und neun Untertests. Die Testbefehle ab der Repository-Wurzel waren

```powershell
mvn.cmd -o -B -ntp -pl hagrid/simulation -am '-Dtest=hagrid.**.*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test
python -B -m pytest -q --disable-warnings --tb=short hagrid/simulation/src/hagrid_output_analysis/tests runs/hannover
```

Die Messreihen sind nach fachlicher Änderung getrennt. Der vollständige Regionallauf erfolgte einmal für den gemeinsamen Basisfall. Die übrigen Messungen zeigen die jeweils betroffene Stufe oder einen kleinen Vergleichsfall.

Der vollständige Reaktor ohne Testfilter bestand in 12 min 37 s. Die 94 HAGRID-Berichte enthalten 522 erfolgreiche Tests. Die 92 Freight-Berichte enthalten 263 erfolgreiche und neun bereits mit `@Disabled` markierte Tests in `CarrierPlanXmlReaderV2WithDtdTest`. Keine Fehler. In der Windows-Sandbox scheiterte das dynamische Laden des Mockito-Agenten an der Verbindung zur Test-JVM. Der erfolgreiche Lauf verwendete Java 21.0.7 und Maven 3.9.8 außerhalb der Sandbox mit vorab geladenem Agenten.

```powershell
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=4'
$mockito = "$HOME/.m2/repository/org/mockito/mockito-core/5.14.2/mockito-core-5.14.2.jar"
mvn.cmd -o -B -ntp -pl hagrid/simulation -am "-DargLine=-javaagent:$mockito" test
```

Der zusätzliche Lauf im unveränderten Verzeichnis `hagrid/demand/model` mit `python -B -m pytest -q -p no:cacheprovider` ergab 451 bestandene Tests und einen fehlgeschlagenen Test. Der Windows-Sandbox fehlt die Berechtigung für `os.link` (Fehler 5). Die vorgesehene Ersatzkopie enthält dieselben Bytes, erfüllt aber die Prüfung auf Dateiidentität nicht. Außerhalb der Sandbox bestanden anschließend alle drei Tests aus `tests/test_cache_publish.py`, einschließlich des betroffenen Falls.

### Kontrollvergleich vom 24. Dezember 2026

Für den isolierten Routinglauf einschließlich JVM-Start und Einlesen lagen die Mittelwerte bei **73,794 s für `5f7de94` und 73,042 s für `74821af`**. Die Differenz von 1,0 % liegt innerhalb der Streuung. Der mittlere Spitzenarbeitssatz sank um 5,0 %. Zwei Läufe je Stand belegen keinen stabilen Geschwindigkeitsgewinn. Der frühere Laufzeitunterschied der Gesamtregion trat in der Stichprobe nicht erneut auf. Seine Ursache ist damit offen.

| Reihenfolge | Gesamt [s] | Routing [s] | Prozess-CPU [s] | Peak-Arbeitssatz [MiB] | Sonstige Systemlast [logische Kerne] |
|---|---:|---:|---:|---:|---:|
| A1 · 5f7de94 | 75,537 | 62,575 | 355,484 | 3.545,1 | 9,41 |
| B1 · 74821af | 73,591 | 61,859 | 350,188 | 3.502,4 | 9,51 |
| B2 · 74821af | 72,494 | 61,165 | 358,766 | 3.499,6 | 8,52 |
| A2 · 5f7de94 | 72,052 | 62,056 | 354,344 | 3.824,7 | 8,48 |

Jeweils eigene JVM mit Java 21.0.7, `-Xmx12g -XX:ActiveProcessorCount=10 -Dhagrid.routing.threads=8 -Dhagrid.jsprit.seed=42`, jsprit 1.8 mit höchstens acht Iterationen, Windows-Prozessoraffinität 0, 1, 10 bis 19. Die Lastmessung über alle Prozessoren erfolgte alle 0,5 s. Der Vergleich umfasst 24 nach Servicezahl verteilte Zustell- und 49 Versorgungs-Carrier. Alle vier Läufe lieferten identische ausgewählte Pläne und Iterationszahlen je Carrier, insgesamt 4.982 Aufträge, 103 Zustell- und 130 Versorgungstouren bei 579 Iterationen. Die Stichprobe enthält weder die Nachfrageerzeugung noch QSim.

SHA-256 der eingefrorenen Eingaben im lokalen Versuch `.superpowers/combined/cross73` (Rohdaten, Laufskripte und Protokolle nicht versioniert)

```text
2a5e6f2d0bf35a4d0a16a476f37b0917d558e425271faf3ec1a74df47c400a3f  BASECASE_13052025_NETAB_network_filtered.xml.gz
494ee21c013f9e93ea6264862784c5128c81ab9962dda546d385e37572e6d18c  BASECASE_13052025_NETAB_vehicle_types.xml
d815fb936be13d12fd5756765a4329e97f39e79a89a1a2a9ed0b6bd092580535  delivery.xml
fb846c97169db8c46a9dd17a6fc82c78e96d57671f94cd53049fcdfef5a19391  BASECASE_13052025_NETAB_supply_carriers_split_unrouted.xml
```
