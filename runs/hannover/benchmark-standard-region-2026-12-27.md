# Tourdauer und Shopstopps in der Region Hannover

**Der neue Standard hält alle 1.477 geplanten Zustelltouren einschließlich Rückfahrt unter sieben Stunden.** Auf der Straße dauerten 397 Touren länger. MATSim hat dafür 186,38 Stunden Mehrzeit und 1.372,16 € Zuschläge erfasst. Gegenüber dem alten Verfahren kamen 103 zusätzliche Pakete in Shops an. Der Standard brauchte in der Planung **8:59 Minuten mehr**. Ein Geschwindigkeitsgewinn gegenüber dem alten Stand ist nicht belegt.

[Zeitprofile und Shopregeln](logistics-concepts.md) · [Konfiguration](logistics-concepts.json) · [Verteilung interaktiv untersuchen](benchmark-standard-region-2026-12-27.html)

## Gesamtlauf

Messung vom 27. Dezember 2026 für den 13. Mai 2025. Ein Tag mit 201.725 Paketen, 21 Kommunen und demselben Zufallsstartwert 42 je Variante. Die Zeiten umfassen die Planung und alle 27 MATSim-Iterationen. Die Shopdaten lagen vorbereitet vor. RAM ist die größte gemessene Prozessbelegung im Arbeitsspeicher, einschließlich Speicher außerhalb des Java-Heaps.

| Messwert | Alt | Standard | Flex |
| --- | ---: | ---: | ---: |
| Gesamtlauf in min:s | 46:22 | 46:15 | 50:43 |
| RAM-Spitze in GiB | 11,86 | 11,34 | 11,38 |
| CPU-Minuten über alle Threads | 79,38 | 103,79 | 117,37 |
| Planung in min:s | 13:09 | 22:09 | 24:13 |
| RAM-Spitze der Planung in GiB | 7,84 | 6,56 | 5,35 |
| Simulation in min:s | 33:13 | 24:06 | 26:30 |
| Fremdlast während der Planung | 8,89 % | 8,35 % | 7,95 % |
| Fremdlast während der Simulation | 30,15 % | 23,78 % | 21,75 % |
| Last auf den zugehörigen SMT-Threads während der Simulation | 31,64 % | 13,34 % | 13,94 % |

**Die fast gleiche Gesamtzeit von Alt und Standard verdeckt zwei gegenläufige Effekte.** Die alte Simulation lief unter deutlich höherer Fremdlast. In 11 der 24 mittleren Iterationen mit vergleichbarer CPU- und SMT-Last lag die mittlere Iterationsdauer bei 57,09 s für Alt und 52,55 s für Standard. Zwischen Standard und Flex waren 17 Iterationen vergleichbar, mit 50,94 s und 55,59 s. Vergleichbar bedeutet jeweils höchstens fünf Prozentpunkte Unterschied auf beiden Messgrößen. Für den Gesamtvergleich bleiben alle Iterationen enthalten.

In der Zustellplanung stieg die Zeit von 10:54 auf 19:33 Minuten. Davon entfielen im gesamten Planungsprozess 47 bzw. 200 Sekunden auf protokollierte Java-Speicherpausen. Die CPU-Zeit für die gesamte Planung stieg von 41,15 auf 75,07 Minuten. Die Ursache des restlichen Mehraufwands ist offen. Die [frühere Messung](benchmark-flex-region-2026-12-27.md) ergab bei identischen fachlichen Ergebnissen andere Laufzeiten von 38:02 und 42:51 für Alt und Flex. Die Messreihe erlaubt keine belastbare Aufteilung des Mehraufwands auf Code und Rechnerlast.

Ein gesonderter Versuch löste die Grenze für einheitliche Fahrzeugtypen bereits vor der jsprit-Suche auf. Die Tourendaten waren identisch. Die Planung benötigte 22:50 Minuten und 5,08 GiB, der Gesamtlauf 48:59 Minuten und 11,62 GiB. Diese Änderung wurde verworfen.

## Touren und Zustellergebnisse

