# Fehlzustellungen in der Stadt Hannover

**Der Zweitversuch erhöhte die Gesamtzeit um 6 Minuten 56 Sekunden (+40,8 %). Die gebündelte Shopabgabe brauchte rund 22 Sekunden zusätzlich (+2,2 %).** Die beiden Testshops konnten zusammen nur 100 von 5.991 fehlgeschlagenen Paketen annehmen. Die Shopvariante eignet sich in dieser Form zum Test der Bündelung. Für einen Vergleich der Versorgungsqualität mit Zweitversuchen braucht sie mehr Standorte und realistische Kapazitäten.

[Messdaten als CSV](benchmark-failed-deliveries-city-2026-12-26.csv) enthalten beide Shopläufe, alle Varianten und die Aufteilung nach Fahrzeugart. Alle Zeiten beziehen sich auf die komplette Stadt Hannover am 13. Mai 2025 mit 89.852 Paketen. Die Tourenqualität bezieht sich jeweils auf einen simulierten Tag.

## Laufzeit und RAM

Die Gesamtzeit umfasst die gemeinsame Planung und alle 27 MATSim-Iterationen von 0 bis 26 einschließlich Einlesen und Schreiben. Die CPU-Zeit summiert die Arbeit der JVM-Threads über alle Kerne. Sie kann die verstrichene Zeit übersteigen.

| Variante | Gesamtzeit | Davon Simulation | CPU gesamt | RAM-Spitze | Fremdlast Simulation |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ohne Fehlzustellungen | 17 min 00 s | 886,1 s | 1.607,9 s | 11,59 GiB | 14,57 % |
| Zweitversuch | 23 min 56 s | 1.302,2 s | 2.187,2 s | 8,61 GiB | 15,19 % |
| Paketshop, Wiederholung | 17 min 22 s | 908,0 s | 1.637,4 s | 11,44 GiB | 13,89 % |
| Paketshop, stärker belasteter Erstlauf | 18 min 13 s | 958,5 s | 1.720,6 s | 11,44 GiB | 26,19 % |

**Wie viel erklärt die Rechnerlast?** Im Shop-Erstlauf belegten andere Prozesse zeitweise über die Hälfte der sechs CPUs. Die Wiederholung lag 50,5 Sekunden darunter. Beide Shopläufe lieferten identische Tourenzahlen, Strecken und Paketbilanzen. Der kleinere Aufschlag gegenüber der Referenz liegt in der Größenordnung der Laufzeitschwankungen. Beim Zweitversuch stieg auch die CPU-Zeit der Simulation um 51,8 %. Die Fremdlast erklärt diesen Anstieg nicht.

Eine Zusatzprüfung vergleicht dieselben Iterationsnummern 1 bis 24 ohne Start- und Abschlussphase. Für 20 davon lag die Fremdlast in allen drei Läufen bei höchstens 20 % und wich um höchstens fünf Prozentpunkte voneinander ab. Die Auslastung pro Iteration wurde aus rund zehnsekündigen Messintervallen interpoliert. Die MATSim-Stoppuhr erfasst die Phasen in ganzen Sekunden.

| Mittelwert über die 20 vergleichbaren Iterationen | Referenz | Zweitversuch | Paketshop, Wiederholung |
| --- | ---: | ---: | ---: |
| Fremdlast | 14,70 % | 15,18 % | 14,27 % |
| Ganze Iteration | 28,95 s | 44,55 s | 29,60 s |
| Darin Fahrtsimulation | 23,80 s | 39,30 s | 24,10 s |

Der zusätzliche Zeitbedarf beim Zweitversuch entsteht fast vollständig in der Fahrtsimulation. Die Wiederholungsregel ändert dort nur die Rückfahrt des Fahrers. Die lokale Wegsuche und die zusätzlichen Fahrt- und Serviceereignisse sind für eine nächste Profilierung relevant. Ihre Einzelanteile wurden nicht separat gemessen. Die reguläre MATSim-Neuplanung blieb aktiv. Fehlzustellungen lösen keinen zusätzlichen jsprit-Gesamtlauf aus.

Keine Variante erhöhte die beobachtete RAM-Spitze gegenüber der Referenz. Die Java-Speicherbereinigung arbeitete beim Zweitversuch häufiger, und die JVM ließ den Heap unterschiedlich stark wachsen. Aus der niedrigeren Spitze lässt sich keine verlässliche RAM-Ersparnis ableiten.

## Tourenqualität nach der letzten Iteration

In allen Läufen sind 633 Van-, zwei Rad- und 72 Versorgungstouren abgeschlossen. Die Versorgung enthält 47 Eingänge, 24 Überführungen und einen Zubringer. Es gab keine steckengebliebenen Fahrzeuge und keine nicht zugeteilten Pakete im Ausgangsplan. Die tatsächlichen Kilometer aus den Linkereignissen stimmen je Lauf mit der Carrier-Auswertung überein.

