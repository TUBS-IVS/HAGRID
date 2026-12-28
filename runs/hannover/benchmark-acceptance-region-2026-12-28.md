# Region Hannover am 13. Mai 2025 mit jsprit 1.8

**Alle vier Szenarien liefern mit wiederverwendeten Plänen dieselben Ergebnisse wie beim ersten Lauf.**
Bei jedem der acht vollständigen Läufe wurden alle 201.725 Pakete im ersten Versuch zugestellt. Kein Fahrzeug blieb hängen. Im Wiederholungslauf sank die gesamte Rechenzeit für die vier Szenarien von 4 h 35 min auf 2 h 30 min. Jeweils eine Messung pro Fall und unterschiedliche Fremdlast begrenzen die Aussagekraft des Zeitvergleichs.

[Messwerte je Prozess und Prüfsummen](benchmark-acceptance-region-2026-12-28.csv) · [Konfiguration](logistics-concepts.json) · [Anleitung](logistics-concepts.md)

## Zeit und Speicher

Die Zeiten umfassen den JVM-Start, Step A einschließlich XML und Step B mit QSim und Neuplanung in den Iterationen 0 bis 26. Die RAM-Spitze ist das Maximum des Windows-Arbeitssatzes der beiden nacheinander gestarteten Prozesse. Sie enthält Speicher außerhalb des Java-Heaps. Die Vorbereitung der Netze mit SUMO, das Bereitstellen der Eingabedateien und die externe Ergebniskontrolle sind ausgenommen.

| Variante | Erstlauf in min | Wiederholung in min | RAM zuerst in GiB | RAM erneut in GiB | Pläne aus Cache |
|---|---:|---:|---:|---:|---:|
| Basis | 77,68 | 46,36 | 7,60 | 5,73 | 434 / 434 |
| White Label | 66,89 | 30,52 | 7,74 | 6,33 | 319 / 319 |
| Lastenrad | 66,02 | 39,96 | 12,19 | 12,28 | 438 / 438 |
| Kombination | 64,82 | 33,06 | 9,79 | 10,61 | 321 / 321 |

Die Erstläufe fanden vor der Korrektur des Cacheformats statt. Anschließend wurde Step A mit leerem Cache für alle vier Varianten nochmals gemessen. Die Simulationseingaben stimmten mit denen der Erstläufe überein. Verglichen wurden das aufgelöste Szenario samt Eingabeprüfsummen, Netze, Fahrzeugtypen, Zuteilung, gemeinsame Daten und Carrier-XML. Ausgenommen waren die lokalen Verzeichnispfade, Cacheversion, Routing-Metadaten und Rechenzeit. Deshalb wurde für diese zweite Kaltplanung keine dritte Simulation je Variante gestartet. Die Tabelle oben und die CSV enthalten ausschließlich tatsächlich gemessene vollständige Laufpaare. Alle vier Wiederholungsläufe haben Step B neu ausgeführt.

| Step A mit neuem Cacheformat | Leerer Cache in s | Wiederverwendung in s | RAM leer in MiB | RAM erneut in MiB |
|---|---:|---:|---:|---:|
| Basis | 2.481,8 | 89,4 | 7.243,5 | 1.353,5 |
| White Label | 1.601,1 | 53,2 | 7.443,2 | 2.266,5 |
| Lastenrad | 1.383,2 | 77,9 | 7.321,9 | 2.955,2 |
| Kombination | 1.293,7 | 77,1 | 7.699,3 | 3.788,4 |

Der größte Speicherbedarf beider Radvarianten entstand in der Simulation. Der Cache spart dort keine Neuplanung. Auch die Last anderer Programme variiert. Beim erneuten Start der Basisplanung waren im Mittel 15,5 % der Zeit der zugewiesenen logischen Prozessoren anderweitig belegt. Der Rechner insgesamt war durch andere Prozesse zu 52,4 % ausgelastet. Die CSV enthält CPU-Zeit, Fremdlast auf den zugewiesenen Prozessoren und Java-Speicherpausen je Prozess. Eine Rangfolge der Konzepte allein nach Rechenzeit ist daraus nicht belastbar.

## Touren und Kosten