| Kennzahl | Alt | Standard | Flex |
| --- | ---: | ---: | ---: |
| Zustelltouren | 1.477 | 1.477 | 1.421 |
| Zustellkilometer | 67.094,69 | 67.107,82 | 71.029,96 |
| Kilometer einschließlich Versorgung | 77.471,60 | 77.484,73 | 81.406,87 |
| Reguläre Zustellstopps | 57.375 | 57.375 | 57.375 |
| Verspätete reguläre Stopps | 162 | 166 | 151 |
| Rückkehr nach Ende der Fahrzeugverfügbarkeit | 128 | 47 | 36 |
| Pakete bei Erstzustellung erfolgreich | 187.673 | 187.673 | 187.673 |
| Erfolgreich im Shop abgegeben | 2.556 | 2.659 | 3.425 |
| Zusätzliche Shopstopps | 305 | 321 | 438 |
| Zurück zum Depot | 11.496 | 11.393 | 10.627 |

Es waren dieselben 14.052 Pakete von einer Fehlzustellung betroffen. Die Überprüfung der Shopwahl umfasst die Verträge der ursprünglichen Anbieter, Fußwege, Kapazitäten und Zeitfenster. Im Standard bedienten 301 Touren genau einen Shop und 10 Touren zwei Shops. Alle Übergaben im Standard waren rechtzeitig. Im alten Lauf kamen sechs Pakete und im Flex-Lauf 16 Pakete zu spät am Shop an und gingen zurück.

## Planung und tatsächlich gefahrene Zeit

| Kennzahl | Alt | Standard | Flex |
| --- | ---: | ---: | ---: |
| Über 7 h im ersten jsprit-Plan | 0 | 0 | 267 |
| Über 7 h im zuletzt ausgewählten Plan | 148 | 0 | 318 |
| Über 7 h in der Simulation | 395 | 397 | 413 |
| Anteil über 7 h | 26,74 % | 26,88 % | 29,06 % |
| Über 7½ h | 142 | 142 | 258 |
| Über 8 h | 18 | 19 | 171 |
| Über 9 h | 0 | 0 | 74 |
| Gesamte Mehrzeit über 7 h | 184,21 h | 186,38 h | 427,08 h |
| Mittlere Mehrzeit je betroffener Tour | 27,98 min | 28,17 min | 62,05 min |
| Längste Tour in h:mm:ss | 8:43:56 | 8:43:59 | 10:24:46 |

Der erste Zustellplan war bei Alt und Standard für alle 300 Carrier identisch. Im Standard prüft HAGRID auch spätere Abfahrtsverschiebungen gegen die Planungsgrenze. In der Simulation zählt die Zeit vom tatsächlichen Tourstart bis zur Rückkehr. Auch Verkehr, Wartezeiten, Bedienung und zusätzliche Stopps zählen mit. Die Mehrzeit beschreibt die Tourdauer, keine vollständige Arbeitsschicht.

**365 der 397 Überschreitungen im Standard entstanden auf Touren ohne Shopstopp.** Bei 32 von 311 Touren mit Shop ging die Fahrt über sieben Stunden. Die längste davon dauerte 7:23:18. Die prognostizierte Rückkehr musste bei 30 Minuten Puffer und 10 Minuten vertraglicher Reserve innerhalb von 7:20 Stunden liegen. Die tatsächliche Rückfahrt kann später enden. Der zusätzliche Umweg ist separat auf 15 Minuten begrenzt.

Bei reinen Stadttouren lagen 92 von 619 Touren über sieben Stunden, im Umland 282 von 802 und auf gemischten Touren 23 von 56. Die Zuordnung folgt den ursprünglichen Zustelladressen. Die Anteile sind beschreibend, da Paketmengen, Betreiber und Tourzuschnitt variieren.

## Kosten

| Euro je Simulationstag | Alt | Standard | Flex |
| --- | ---: | ---: | ---: |
| Modellkosten einschließlich Zeitfensterstrafen | 1.161.846,41 | 1.172.266,58 | 1.036.463,91 |
| Davon Zeitfensterstrafen | 549.355,00 | 558.400,00 | 428.670,00 |
| Davon gebuchte Überstundenzuschläge | 5,00 | 1.372,16 | 4.189,32 |
| Ohne Zeitfensterstrafen | 612.491,41 | 613.866,58 | 607.793,91 |
| Ohne Zeitfensterstrafen bei gleichem Überstundentarif | 613.837,84 | 613.866,58 | 607.793,91 |