| Kennzahl | Ohne Fehlzustellungen | Zweitversuch | Paketshop |
| --- | ---: | ---: | ---: |
| Touren insgesamt | 707 | 707 | 707 |
| Kilometer einschließlich Versorgung | 24.048,8 | 25.972,3 | 24.078,0 |
| Mehrkilometer | — | 1.923,5 | 29,2 |
| Zusätzliche Stopps | 0 | 911 | 15 |
| Zustellfahrzeuge mit Zusatzstopp | 0 | 424 | 15 |
| Gesamtzeit der Zustelltouren einschließlich Service | 3.209,6 h | 3.277,9 h | 3.209,7 h |
| Reguläre Kundenstopps mit verspätetem Servicebeginn | 65 | 67 | 65 |
| Zustelltouren über Schichtende | 35 | 69 | 42 |
| Summierte Schichtüberschreitung der Zusteller | 19,7 h | 57,2 h | 24,9 h |
| Beim ersten Versuch übergeben | 89.852 | 83.861 | 83.861 |
| Beim Folgeversuch oder im Shop übergeben | 0 | 1.711 | 100 |
| Zurück zum Ausgangspunkt | 0 | 4.280 | 5.891 |
| Anteil übergebener Pakete | 100 % | 95,24 % | 93,44 % |

**Einordnung der Schichtüberschreitungen.** Bei gleicher Reihenfolge der regulären Stopps änderte MATSim bis zur letzten Iteration die tatsächlichen Startzeiten gegenüber der Referenz bei 246 Zustelltouren im Zweitversuch und 124 im Shoplauf. Gegenüber der Referenz überschritten beim Zweitversuch 36 Touren neu das Schichtende, zwei fielen weg. Nur zwei der 36 hatten selbst einen Zusatzstopp. Im Shoplauf hatten keine der elf neu überzogenen Touren einen Shopstopp. Die Differenzen der letzten Iteration enthalten damit auch Auswirkungen der geänderten Abfahrten. Der Vergleich vor der Neuplanung folgt unten.

## Welche Pakete wurden noch zugestellt?

Von 62.218 B2C-Hauspaketen scheiterten 5.991 an 1.130 ursprünglichen Ziel-IDs. Durch die gemeinsame Ziehung je Ziel sind das 9,63 % der Pakete bei konfigurierten 10 % Abwesenheitswahrscheinlichkeit. Die betroffenen Paket-IDs stimmen im Zweitversuch und in beiden Shopläufen exakt überein. 5.988 dieser Pakete waren im Van, drei auf dem Rad.

- **Zweitversuch.** Nach mindestens 15 Minuten ist ein weiterer Versuch zugelassen. Pro Tour gelten höchstens drei Zusatzstopps, 30 Minuten geplante Mehrzeit und 90 Sekunden Service je Stopp. Für 3.478 Pakete fand ein zweiter Versuch statt. 1.711 waren erfolgreich, 1.767 scheiterten erneut. Für 2.513 Pakete gab es keinen Zusatzbesuch. Die konfigurierte Wahrscheinlichkeit erneuter Abwesenheit beträgt 50 %. Insgesamt wurden 28,56 % der anfangs fehlgeschlagenen Pakete zugestellt.
- **Shopabgabe.** Die gerichteten Netzdistanzen wurden unabhängig vom Tourergebnis rückwärts von beiden Shopzugängen geprüft. Nur 536 Pakete liegen innerhalb von 1.500 m, davon 277 bei Linden und 259 bei Mitte. Die übrigen 5.455 lagen außerhalb. Beide Standorte erreichten jeweils 50 von 50 Plätzen. Die 100 angenommenen Pakete entsprechen 1,67 % aller Fehlschläge und wurden auf 15 Stopps gebündelt. Die Regel begrenzt die Tour auf zwei Shopstopps, 30 Minuten geplante Mehrzeit und 120 Sekunden Service je Stopp. Die Shops sind von 08:00 bis 19:00 Uhr geöffnet.
- **Folgerung.** Zusätzliche Plätze allein an diesen beiden Orten könnten höchstens die 536 räumlich erreichbaren Pakete abdecken, bevor Schicht- und Zeitgrenzen greifen. Für einen belastbaren Vergleich ist die räumliche Abdeckung die erste Stellschraube. Die beiden Standorte sind keine Abbildung des tatsächlichen Hannoveraner Shopnetzes.

## Was der direkte Vergleich zeigt

In Iteration 0 starteten alle 635 Zustelltouren zur gleichen Zeit wie in der Referenz und bedienten ihre regulären Stopps in derselben Reihenfolge. Die 72 Versorgungstouren kommen in allen Varianten hinzu. Die Kilometer stammen aus den tatsächlich befahrenen Links der QSim. Die folgende Tabelle bezieht sich nur auf diese erste Iteration. Das ist der sauberste Vergleich für die Zusatzfahrten vor dem regulären MATSim-Replanning.

| Variante | Zusatzstopps | Fahrzeuge mit Zusatzstopp | Pakete am Zusatzstopp | Mehrweg inkl. Versorgung | Zustelltouren über Schichtende |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ohne Fehlzustellungen | 0 | 0 | 0 | 0 km | 19 |
| Zweitversuch | 1.114 | 496 | 3.966 | +2.445,8 km | 36 |
| Paketshop | 19 | 19 | 100 | +44,7 km | 20 |