Die folgenden Werte stammen aus der letzten Iteration. Sie gelten für beide Cachezustände. Motorisierte Kilometer umfassen Zustellung und Versorgung. Betriebskosten enthalten die modellierten Fahrzeug-, Strecken-, Zeit-, Stopp-, Umschlag- und Überstundenkosten. Zeitfensterstrafen sind zusätzliche Modellgewichte. Die Spalte rechts zeigt, wie stark sie die Bewertung beeinflussen.

| Variante | Zustelltouren | Versorgung | Motor-km | Rad-km | Betrieb in € | €/Paket | Mit Zeitfensterstrafen in € |
|---|---:|---:|---:|---:|---:|---:|---:|
| Basis | 1.561 | 130 | 94.542,9 | 0 | 603.658,61 | 2,992 | 1.638.533,61 |
| White Label | 1.478 | 170 | 76.121,2 | 0 | 613.790,47 | 3,043 | 1.088.335,47 |
| Lastenrad | 1.562 | 132 | 94.854,5 | 5,12 | 604.014,21 | 2,994 | 1.392.934,21 |
| Kombination | 1.477 | 170 | 76.502,3 | 3,53 | 612.925,41 | 3,038 | 1.170.935,41 |

White Label bündelt DHL, Hermes und Amazon über Anderten. Im Modell fallen 0,125 € je umgeschlagenem Paket an, zusammen 17.444,63 €. Gegenüber der Basis sinken die motorisierten Kilometer um 19,5 %. Der Betrieb kostet 10.131,86 € mehr. Mit den Zeitfensterstrafen liegt White Label vorn.

Der Teststandort Linden hat zwei reservierte Räder mit je 40 Plätzen in einer Welle. Die beiden Radvarianten stellen je 80 Pakete per Rad zu. Weitere 41.322 Pakete sind als Van-Reserve ausgewiesen. Gegenüber der jeweils passenden Variante ohne Räder steigen die motorisierten Kilometer um 311,6 bzw. 381,0 km. Veränderte Touren der gesamten Flotte gehen in diese Differenzen ein. Dieser kleine Test prüft die Prozesskette und erlaubt keine Hochrechnung auf ein flächendeckendes Radangebot.

## Zeitketten und Ausnahmen

Die automatische Zuordnung von Straßenstandorten verwendet das Autonetz. Für Mikrohubs verwenden Vorprüfung und Planung dieselbe Linkauswahl. Der Eingang für White Label liegt am Vorabend. Für die Weiterverteilung ab Anderten legt die Beispieldatei 05:30 Uhr als frühesten Start und 30 Minuten Reserve vor der spätesten Rückkehr um 07:45 Uhr fest. Damit plant jsprit bis 07:15 Uhr. Ein Vorversuch mit zehn Minuten Reserve verfehlte die Rückkehrgrenze um 610 Sekunden. Die gemessenen Varianten verwenden keine nachträglich geteilten oder zeitlich verschobenen Touren.

In der letzten Iteration nutzten jeweils vier der 67 bzw. 66 White-Label-Transfertouren die Reserve. Die Überprüfung der White-Label-Stufen und der Mikrohubübergaben war erfolgreich. In der Kombination endete das Entladen in Linden um 07:45:54 Uhr. Bei 20 Minuten Bearbeitung und Freigabe um 08:40 Uhr fuhr das erste Rad um 09:38:32 Uhr ab.

| Variante | Frühe Kundenstopps | Späte Kundenstopps | Sonstige Versorgung nach Fahrzeugende | Überstunden in h | Zuschlag in € |
|---|---:|---:|---:|---:|---:|
| Basis | 1 | 308 | 12 | 300,47 | 2.196,60 |
| White Label | 0 | 149 | 8 | 180,78 | 1.329,05 |
| Lastenrad | 1 | 243 | 20 | 304,28 | 2.235,68 |
| Kombination | 1 | 166 | 6 | 182,30 | 1.342,71 |

Kundenstopps sind Serviceanfänge außerhalb des Zeitfensters. Ein Stopp kann mehrere Pakete betreffen. Die Spalte zur sonstigen Versorgung erfasst Rückkehr nach Ende der Fahrzeugverfügbarkeit außerhalb der geschützten White-Label-Kette. Die 20 Fälle in der Radvariante umfassen 17 Eingänge und drei reguläre Weitertransporte. Diese Abweichungen bleiben offen. Die Überstunden stammen aus der Kostenbewertung der Zustellung.

