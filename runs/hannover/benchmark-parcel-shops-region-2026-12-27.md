# Fehlzustellungen in der Region Hannover

**Auf dem Land begrenzt die Entfernung die Shopabgabe.** In den dünn besiedelten Teilen des Umlands hatten 119 von 907 Fehlpaketen einen zulässigen Shop in höchstens 1,5 km Fußweg. Die vorab gewählten Shops deckten alle 119 ab. Ein dritter Shop hätte bei dieser Grenze keine weiteren Pakete räumlich abgedeckt. Tatsächlich abgegeben wurden 58. In der Stadt Hannover erreichten 24,4 % der Fehlpakete einen Shop, in den dünn besiedelten Zellen 6,4 %.

[Messwerte](benchmark-parcel-shops-region-2026-12-27.csv) · [Gebiete und alle 21 Kommunen](benchmark-parcel-shops-region-2026-12-27-areas.csv) · [Fremdlast je Iteration](benchmark-parcel-shops-region-2026-12-27-load.csv) · [Shopregeln](parcel-shops.json)

## Drei Läufe für denselben Tag

Der Lauf umfasst die Region Hannover am 13. Mai 2025 mit 201.725 Paketen. Die Gesamtzeit enthält die gemeinsame Planung und alle 27 MATSim-Iterationen. Die Paket- und Tourenwerte zeigen jeweils einen Tag in Iteration 26.

| Kennzahl | Ohne Fehlzustellungen | Hauptshop | Mit Ausweichshop |
| --- | ---: | ---: | ---: |
| Gesamtzeit | 55 min 53 s | 70 min 50 s | 67 min 12 s |
| Davon Simulation | 1.893,9 s | 2.790,5 s | 2.572,3 s |
| CPU-Zeit gesamt | 8.478,9 s | 9.446,0 s | 9.241,5 s |
| RAM-Spitze des Prozesses | 10,61 GiB | 10,74 GiB | 10,58 GiB |
| Fremdlast während der Simulation | 24,20 % | 46,61 % | 40,13 % |
| Strecke einschließlich Versorgung | 76.505,78 km | 77.367,34 km | 77.471,60 km |
| Dauer aller Zustelltouren | 8.334,58 h | 8.363,24 h | 8.365,80 h |
| Zustell- und Versorgungstouren | 1.647 | 1.647 | 1.647 |
| Zusätzliche Stopps | 0 | 282 | 305 |
| Zu frühe / verspätete reguläre Services | 6 / 164 | 11 / 162 | 9 / 162 |
| Zustelltouren nach Ende des Fahrzeugzeitfensters | 91 | 127 | 128 |
| Davon mit Shopbesuch | 0 | 0 | 0 |
| Beim ersten Versuch übergeben | 201.725 | 187.673 | 187.673 |
| Erfolgreich im Shop abgegeben | 0 | 2.504 | 2.556 |
| Zurück zum Depot | 0 | 11.548 | 11.496 |

**Die Fremdlast lässt keinen direkten Geschwindigkeitsvergleich der beiden Shopvarianten zu.** Alle Messungen liefen nacheinander mit derselben CPU-Affinität. Andere Anwendungen liefen weiter. Im Mittel über die Iterationen 1 bis 24 mit höchstens 20 % Fremdlast ergaben sich 61,21 / 69,60 / 73,33 s pro Iteration. Das sind 14 / 5 / 6 Beobachtungen zu unterschiedlichen Zeitpunkten des Replannings.

Die strengere Prüfung verlangt dieselbe Iterationsnummer, höchstens 20 % Fremdlast und höchstens fünf Prozentpunkte Unterschied. Für den Hauptshop passen die Iterationen 2 und 4 zur Referenz. Sie dauerten 68,0 statt 63,5 s. Für den Ausweichshop passen 14, 17, 18, 23 und 24 mit 74,4 statt 61,4 s. Zwischen den beiden Shopläufen gab es kein solches Paar. Der kleinere gemessene Zeit- und RAM-Wert mit Ausweichshop belegt keine Einsparung.

## Sieben Stunden als Sollzeit

Die Zusatzanalyse misst die tatsächliche Dauer jeder Zustelltour vom Tourstart bis zur Rückkehr in Iteration 26. Sie verwendet die bereits gefahrenen Touren. Der jsprit-Plan ist unverändert. Die Zeit über sieben Stunden ist ein Vergleichswert pro Tour. Zur Bestimmung der Arbeitszeit einer Person fehlen unter anderem Schichtzuordnung, Pausen und Arbeit außerhalb der Tour.