Das Modell bewertet Verspätungen mit 5 € je Sekunde. Für den Betriebsvergleich weist die letzte Zeile die Tageskosten einschließlich Versorgung, White Label und Mikrohub ohne diese Modellstrafe aus. Für Alt wurde dazu die frühere Pauschale durch 1.351,44 € nach dem neuen Tarif ersetzt. Die Grundkosten bleiben unverändert. Im Standard kostet die Änderung auf dieser Basis 28,74 € mehr als Alt. Flex spart gegenüber Standard 6.072,67 € und 56 Touren, benötigt aber 3.922,14 zusätzliche Zustellkilometer und 240,70 weitere Stunden Mehrzeit.

## Messaufbau und Prüfungen

- jsprit 1.8 mit acht Iterationen in der Planung, einer Iteration je Neuplanung, MATSim 0 bis 26, fünf Routing-Threads und höchstens 12 GiB Java-Heap. Die Prozesse liefen nacheinander mit derselben CPU-Zuordnung (0, 10, 13, 14, 17, 19). Andere Programme konnten diese Kerne weiterhin nutzen.
- Standard und Flex liefen mit demselben Build `a16664e66efe`. Nur die Profilauswahl änderte sich. Alt lief mit dem archivierten Build `93ecbb282a21`. Die Konfiguration vereinte White Label, den Mikrohub Linden mit zwei Radtouren und 181 vorbereitete Shops. Die ausgelieferte Beispieldatei enthält nur zwei Testshops.
- Der [regionale Versuchsaufbau](benchmark-parcel-shops-region-2026-12-27.md) setzt wie bisher zwei zusätzliche Java-Klassen für Depotanschlüsse und Überführungen ab 05:30 Uhr ein. Der Mikrohub-Zubringer startet um 07:00 Uhr. Für alle Varianten wurde nach Abgleich der Fahrzeuge und Aufträge derselbe Versorgungsplan mit geteilter Tour 6 ab Anderten eingesetzt. Die Versorgung umfasst 103 Eingangstouren, 66 Überführungen und einen Mikrohub-Zubringer. Die Ergebnisse beziehen sich auf diesen Aufbau.
- Prüfsummen für Straßen- und Radnetz, zeitliche Netzänderungen, Fahrzeugtypen, Paketzuordnung, Shopregeln, Versorgung und Simulationskonfiguration stimmen überein. Alle Aufträge, Fahrer, Paketbilanzen, Tourenden und Mikrohub-Übergaben wurden abgeglichen. Kein Fahrzeug blieb stecken. MATSim korrigierte die Endzeit der letzten Aktivität eines Versorgungsfahrers in allen Varianten automatisch auf unendlich.
- Die Kostenprüfung verwendet die tatsächlich gefahrenen Zeiten je Fahrzeug. Für Transporter gilt eine Zuschlagsbasis von 28,80 €/h, für die beiden Radfahrzeuge 20 €/h. Bis acht Stunden beträgt der Zuschlag 25 % des jeweiligen Zeitanteils über sieben Stunden, anschließend 50 % auf jede weitere Sekunde.

## Messdaten

Die CSV-Dateien verwenden Dezimalpunkte und Kommas als Spaltentrenner. `rigid` bezeichnet Alt, `standard` den neuen Standard und `flex` die optionale flexible Planung. Die Zeitwerte in `wall` und `cpu` sind Sekunden, `peakMiB` ist die Prozessspitze in MiB. Tournummern können sich zwischen Varianten ändern.

[Übersicht](benchmark-standard-region-2026-12-27.csv) · [Einzeltouren](benchmark-standard-region-2026-12-27-tours.csv) · [Verteilung](benchmark-standard-region-2026-12-27-distribution.csv) · [Last je Iteration](benchmark-standard-region-2026-12-27-load.csv)
