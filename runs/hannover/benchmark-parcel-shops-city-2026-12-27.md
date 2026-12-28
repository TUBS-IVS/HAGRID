# Paketshops auf Zustelltouren in der Stadt Hannover

**Der optionale Ausweichshop brachte 122 zusätzliche erfolgreiche Übergaben bei 26,35 km Mehrweg und 17 weiteren Shopstopps.** Nur 7 von 635 Zustelltouren fuhren tatsächlich zwei Shops an. Der größte Engpass im Versuch war die späte Rückfahrt bei einheitlichem Ladenschluss um 19 Uhr.

[Messdaten als CSV](benchmark-parcel-shops-city-2026-12-27.csv) · [Anbieterregeln](parcel-shops.json) · [Einrichtung und Algorithmus](logistics-concepts.md)

## Gesamtergebnis

Die Zeit enthält die einmal gemessene identische Planung und 27 MATSim-Iterationen. Die Tourenwerte zeigen jeweils einen simulierten Tag in der letzten Iteration, dem 13. Mai 2025 in Hannover Stadt. Die erste Spalte verwendet den geprüften Referenzlauf aus dem [vorigen Vergleich](benchmark-failed-deliveries-city-2026-12-26.md). Die beiden Shopläufe sind neu.

| Merkmal | Ohne Fehlzustellungen | Hauptshop | Haupt- und Ausweichshop |
| --- | ---: | ---: | ---: |
| Gesamtzeit | 17 min 00 s | 18 min 10 s | 17 min 45 s |
| Davon Simulation | 886,1 s | 956,2 s | 931,3 s |
| CPU-Zeit gesamt | 1.607,9 s | 1.691,6 s | 1.743,6 s |
| RAM-Spitze des Prozesses | 11,59 GiB | 11,04 GiB | 10,00 GiB |
| Fremdlast während der Simulation | 14,57 % | 13,39 % | 12,95 % |
| Zurückgelegte Strecke einschließlich Versorgung | 24.048,76 km | 24.375,14 km | 24.401,49 km |
| Dauer aller Zustelltouren | 3.209,56 h | 3.220,08 h | 3.222,94 h |
| Touren einschließlich Versorgung | 707 | 707 | 707 |
| Zusätzliche Stopps | 0 | 122 | 139 |
| Zu frühe / verspätete reguläre Services | 2 / 65 | 10 / 64 | 11 / 66 |
| Zustelltouren nach Schichtende | 35 | 48 | 47 |
| Davon mit Shopbesuch | 0 | 0 | 0 |
| Beim ersten Versuch übergeben | 89.852 | 83.861 | 83.861 |
| Erfolgreich im Shop abgegeben | 0 | 1.237 | 1.359 |
| Zurück zum Depot | 0 | 4.754 | 4.632 |
| Im Shop abgegebener Anteil der Fehlschläge | entfällt | 20,65 % | 22,68 % |
| Median des modellierten Abholwegs | entfällt | 702 m | 754 m |

Der Ausweichshop erhöhte die gemessene Gesamtzeit gegenüber dem Lauf ohne Fehlzustellungen um 45,17 Sekunden bzw. 4,43 %. Gegenüber dem Hauptshop allein war die verstrichene Zeit rund 25 Sekunden kürzer, die CPU-Zeit aber um 52 Sekunden höher. Mit nur einem Lauf pro Variante lässt sich weder ein Geschwindigkeitsvorteil noch eine dauerhafte RAM-Ersparnis ableiten.

## Was der Ausweichshop bewirkt

- Die Vorwahl ergab in beiden Shopvarianten dieselben Hauptshops. Für 365 Touren gab es zwei Kandidaten, für 51 nur einen und für 219 keinen. Die 5.991 Fehlpakete waren über ihre IDs identisch und betrafen 1.130 ursprüngliche Adressen auf 558 Touren.
- 503 Zustelltouren besuchten keinen Shop, 125 einen und 7 zwei. Von den 139 Besuchen entfielen 116 auf den Hauptshop, 16 auf den Ausweichshop als einzigen Halt und 7 auf einen zusätzlichen Halt. Die drei Gruppen lieferten 1.119, 185 und 55 Pakete erfolgreich ab. Die sieben zweiten Stopps erfüllen jeweils die Mindestmenge von drei Paketen.
- 1.160 Pakete kamen in beiden Shopvarianten an. 199 kamen nur mit Ausweichshop an, 77 nur mit Hauptshop. Die Bilanz verbessert sich um 122. Die gemeinsame Kapazität und geänderte Abfahrten können auch die Menge am Hauptshop verändern.
- Insgesamt gingen 1.356 Pakete per Van und 3 per Lastenrad an 58 verschiedene Shops. 13 Shops hatten alle 50 Plätze reserviert. Der längste modellierte Fußweg betrug 1.500 m. Eine erfolgreiche Abgabe ist noch keine Abholung durch den Empfänger.

| Ursprünglicher Anbieter | Fehlpakete | Hauptshop | Mit Ausweichshop |
| --- | ---: | ---: | ---: |
| DHL | 2.297 | 647 | 716 |
| Hermes | 726 | 198 | 218 |
| Amazon | 1.358 | 358 | 391 |
| DPD | 547 | 18 | 18 |
| GLS | 529 | 16 | 16 |
| UPS | 364 | 0 | 0 |
| FedEx | 170 | 0 | 0 |

## Warum 4.632 Pakete zurückkehrten

Die folgenden Gruppen schließen sich gegenseitig aus. Der Abgleich verwendet Anbieter, Tour, gewählte Shops, abgeschlossene Services und die tatsächlichen Rückläufe der Variante mit Ausweichshop.

