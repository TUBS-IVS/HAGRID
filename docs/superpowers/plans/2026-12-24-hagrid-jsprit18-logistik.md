# HAGRID mit jsprit 1.8 – gemeinsamer Umsetzungsplan

> **For agentic workers:** Use superpowers:executing-plans for each implementation session. Track changes and checks in this document. Keep benchmark runs sequential.

**Ziel** – Dieselbe Nachfrage mit normalen Vans, White Label, Lastenrädern über Mikrohubs und der Kombination beider Konzepte planen, simulieren und vergleichen. Ein Paket hat genau eine letzte Zustellung. Die Zahl der vorangehenden Umschläge hängt von seiner Kette ab.

**Architektur** – Aus einer Szenariodatei entstehen pro Variante eindeutige Betreiber, Quellen und Transportstufen. HAGRID teilt die Pakete vor der Optimierung zu. jsprit 1.8 plant die Touren auf dem jeweils zulässigen Netz. MATSim Freight prüft die zeitlichen Übergaben in jeder Iteration.

**Technik** – Java 21, jsprit 1.8, MATSim Freight 2025.0, SUMO 1.25.0 als Netzvergleich, Jackson, Maven, JUnit 5 und Python.

**Geltungsbereich** – Dieses Dokument führt den [Routingplan](2026-12-24-hagrid-routing-parallelisierung.md) und den [Konzeptplan](2026-12-23-hagrid-cargobike-microhubs.md) zusammen. Beide bleiben als fachliche Spezifikation und Messprotokoll erhalten. Ab jetzt gilt nur die nachstehende Reihenfolge für die Abnahme. Gemeinsame Abschnitte werden einmal umgesetzt. Änderungen am jsprit-Suchverfahren sind ausgeschlossen.

## Arbeitsstand und Reihenfolge

Ausgangsstand auf `codex/jsprit-18-hagrid-fixes` ist `5f7de94`. Die Schritte sind nach Abhängigkeiten geordnet. Unabhängige Entwicklung ist möglich, wenn jede Messung mit einem isolierten Build und ohne gleichzeitigen Benchmark erfolgt. Ein Häkchen bedeutet, dass auch die zugehörigen Prüfungen bestanden sind.

| Stand | Paket | Zuordnung und Ergebnis |
|---|---|---|
| [x] | Straßen und statische Wege | Konzept 0, [Messung E](2026-12-23-hagrid-network-results.md). 10 km Straßenpuffer, 137.289 Links, 201.725 Pakete. Dynamische Kosten bleiben zeitabhängig. |
| [x] | Gemeinsamer Worker-Pool | Routing 1 und 2. Gleiche Suchbudgets und ein fester Pool für Zustellung und Versorgung. Getrennte Kosten für Transfers. |
| [ ] | Status und Suche | Routing 3. Gemeinsamer Zeitgeber, keine Heartbeat-Threads pro Carrier. Einzelsuche nur bei gleicher fachlicher Operation gemeinsam nutzen. |
| [ ] | Prüfung und Skalierung | Routing 5 und 6. Geänderte Pläne sicher erkennen. Threadzahl und Reihenfolge einzeln vergleichen. Konkurrierende Wegsuchen messen, Kosten nur bei belegter Doppelarbeit ändern. |
| [ ] | Neuplanung | Routing 4 und Konzept 2. Erfolg erst nach gültigem Plan markieren. Worker je Lauf, Kosten je Iteration und Modus. Erster Fehlversuch, Wiederholung, Shutdown und geänderte Fahrzeiten sind eigene Prüffälle. |
| [ ] | Szenariostart | Routing 7 und Konzept 3. [Eine JSON-Datei](2026-12-23-hagrid-scenario.example.json), strikte Prüfung und Übergabe an beide Stufen. Varianten ohne Rad bleiben ohne Radnetz lauffähig. |
| [ ] | Radnetz | Konzept 1 und 2. Modusnetze, exakte Radkosten, gültige Hin- und Rückwege, konsistente IDs bis QSim. Quelle, Richtung und Zugang unabhängig vom Modusfeld prüfen. |
| [ ] | Paketherkunft und Zuteilung | Konzept 3 und 4. Herkunft, Segment, Gewicht und stabile Paketidentität vor der Bündelung sichern. Geteilte Kapazitäten nur einmal verbuchen. |
| [ ] | Radplanung und Reserve | Konzept 4 und 5. Endliche Flotten, eine Tour pro Fahrzeug und Welle, Schicht, Zeitfenster und Reichweite einschließlich Rückweg. Bei fachlich erfolgloser Suche die betroffene Gruppe einmalig zur Van-Reserve umbuchen. Technische Fehler abbrechen. |
| [ ] | Versorgung und Bilanz | Konzept 5. Erst nach endgültiger Radplanung Zubringer und Van-Versorgung aufbauen. Eingänge, Weitertransport und letzte Zustellung pro Paket und Betreiber abgleichen. |
| [ ] | Übergabe und Ergebnis | Konzept 6. Vorabend, Morgen und Zustellung in Modellzeit abgleichen. Letztes Entladeende plus Bearbeitung bestimmt den frühesten Radstart. Java, Python und Bericht müssen Mengen, Fahrzeuge und einmalige Kosten gleich ausweisen. |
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

Der stabile Pool-Ausgangsstand wurde mit 434 HAGRID-Tests und den dokumentierten [vierzehn Poolläufen](2026-12-24-hagrid-routing-parallelisierung.md) geprüft. Die beiden ausgewählten Läufe benötigten 148,00 und 140,74 s, der Spitzenwert lag bei 3.470,2 und 3.226,0 MiB. Alle 233 Touren waren gleich.