| Kennzahl | Ohne Fehlzustellungen | Hauptshop | Mit Ausweichshop |
| --- | ---: | ---: | ---: |
| Zustelltouren über 7 h | 389 | 397 | 395 |
| Davon mit Shopbesuch | 0 | 30 | 31 |
| Zustelltouren über 7 h 30 min | 138 | 142 | 142 |
| Zustelltouren über 8 h | 19 | 21 | 18 |
| Summe der Zeit über 7 h | 180,8 h | 183,7 h | 184,2 h |
| Median der Mehrzeit unter den längeren Touren | 24,4 min | 23,8 min | 24,4 min |

Mit Ausweichshop dauerten 395 von 1.477 Zustelltouren länger als sieben Stunden. Davon endeten 123 nach dem spätesten Rückkehrzeitpunkt des Fahrzeugs. Fünf weitere Touren überschritten diesen Zeitpunkt trotz höchstens sieben Stunden Dauer. Das erklärt den Wert 128 in der ersten Tabelle. Auch 31 der 294 Touren mit Shopbesuch dauerten länger als sieben Stunden. Alle kehrten innerhalb ihres Fahrzeugzeitfensters zurück.

### Wo die sieben Stunden überschritten wurden

Der gemeinsame Ausgangsplan enthielt **keine** Zustelltour über sieben Stunden. Seine längste prognostizierte Tour dauerte 6 h 59 min 59 s. Die Tabelle vergleicht den zum Ende von Iteration 26 ausgewählten Plan mit den Start- und Rückkehrereignissen desselben Laufs. Alle Touren, deren Prognose über sieben Stunden lag, überschritten diese Dauer auch in der Simulation.

| Lauf mit je 1.477 Zustelltouren | Schon in der letzten Prognose über 7 h | Erst in der Simulation über 7 h | Insgesamt über 7 h |
| --- | ---: | ---: | ---: |
| Ohne Shopabgabe | 106 | 283 | 389 |
| Nur Hauptshop | 145 | 252 | 397 |
| Haupt- und Ausweichshop | 148 | 247 | 395 |

Für jede Kombination aus Carrier und Tour-ID wurde die erwartete Abfahrt des letzten Wegs plus dessen erwartete Fahrzeit mit dem geplanten Tourstart verglichen. Die geplanten und tatsächlichen Abfahrtszeiten der zugeordneten Touren unterscheiden sich höchstens um eine Sekunde. Eine UPS-Tour liegt beim Hauptshop acht Sekunden über der Grenze und mit Ausweichshop sechs Sekunden. Die Summe der einzeln auf Sekunden gekürzten Wege und Bedienzeiten würde diesen Grenzfall jeweils anders einordnen. Die tatsächlich gefahrene Dauer ergibt sich unabhängig davon aus den Tourereignissen. Die Daten erlauben keine eindeutige Zuordnung jeder Überschreitung zu Stau oder Shopumweg.