| Beobachtung | Pakete |
| --- | ---: |
| Kein passendes Shopnetz im Datensatz | 534 |
| Kein erlaubter Shop mit passendem Fahrzeugzugang innerhalb der Fußweggrenze | 1.414 |
| Erlaubter Shop vorhanden, aber außerhalb der beiden ausgewählten Ziele | 30 |
| Beim Ende des letzten planmäßigen Stopps war bereits Ladenschluss | 1.942 |
| Restzeit reichte selbst ohne Anfahrt nicht für die Übergabe eines Pakets | 82 |
| Übergabe während der Fahrt geplant, erst nach Ladenschluss beendet | 39 |
| Weitere Rückläufe trotz räumlich passender Auswahl | 591 |

Für die 591 übrigen Fälle lässt sich der einzelne Ausschlussgrund aus den Ereignissen nicht eindeutig rekonstruieren. Möglich sind beispielsweise Umweg, Schichtreserve, Kapazität und Mindestmenge. Bei den zwei verspäteten Besuchen beendete QSim die Übergabe von 35 bzw. 4 Paketen um 19:00:45 bzw. 19:02:27 Uhr. Der Plan nutzt freie Geschwindigkeiten. Die tatsächlich gefahrene Zeit kann länger sein. Bis dahin reservierte Kapazität bleibt belegt.

**Nächster sinnvoller Versuch** wäre eine gebündelte Abgabe vor Ladenschluss, solange die Tour noch läuft. Allein eine größere Auswahl an Shops würde den 1.942 bereits bei Tourende zu späten Paketen bei diesen Öffnungszeiten nicht helfen.

## Vergleichbarkeit und Grenzen

- Der gemeinsame jsprit-1.8-Plan verwendet acht Suchiterationen, das reguläre Replanning eine je Aufruf. Der Vergleichs-, jsprit- und MATSim-Seed war jeweils 42. Die Netz-, Carrier- und Paketdateien wurden per SHA-256 abgeglichen. Der Plan umfasst White Label über Anderten, Mikrohub Linden und Van-Reserve. Wie im Referenzlauf galten im Messaufbau Straßenanschlüsse für Depots, eine früheste Überführung um 05:30 und ein Zubringerstart um 07:00. Die spezifischen Planungsanpassungen des Referenzversuchs sind im dortigen Bericht dokumentiert.
- Die Messung verwendet dieselben sechs logischen CPUs 2, 3, 6, 7, 8, 9, fünf Routing-Threads und 12 GiB Java-Heap. Beide neuen Simulationen liefen nacheinander. CPU-Affinität lässt Fremdlast zu. Aus Zehn-Sekunden-Messungen wurden für die Iterationen 1 bis 24 jeweils die Hintergrundlasten rekonstruiert. In 21 gleich nummerierten Iterationen lagen sie in allen Varianten bei höchstens 20 % und höchstens fünf Prozentpunkte auseinander. Pro Iteration vergingen darin im Mittel 29,00 / 31,71 / 30,52 Sekunden bei 14,44 / 13,75 / 13,15 % Fremdlast und 36,11 / 39,45 / 40,04 CPU-Sekunden.
- Zu jeder Simulation einschließlich JVM-Start und Ausgabe kommen 134,060 s und 489,953 CPU-s für die einmal gemessene Planung. Die RAM-Spitze ist der größere Windows-Arbeitssatz der nacheinander laufenden Prozesse. Die gemeinsame Geoaufbereitung, die Übernahme der Regeln ins Laufmanifest und die spätere Auswertung sind ausgenommen. Der Test isoliert die dynamischen Shopentscheidungen auf demselben Plan. Die alte statistische Markierung im Eingabe-XML ist für die Paketbilanz ohne Wirkung.
- In Iteration 0 starteten alle Zustelltouren zu identischen Zeiten bei identischer Reihenfolge. Die beiden Shopvarianten fuhren 24.513,93 bzw. 24.553,32 km und steuerten 164 bzw. 183 Shopstopps an. Alle drei Varianten hatten 19 Zustelltouren nach Schichtende. Nach der regulären MATSim-Neuplanung unterschieden sich gegenüber der Referenz 219 bzw. 213 Abfahrten, aber keine reguläre Zustellreihenfolge. Alle neu verspäteten Touren hatten geänderte Abfahrten und keinen Shopbesuch. In allen Varianten endeten 633 Van-, zwei Rad- und 72 Versorgungstouren ohne steckengebliebene Fahrzeuge. Die Kilometer aus den Linkereignissen stimmen mit der Carrier-Auswertung überein.
- Der Versuch nutzt 80 als Paketshops erfasste Standorte aus den lokalen [OpenStreetMap-Daten](https://www.openstreetmap.org/copyright), keine synthetischen Punkte oder Schließfächer. Die 31.054 vorberechneten Fußwegbeziehungen stammen aus einem vereinfachten Wegenetz mit 260.634 Knoten. Die Stammdaten bilden keinen gesicherten historischen Shopbestand ab.
- Die gemeinsame Nutzung der DHL- und Hermes-Netze durch DHL, Hermes und Amazon ist eine Annahme der White-Label-Variante. Für DPD und GLS gelten eigene Netze. Für UPS und FedEx liegen keine passenden Standorte vor. Die 10 % effektive Fehlzustellungswahrscheinlichkeit, 08–19 Uhr, 50 Plätze je Shop, 15 Minuten Zusatzzeit, 10 Minuten Schichtreserve, 120 Sekunden je Stopp und 10 Sekunden je Paket sind Szenariowerte. Es gibt keine zusätzliche Nachbar- oder Ablageortziehung. Ein Tag und ein Seed erlauben keine Hochrechnung.