## Ursache der früheren zusätzlichen 8:59 Minuten

Der [Shopvergleich vom 27. Dezember](benchmark-standard-region-2026-12-27.md) zeigte 47 gegenüber 200 Sekunden Java-Speicherpausen über die gesamte Planung. Die Differenz von 153 Sekunden erklärt nur einen Teil der zusätzlichen 539 Sekunden. Der dortige Vergleich lief ohne Wiederverwendung von Routingplänen.

Für die isolierte Wiederholung wurden 24 der 299 Straßen-Carrier nach Auftragszahl gleichmäßig über die sortierte Liste ausgewählt, einschließlich des größten. Die archivierten Programmstände lösten dieselben 4.669 Aufträge in je 122 Touren. Die Reihenfolge Alt, Standard, Standard, Alt begrenzt Effekte der zeitlichen Reihenfolge. Die gewählten Pläne stimmten vollständig überein.

| Lauf | Zeit in s | CPU in s | RAM in MiB | Fremdlast in % | Speicherpausen in s |
|---|---:|---:|---:|---:|---:|
| Alt 1 | 160,58 | 478,59 | 3.040,0 | 0,91 | 2,84 |
| Standard 1 | 127,32 | 309,36 | 3.344,1 | 3,70 | 3,06 |
| Standard 2 | 150,92 | 305,25 | 2.978,4 | 7,88 | 3,06 |
| Alt 2 | 162,49 | 383,34 | 3.198,4 | 2,58 | 3,93 |

Die Mittelwerte lagen bei 161,54 und 139,12 Sekunden. Die Planung für den Carrier `dpd_31275` bestimmte die Dauer der parallelen Suche wesentlich mit. Die Verlangsamung ließ sich in dieser Stichprobe nicht reproduzieren. Weder ein genereller Geschwindigkeitsgewinn des Standards noch die Ursache des gesamten historischen Zeitunterschieds ist damit nachgewiesen. Die jsprit-Suche blieb unverändert.

## Reproduktion und Kontrollen

- Die [Szenariodatei](logistics-concepts.json) für jeden Lauf kopieren. Unter `run.activeVariants` einzeln `baseline`, `white_label`, `cargo_bike` oder `combined` auswählen. `run.planning.routingCache` auf `true` setzen. Auf oberster Ebene `"routing": {"threads": 5, "jsprit": {"seed": 42}}` ergänzen. Pro Variante mit eigenem leerem Ausgabeordner starten und für die Wiederholung denselben Ordner verwenden. Die Simulationsergebnisse vor dem nächsten Start separat sichern.
- Alle 21 Kommunen, Vergleichsseed 42, acht jsprit-Iterationen in Step A, eine je Neuplanung in Step B. Fehlzustellungen sind in diesen vier Varianten deaktiviert. Die gesonderten [Shopversuche](benchmark-parcel-shops-region-2026-12-27.md) bleiben davon getrennt.
- Java 21, `-Xmx12g -XX:ActiveProcessorCount=6`, fünf Routingthreads, feste logische Prozessoren 10, 12, 15, 17, 19, 21. Jeweils ein Messprozess. Straßennetz mit 10 km, [SUMO-1.25-Radnetz](bike/hannover-region.md) mit 3 km Puffer. Kein zusätzliches Geschwindigkeitsprofil aus MATSim Bicycle.
- Dieselbe Paketliste nach ID, Anbieter, Segment, Gewicht, ursprünglichem Ziel, Koordinaten, Stopptyp und Szenariozeitfenster. Je Variante stimmen die gewählten XML-Pläne für Zustellung und Versorgung vor QSim sowie die Reihenfolge der Services im ausgewählten Endplan in Iteration 26 überein. Geprüft wurden außerdem die Paketbilanz, fehlende oder doppelte Services, Start und Ende aller Touren sowie die Kostensummen.
- Cacheformat v3 erhält Sekundenbruchteile und vereinheitlicht die Schreibweise von Fahrzeugfähigkeiten. Das reguläre Austausch-XML bleibt unverändert. Änderungen der Bedienzeiten, Fähigkeiten oder Szenariowerte verhindern die Wiederverwendung. Die Reihenfolge von JSON-Objektschlüsseln ist unerheblich. Doppelte Schlüssel und zusätzliche JSON-Inhalte werden abgewiesen.