Alle 17 neu überzogenen Schichten beim Zweitversuch und die eine zusätzliche beim Shop betreffen in dieser Iteration Fahrzeuge mit Zusatzstopp. Bei realen QSim-Fahrzeiten kann die mit freien Geschwindigkeiten geprüfte Rückfahrt zu spät enden. Eine feste Reserve für Verzögerungen wäre deshalb ein sinnvoller Folgetest.

## Aufbau und Grenzen

- **Stadt Hannover, Dienstag, 13. Mai 2025.** Der Stadtfilter wirkt auf die gesamte Nachfrage. Versorgung und Rückfahrt dürfen die Stadtgrenze überschreiten. Die Straßen- und Radnetze verwenden 10 und 3 km Puffer. Alle 137.289 Straßenlinks hatten bereits Zonen. Die ergänzende Zonendatei hat keinen Link neu zugeordnet.
- **Gleiche Ausgangslage.** Basis ist [logistics-concepts.json](logistics-concepts.json), Variante `combined` mit White Label für DHL, Hermes und Amazon über Anderten, Mikrohub Linden, zwei Rädern und Van-Reserve. 89.772 Pakete gehen an Vans, 80 an Räder. Die Vergleichsregeln sind `retry` und `shop`. Datum, Nachfrage, Vergleichsseed, jsprit-Seed und MATSim-Seed sind gleich. Alle Seeds sind 42.
- **Vor dem Test erforderliche Korrekturen.** Die unveränderte Konfiguration brach ab. Hannover-Süd war an einen Radlink angeschlossen. Für den Versuch wurden Depotzugänge im gefilterten Straßennetz gesucht. In der anschließenden Probe endete die letzte Überführung um 07:55:07 Uhr und das Entladen in Linden um 08:38:08 Uhr. Die frühen Straßenversorgungen durften für alle gemessenen Varianten ab 05:30 statt 06:00 Uhr starten. Der Zubringer ab Anderten startet um 07:00 statt 07:45 Uhr. Unverändert blieben die Entladefrist um 08:20 Uhr, 20 Minuten Umschlag, die Freigabe um 08:40 Uhr und das Kundenfenster von 08:00 bis 20:00 Uhr. Im angepassten Plan gab es 24 statt 25 Überführungen. Der Abgleich aller 89.852 Paketdatensätze ergab keine geänderte Zuordnung. Die Anpassungen liegen nur im Messverzeichnis. Der reguläre Build wurde dafür nicht geändert.
- **Messung.** Java 21.0.7, jsprit 1.8 mit acht Suchiterationen in der Planung, fünf Routing-Threads, MATSim 0 bis 26 mit einer jsprit-Iteration im regulären Replanning, 12 GiB maximaler Java-Heap. Getrennte JVMs liefen nacheinander auf denselben CPUs 2, 3, 6, 7, 8 und 9. Der Rechner wurde mit anderen Prozessen geteilt. Die Fremdlast ist die Belegung der sechs CPUs abzüglich der gemessenen Prozess-CPU-Zeit, geteilt durch ihre gesamte Zeitkapazität. Während der Planung betrug sie 10,94 %.
- **Zeit und Speicher.** Die identische Planung wurde einmal mit 134,060 s Wandzeit, 489,953 CPU-s und 3.597,0 MiB Spitzen-RAM gemessen. Zu jedem vollständigen Simulationslauf einschließlich JVM-Start und Ausgabe wird diese Zeit addiert. Beide Prozesse laufen nacheinander. Maßgeblich ist daher der größere der beiden Spitzenwerte des Windows-Arbeitssatzes. Die Auswertung nach dem JVM-Ende ist ausgenommen. Ein abgebrochener Vorlauf wegen einer gesperrten Messdatei ist ausgeschlossen. Die Messintervalle wurden beibehalten.
- **Paketbilanz.** Die gerouteten Eingabedateien, Netzdateien und Paketzuordnungen waren bytegleich. Die Prüfung umfasst die tatsächlichen Erstversuche, Folgeereignisse auf demselben Fahrzeug, Rückläufe und die Versorgung. Für die Ergebnisquote gilt ein im Shop abgegebenes Paket als übergeben. Abholwege der Empfänger, erneute Disposition der Rückläufe am Folgetag und deren Kosten fehlen. Die alte statistische Markierung von 7.009 Paketen im gemeinsamen Eingabe-XML ist unabhängig von der dynamischen Regel. Für diese Analyse zählen die QSim-Ereignisse und die Rücklaufbilanz. Bei abgeschalteter Regel gelten alle abgeschlossenen Erstservices als erfolgreich.
- **Interpretation.** Die verwendeten Wahrscheinlichkeiten und die beiden Shops sind Szenarioannahmen. Ein Tag und ein Seed erlauben keine Hochrechnung auf andere Tage oder den realen Shopbestand. Die Kosten in der CSV enthalten auch modellierte Zeitstrafen und Umschlag. Bei unterschiedlicher Servicequalität ergeben sie keine wirtschaftliche Rangfolge.