In diesen Läufen prüfte jsprit einschließlich der erneuten Tourenoptimierung 25.200 Sekunden. MATSim konnte daneben Abfahrten verschieben und die Wege mit aktuellen Reisezeiten neu berechnen, ohne die Dauer erneut zu prüfen. Die damalige Kostenbewertung erhob erst bei einem Servicestart mehr als 7,5 Stunden nach dem ersten Service einen einmaligen Zuschlag. Die ausgewiesene Mehrzeit ist deshalb keine Abrechnung dieser Kosten. Das [neue Zeitprofil](logistics-concepts.md#flexible-tourdauer) war in diesen regionalen Messungen noch nicht aktiv.

## Stadt und Umland

Die Anteile beziehen sich auf die tatsächlichen Fehlpakete am ursprünglichen Zustellort. Die Einteilung nach Dichte gilt nur für die 20 Kommunen außerhalb der Stadt Hannover. Die Zeilen für das Umland und seine Teilgebiete überschneiden sich.

| Gebiet | Fehlpakete | Erreichbar bis 1,5 km | Erreichbar bis 3 km | Abgabe nur Hauptshop | Abgabe mit Ausweichshop |
| --- | ---: | ---: | ---: | ---: | ---: |
| Region gesamt | 14.052 | 7.342 (52,2 %) | 9.199 (65,5 %) | 2.504 | 2.556 (18,2 %) |
| Stadt Hannover | 6.030 | 4.078 (67,6 %) | 4.773 (79,2 %) | 1.429 | 1.473 (24,4 %) |
| Umland gesamt | 8.022 | 3.264 (40,7 %) | 4.426 (55,2 %) | 1.075 | 1.083 (13,5 %) |
| Unter 300 Einwohner/km² | 907 | 119 (13,1 %) | 259 (28,6 %) | 53 | 58 (6,4 %) |
| 300 bis 1.499 Einwohner/km² | 3.276 | 885 (27,0 %) | 1.472 (44,9 %) | 362 | 382 (11,7 %) |
| Ab 1.500 Einwohner/km² | 3.839 | 2.260 (58,9 %) | 2.695 (70,2 %) | 660 | 643 (16,7 %) |

Erreichbar bedeutet hier, dass mindestens ein Shop den Anbieter und das Fahrzeug zulässt und der modellierte Fußweg in die Grenze fällt. Öffnungszeiten, Plätze und die Rückfahrt kommen erst bei der Tourentscheidung hinzu. Nur 1,5 km wurden gefahren. Die 3-km-Spalte ist eine räumliche Sensitivitätsprüfung ohne neue Simulation oder Annahme zur Abholbereitschaft.

![Erreichbarkeit und tatsächliche Abgabe für die 21 Kommunen](benchmark-parcel-shops-region-2026-12-27.png)

Die Ergebnisse unterscheiden sich auch innerhalb des Umlands. In Langenhagen waren 69,2 % räumlich abgedeckt, in Neustadt 14,4 %. In Pattensen hatten 65 von 205 Fehlpaketen einen passenden ausgewählten Shop. Bei 55 davon war er am Ende der regulären Tour bereits geschlossen. Tatsächlich gab es dort keine erfolgreiche Abgabe. Gemeindemittel fassen verschieden dichte Ortsteile zusammen.

## Was die Touren zeigen

Die beiden Shopvarianten hatten dieselben 14.052 Fehlpakete an 4.189 ursprünglichen Stopps und dieselben Hauptshops. Die Nachbar- und Ablageoptionen sind im effektiven Fehlzustellungswert enthalten. Es gab keine zusätzliche Ziehung. Mit Ausweichshop gelangen 411 Übergaben, die beim Hauptshop allein ausblieben. Umgekehrt entfielen 359 zuvor erfolgreiche Übergaben. Die Differenz von 52 verteilt sich auf 44 in der Stadt und 8 im Umland. Dafür fielen 104,27 km und 23 weitere Stopps an. Es handelt sich um den Saldo zweier Läufe mit gemeinsamer Shopkapazität und regulärem Replanning.

Von 1.477 Zustelltouren fuhren 1.183 keinen Shop, 283 einen und 11 zwei an. Der Ausweichshop war 21-mal der einzige Halt und 11-mal ein zusätzlicher Halt. Von den 2.556 Übergaben entfielen 2.325 auf den Hauptshop, 146 auf Ersatzbesuche und 85 auf zweite Stopps. Sechs weitere Pakete gingen nach verspäteter Übergabe zurück. Kein Fahrzeug blieb stecken.

In der ersten Iteration waren Abfahrten und Reihenfolge identisch. Die Strecken betrugen 76.505,78 / 77.633,69 / 77.731,69 km. Das Ende des Fahrzeugzeitfensters überschritten 46 / 45 / 45 Zustelltouren. In Iteration 26 hatten gegenüber der Referenz 379 bzw. 386 Zustelltouren andere Abfahrten, aber keine eine andere reguläre Stoppfolge. Alle gegenüber der Referenz neu nach dem Fahrzeugzeitfenster abgeschlossenen Zustelltouren hatten geänderte Abfahrten und keinen Shopbesuch. Die Veränderung der Verspätungen lässt sich damit nicht allein den zusätzlichen Stopps zuschreiben.

## Welchen Mechanismus als Nächstes testen?

1. **Dünn besiedelte Orte.** Bei 788 von 907 Fehlpaketen gab es keinen passenden Shop innerhalb von 1,5 km. Selbst wenn alle 181 Shops alle Anbieter annähmen, wären räumlich nur 166 Pakete abgedeckt. Mit 3 km und den bisherigen Verträgen wären es 259. Sinnvoll wäre eine Regel je Adresse mit einem ausdrücklich akzeptierten Abholpunkt im Ort oder auf einem ohnehin genutzten Weg. Ohne solchen Punkt würde ich das Paket für die reguläre nächste Tagestour vormerken. Ein Vergleich sollte zusätzliche Abholkilometer und die Zustellverzögerung mitzählen.
2. **Dichte Gebiete.** Bei 1.841 Fehlpaketen in der Stadt und 1.467 in den dichtesten Umlandzellen war ein ausgewählter Shop bei Ende des letzten planmäßigen Stopps schon geschlossen. Hier lohnt sich ein Versuch mit einem früheren Sammelstopp auf der verbleibenden Tour. Dabei nur bis dahin bekannte Fehlschläge berücksichtigen.
3. **Regel nach Erreichbarkeit.** Die Dichte dient der Auswertung. Für die operative Wahl sind ein erreichbarer, zulässiger Abholpunkt, seine Öffnungszeit, die Lage auf der verbleibenden Tour und die Empfängerpräferenz aussagekräftiger. Diese Vorschläge wurden noch nicht simuliert.

## Messaufbau und Grenzen

- Der gemeinsame Plan verwendet jsprit 1.8 mit acht Suchiterationen, das reguläre Replanning eine je Aufruf. Seeds jeweils 42, fünf Routing-Threads, 12 GiB Java-Heap, logische CPUs 2, 3, 6, 7, 8, 9. Die einmal gemessene Planung dauerte 1.459,381 s mit 6.119,703 CPU-s und 6.931,5 MiB Spitzen-RAM. Darin enthalten sind die erstmalige Netzaufbereitung und 21 min 14 s Routing. Die Spitzenwerte sind Windows-Arbeitssätze. Die einmalige Geoaufbereitung für 1,5 km (21,1 s), Datenkopien, Messplananpassung und Auswertung sind ausgenommen.
- Das Modell übernimmt den [Stadtversuch](benchmark-parcel-shops-city-2026-12-27.md) mit White Label für DHL, Hermes und Amazon, Anderten, Mikrohub Linden und 80 Radpaketen. Der Messaufbau verwendet dieselben Straßenanschlüsse der Depots, Überführungen ab 05:30 und Zubringer ab 07:00. Die regionale Vorprobe scheiterte an Tour 6 der Überführung ab Anderten. Ihr letzter Umschlag endete um 07:19:57, die Rückkehr um 07:50:11 lag nach der Frist 07:45.
- Für alle drei ausgewerteten Läufe wurde ausschließlich im Messplan diese Fahrt in zwei Direktfahrten aufgeteilt. Die vorhandenen Routen der Touren 4 und 15 zu denselben Links dienen für Wunstorf und Garbsen als Touren 6 und 66. Alle Service-IDs und Mengen blieben erhalten. Die Zeitprüfung blieb aktiv. Das ergibt 103 Eingangstouren, 66 Überführungen und einen Zubringer zusätzlich zu 1.475 Van- und zwei Radtouren. Die ursprüngliche Regionalplanung kann ohne diese Anpassung die Rückkehrfrist verletzen. Der abgebrochene Lauf ist ausgeschlossen.
- Die drei Varianten verwenden bytegleiche geroutete Carrier-, Netz- und Zuordnungsdateien. Service- und Rückkehrereignisse, Paket-IDs, Vorwahl ohne Kenntnis der Fehlschläge, Vertragsrechte, Fußwege, Stopplimits und Tageskapazitäten wurden abgeglichen. Die gefahrenen Kilometer der letzten Iteration stimmen mit den Linkereignissen überein. Das Modell hat keine nicht zugeteilten Pakete im Ausgangsplan. Der Vergleich nutzt die dynamischen QSim-Ereignisse. Beim abgeschalteten Modell gelten abgeschlossene Erstzustellungen als erfolgreich.
- Von 201.747 Paketen in der Nachfrage liegen 22 außerhalb der verwendeten Gemeindegrenzen. Der Regionalplan umfasst 201.725. Nach ursprünglicher Koordinate entfallen 90.121 auf Hannover und 111.604 aufs Umland. Die 90.121 enthalten alle 89.852 IDs des eigenständigen Stadtversuchs und weitere 269 Pakete. Die Stadtspalte ist ein Teil des Regionalplans.
- Das Bevölkerungsraster aus `final_grid_250_region_results_update.csv` wurde über `person_cou` aus deckungsgleichen Teilzellen auf 1 km² zusammengefasst. Die Schwellen 300 und 1.500 sind Auswertungsannahmen. Sechs Pakete ohne Rasterzuordnung, darunter keine Fehlpakete, gehen nur in die geografischen Summen ein.
- 181 von 185 erfassten Paketshops waren für die Zuordnung nutzbar. Es gelten die [Anbieterregeln](parcel-shops.json), 10 % effektive Fehlzustellungswahrscheinlichkeit, 08–19 Uhr, 50 Plätze je Standort, 15 Minuten Mehrzeit, 10 Minuten Schichtreserve, 120 Sekunden je Stopp und 10 Sekunden je Paket. Für UPS enthielt das Umland zwei passende Shops, für FedEx keinen. Die Fußwege auf dem vereinfachten [OpenStreetMap-Netz](https://www.openstreetmap.org/copyright) mit 545.438 Knoten sind Näherungen. Shopbestand, Öffnungszeiten und Verträge sind keine gesicherte historische Bestandsaufnahme. Die Ergebnisse beziehen sich auf einen Tag und einen Seed.
