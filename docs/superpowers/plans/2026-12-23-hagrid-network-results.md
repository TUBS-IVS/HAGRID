# Region Hannover · Speicher und Laufzeit der Tourenplanung

Messung vom 23.12.2026 für den 13.05.2025. [Versuchsplan und Aufrufe](2026-12-23-hagrid-cargobike-microhubs.md) · [Netzparameter](2026-12-23-hagrid-scenario.example.json) · [Teststarter](../../../runs/hannover/RegionRun.java) · [Auswertung](../../../runs/hannover/compare_networks.py)

## Nachprüfung mit jsprit 1.8 am 23.12.2026

**Die vollständige Planung der Region Hannover dauert mit vorbereitetem Netz 16 min 34 s.** Die 439 ausgewählten Pläne stimmen einschließlich Fahrzeugen, Bedienreihenfolge, Links, Zeiten und jsprit-Scores mit Versuch C überein. Alle 201.725 Pakete sind eingeplant.

| Messgröße | C vor den Korrekturen | E nach den Korrekturen |
|---|---:|---:|
| Step A ab Prozessstart | 2.832,81 s | 993,65 s (−64,9 %) |
| Maximaler Windows-Arbeitssatz | 6.291,5 MiB | 5.150,1 MiB (−18,1 %) |
| Höchster belegter Heap nach einer Young GC | 2.892 MiB | 1.734 MiB |
| Zustellung | 390 Carrier, 1.556 Touren | 390 Carrier, 1.556 Touren |
| Versorgung | 49 Carrier, 130 Touren | 49 Carrier, 130 Touren |
| Zustellung / Versorgung | 84.851,192 / 8.755,317 km | 84.851,192 / 8.755,317 km |

Je ein Lauf mit demselben vorbereiteten Regionalnetz, JDK 21, 12 GiB Heap-Limit, acht Routing-Threads, zehn sichtbaren Prozessoren, Seed 42 und acht jsprit-Iterationen. Fertige Touren wurden nicht wiederverwendet. Der [XML-Abgleich](../../../runs/hannover/compare_networks.py) bestätigte gleiche Aufträge, vollständige Abdeckung, ausgeglichene Mengen an 21 Hubs und keine zu frühen Abfahrten, verspäteten Bedienungen oder verspäteten Rückkehrzeiten. Die ausgewählten Plan-Elemente wurden zusätzlich je Carrier verglichen. Alle Zustelltouren lagen innerhalb von sieben Stunden. Die Prozentwerte gelten für diesen Tag und diese beiden Messungen.

Ein Zwischenlauf D mit frischer Netzaufbereitung und vor der letzten Korrektur der Fehlmengen brauchte 20 min 21 s und maximal 6,92 GiB. Für einen ersten Start sollte daher mehr RAM eingeplant werden. Der frühere Durchlauf C nutzte bereits ein vorbereitetes Netz.

### Einzelversuch mit DPD 30539

Je eine frische JVM, 165 Aufträge, 137.289 Links, 8 Iterationen, Seed 42. Die Messung enthält Einlesen, instrumentierte Suche, Netzrouting und Planexport. Die vier Plan-XML-Dateien waren bytegleich, jeweils mit zwei Touren und Score −423,29258261368255.

| Aufeinanderfolgende Änderungen | Zeit | Spitzen-RAM | Wegsuchen | Vorwärtsanfragen mit Fahrzeug |
|---|---:|---:|---:|---:|
| Ausgangsstand | 27,50 s | 480,1 MiB | 53.956 | 29.838.697 |
| Doppelte Einfügeprüfung entfernt | 26,83 s | 460,4 MiB | 53.956 | 27.623.200 |
| Schichtbeginn und Abfahrt korrigiert | 26,88 s | 465,9 MiB | 53.956 | 27.540.867 |
| Statische Nachbarschaft nutzt Fahrzeugwege | 22,69 s | 460,4 MiB | 27.060 | 27.540.867 |

Die [Kostenabfrage](../../../hagrid/simulation/src/main/java/hagrid/core/routing/PlanningTransportCosts.java) nutzt bei einer einheitlichen Flotte und rein entfernungsabhängigen positiven Kosten den Fahrzeugweg für die Nachbarschaft. Sie gibt dabei Meter zurück. Die Geschwindigkeitsgrenze des Vans bleibt für seine Fahrzeit wirksam. Zeitabhängige Netze, schnellste Transferwege und gemischte Flotten behalten getrennte Profile. Zeit, Kosten und Strecke beziehen den Ziel-Link ein und lassen den Start-Link aus.

### Paketdaten und Auswertung

- Im alten XML standen 14.208 Fehlversuche. Die alte Python-Auswertung machte daraus 39.684, weil bei einem Treffer alle Pakete des Stopps zählten. Die korrigierte Auswertung reproduziert die 14.208 der alten Datei.
- Die Prüfung der einzelnen Zufallsziehungen fand einen zusätzlichen Fehler. Beim Wechsel von Hermes 30521 zu 30539 fehlte ein Fehlversuch des Auftrags `service_B2C_hermes_30521_0`. Nach der Zusammenlegung werden die Fehlschläge aus den tatsächlich zugeordneten Aufträgen gezählt. Im neuen Lauf stimmen XML und Auswertung für alle 390 Carrier überein, insgesamt 14.209 Fehlversuche (7,04 %). Das sind modellierte Fehlschläge bei eingeplanten Paketen.
- Alle 117.822 ursprünglichen Aufträge behalten ihre Gewichte in Reihenfolge. Die 201.725 Pakete ergeben 201.725 Gewichtseinträge, vorher 202.116. Für alte geteilte Stopps rekonstruiert Python die Aufteilung nach Paketart und Segmentreihenfolge. Ohne gespeicherte Paketpositionen bleibt die Zuordnung einzelner Fehlversuche zu Vans unsicher.
- Ein Quadrat von 1.000 mal 1.000 Metern ergibt in Hannover 1,000 km² statt 2,678 km². Die Flächenberechnung verwendet direkt EPSG:25832.

### Ereignisse und Neuplanung

Die separate White-Label-Probe mit einer QSim-Iteration lief ohne Fahrradnetzdatei. Alle 72 Touren endeten und alle 73 Bedienungen wurden abgeschlossen. Die eingefahrenen Links ergeben 4.246,427 km, genauso viel wie die gespeicherten Carrier-Distanzen. Die alte Dashboard-Summe lag um 19,709 km höher. MATSim protokollierte wie im früheren Lauf, dass es eine endliche Endzeit der letzten Aktivität auf unendlich setzt. Es gab keine steckengebliebenen Agenten in der geprüften Ereignisdatei.

Für dynamische Kosten bleiben die konkreten Links auch bei alten Szenarien mit `zoneCaching=true` maßgeblich. Die bisherige räumliche Näherung entfällt, der Schwellenwert hat keine Wirkung mehr. Zwei Ziele derselben Zone ergaben in beiden Abfragereihenfolgen 205 und 505 Sekunden. Vier parallele Erstanfragen für denselben Schlüssel lösten eine Wegsuche aus. Die Schichtprüfung lehnt im Zeitwechseltest 25.310 s ab und erlaubt 25.040 s. Laufzeit und RAM einer regionalen QSim sind mit den vorhandenen Daten weiterhin offen.

## Ursprünglicher Netzvergleich

**Ergebnis.** Mit vorbereitetem Regionalnetz und gemeinsam verwendeten statischen Wegen schloss HAGRID die Planung aller 201.725 Pakete in **47 min 13 s bei 6,14 GiB maximalem Prozessspeicher** ab. Die Erstaufbereitung des Netzes dauerte in einem eigenen Prozess 6 min 39 s bei maximal 1,87 GiB. Rechnerisch ergibt das 53 min 52 s für den ersten Einsatz. Die beiden Läufe mit der alten Berechnung erreichten während der Zustellplanung die festgelegte Speichergrenze.

**Empfehlung.** Die gemeinsame Wegberechnung für die statische Planung beibehalten. Den Netzzuschnitt weiterhin ausdrücklich über die Szenariodatei aktivieren. Vor einem Konzeptvergleich den Gleichstand bei mehreren gleich nahen Zustelllinks einheitlich auflösen und anschließend beide Netze mit derselben optimierten Wegberechnung vergleichen.

## Was vollständig durchlief

| Versuch | Netz und Berechnung | Abgeschlossene Zustell-Carrier | Zeit ab Prozessstart | RAM-Spitze |
|---|---|---:|---:|---:|
| A · `2312738` | Vollnetz, halbstündlich | 278 / 390 | Grenze nach 96 min 01 s | 12,49 GiB |
| B · `7697b6d` | Regionalnetz, halbstündlich | 268 / 390 | Grenze nach 52 min 05 s | 12,52 GiB |
| C · `1af9611` | Regionalnetz, statische Wege gemeinsam | 390 / 390 und 49 / 49 Versorgungs-Carrier | fertig nach 47 min 13 s | 6,14 GiB |

Alle Zeiten betreffen Step A einschließlich Auftragsbildung. Bei B und C lag das vorbereitete Netz bereits vor. A und B haben keine vollständigen Tourendateien. Ein prozentualer Zeitgewinn für den gesamten Tag lässt sich daraus nicht berechnen. C hat 50,9 % weniger Spitzen-RAM als das unvollständige B benötigt. Die Messung bezieht sich auf den maximalen Windows-Arbeitssatz des Java-Prozesses einschließlich Speicher außerhalb des Heaps.

Bei drei vollständigen Java-Speicherbereinigungen in Folge mit jeweils über 97 % Belegung des 12-GiB-Heaps wurde der Versuch beendet. Die Tabelle zeigt das erstmalige Erreichen. A wurde nach Kontrolle bei 99 min 09 s gestoppt, B automatisch bei 52 min 05 s. Das waren kontrollierte Abbrüche. Im GC-Protokoll von C lag der höchste beobachtete Wert vor einer Bereinigung bei 5.619 MiB. Eine explizite vollständige Bereinigung fand am Laufende statt. Die Messung sagt nichts über das Verhalten mit dem höheren Speicherlimit der regulären Startdatei aus.

## Was sich bei denselben Carriern geändert hat

Die Zeit läuft vom ersten Start der Zustellplanung bis zur letzten Fertigmeldung der jeweiligen Schnittmenge. Parallel können weitere Carrier bearbeitet werden. Die Zeitwerte sind reale Wartezeiten eines einzelnen Laufs auf dem Arbeitsplatzrechner. Hintergrundlast und Reihenfolge der parallelen Bearbeitung waren nicht vollständig kontrolliert.

**Welche Touren zählen?** Der letzte jsprit-Iterationsstand liegt vor der abschließenden Auswahl. `DepartureTimeReScheduler` prüft auch die Startlösung, verschiebt bei Bedarf die Abfahrt und bewertet die Kandidaten erneut. `RoutingSolutions.completePlan` prüft die Pläne anschließend in Kostenreihenfolge. Für die 268 gemeinsamen Carrier melden A, B und C bei der MATSim-Planerstellung jeweils **927 Tourenumwandlungen**, mit gleicher Zahl je Carrier. In C sind genau diese 927 Touren in den ausgewählten XML-Plänen enthalten. Über alle 390 Zustell-Carrier stehen im letzten jsprit-Iterationsstand 1.579 Touren, im fertigen Plan 1.556.

Bei A und B lassen sich nur Umwandlungen aus dem MATSim-Protokoll zählen. Jede von `MatsimJspritFactory.createPlan` verarbeitete Tour erzeugt hier eine Meldung zur Übernahme des Fahrzeugtyps. Ein später verworfener Kandidat könnte in dieser Zählung enthalten sein. Der XML-Abgleich ist nur bei C möglich. Das Skript weist untrennbare parallele Umwandlungen als unbekannt aus. Alle 268 gemeinsamen Fälle sind zuordenbar.

| Vergleich | Gemeinsame Carrier | Routingzeit | Touren in MATSim-Umwandlung | Dauer im letzten jsprit-Stand | Offene Aufträge dort |
|---|---:|---:|---:|---:|---:|
| B → C · nur statische Wege | 268 | 48 min 50 s → 27 min 42 s | 927 → 927 | 18.889.316,37 s in beiden | 0 → 0 |
| A → B · nur Netzzuschnitt | 268 | 79 min 14 s → 48 min 50 s | 927 → 927 | 18.848.103,02 s → 18.889.316,37 s | 0 → 0 |
| A → C · beide Änderungen | 278 | 89 min 48 s → 29 min 33 s | 975 → 975 | 19.962.427,66 s → 20.005.818,20 s | 0 → 0 |

**Statische Wege.** Die vier Eingabedateien für Zustellung und Versorgung sowie Straßennetz und Änderungsdatei sind für B und C laut SHA-256 jeweils bytegleich. Bei allen 268 gemeinsamen Carriern stimmen im letzten jsprit-Stand Iterationszahl, Tourenzahl (insgesamt je 938), offene Aufträge und der auf zwei Nachkommastellen protokollierte Kostenwert überein. Die Summe der Kostenwerte einschließlich Strafwerten beträgt jeweils 5.932.662,80. Die größte Abweichung der Tourendauer pro Carrier war kleiner als eine Nanosekunde. Die Routingzeit sank um 43,3 %, die Summe der parallelen Bearbeitungszeiten von 22.261,21 s auf 12.879,18 s. Identische Stoppreihenfolgen oder Kilometer in B und C lassen sich ohne vollständigen B-Export nicht belegen.

**Netzzuschnitt.** Bei 416 von 117.822 Aufträgen vor der Zusammenlegung wählte die räumliche Suche einen anderen Ziellink. Beide Links blieben in allen Fällen im Netz, und der Abstand zum gemeinsamen Projektionspunkt war gleich. 159 Koordinaten und 187 von 390 Carriern sind betroffen. Die zusammengefassten Stopps stiegen von 78.763 auf 78.786. Die Versorgungseingaben blieben bytegleich.

Von den 268 gemeinsamen Carriern in A und B hatten 162 identische Planungsdaten. Für diese stimmen die 485 MATSim-Umwandlungen, die 490 Touren im letzten jsprit-Stand, deren 9.497.750,97 Sekunden Gesamtdauer und die Kostenwerte je Carrier exakt überein. Alle Unterschiede liegen in der Gruppe mit veränderten Eingaben. Bei vier Carriern änderte sich die Zahl der Touren im letzten jsprit-Stand (insgesamt 933 → 938, betroffen waren `dhl_30159`, `dhl_30167`, `dpd_30539`, `dpd_31535`). In diesem Zwischenergebnis stieg die Dauer um 0,22 % und die Summe der Kostenwerte von 5.886.321,68 auf 5.932.662,80 (+0,79 %). Ein separater Einfluss entfallener Wege bei den 106 Carriern mit veränderten Eingaben ist damit noch nicht ausgeschlossen.

## Prüfung des vollständigen Plans C

| Stufe | Carrier | Aufträge | Touren | Netzstrecke | Fahrzeit | Tourendauer |
|---|---:|---:|---:|---:|---:|---:|
| Zustellung | 390 | 78.786 | 1.556 | 84.851,19 km | 8.202.451 s | 31.409.948 s |
| Versorgung | 49 | 130 | 130 | 8.755,32 km | 495.740 s | 729.740 s |

- Die ausgewählten Pläne enthalten jeden Auftrag der entsprechenden Eingabedatei genau einmal. Alle gerichteten Linkfolgen sind verbunden. Die Strecken zählen je Fahrt Zwischenlinks und Ziel, ohne doppelte Zählung des Startlinks. Tourendauer umfasst auch Warten und Bedienung.
- Aus 117.821 Zustellungen wurden nach einer kapazitätsbedingten Aufteilung 117.822 Aufträge vor dem Zusammenlegen. Vor und nach diesem Schritt bleiben 46.700 B2B- und 155.025 B2C-Pakete erhalten.
- Die 201.725 ankommenden Pakete entsprechen der Zustellmenge. 38.948 davon fahren ab DHL Anderten auf einem zusätzlichen Abschnitt. Über alle Versorgungsabschnitte ergeben sich deshalb 240.673 Paketbeförderungen. An allen 21 beteiligten Depots entspricht der Eingang abzüglich Weitertransport der lokalen Zustellmenge.
- Keine verfrühte Fahrzeugabfahrt, Ankunft nach dem spätesten Servicestart oder verspätete Rückkehr laut exportierten Planzeiten. Übergaben zwischen Stufen und reale Fahrzeiten unter Verkehr sind damit nicht geprüft. Für die regionale QSim fehlten die separate `sim-config.xml`, ein geprüftes Radnetz und die zugehörigen Zonendaten.
- MATSim warnte beim XML-Export vor einem fehlenden Konverter für das Java-Objekt `Hub`. Die für die Bilanz verwendeten IDs `hubId` und `destinationHub` sind in den Ausgaben vorhanden. Vor einem späteren Neustart aus XML prüfen, welche weiteren Standortattribute benötigt werden.

## Technische Einordnung

Das Straßennetz mit 10 km Puffer um alle 21 Gemeinden enthält 137.289 von 544.514 gerichteten Links (−74,8 %) und 58.782 von 230.735 Knoten. Alle vier Einfahrten und 22 Depotanschlüsse blieben erhalten. Ein unabhängiger XML-Abgleich hat aus 5.283.113 Netzänderungen die 2.146.130 relevanten Ereignisse herausgefiltert. Reihenfolge, Zeiten, Linkverweise und Werte stimmen mit der ausgegebenen Änderungsdatei überein.

Die Zahl der gespeicherten Kostenwerte erreichte in A und B jeweils die protokollierte Schwelle von 67.108.864. C erreichte 16.777.216 und blieb unter der nächsten Schwelle von 33.554.432. Das sind Zählergrenzen. Der Test für einen statischen Weg über 48 halbstündliche Abfahrten misst exakt eine statt 48 Berechnungen. Richtung und Fahrzeugtyp bleiben getrennt. Bei geplanten Geschwindigkeitsänderungen und unbekannten Netzimplementierungen bleibt das bisherige Intervall von 1.800 Sekunden bestehen. Die Änderung betrifft die MATSim-Freight-Kosten der HAGRID-Erstplanung einschließlich White-Label-Transfer. jsprit 1.8, QSim und Neuplanung bleiben unverändert.

**Messbedingungen.** JDK 21, frische JVMs, acht Routing-Threads bei zehn sichtbaren Prozessoren, jsprit-Seed 42, maximal acht Iterationen, keine Wiederverwendung fertiger Touren. Gleiches Gebiet, Kennung `BASECASE_13052025_NETAB`, Van-Größe `160_l`, reguläre Zustellung ohne White Label, Amazon-Verschiebung um eine Stunde, Zusammenlegung aktiv. Das rekonstruierte Basisnetz und eine minimale MATSim-Konfiguration ohne vorgeladenes Netz wurden in allen Läufen eingesetzt. Das vermeidet doppeltes Laden aus einer archivierten Simulationskonfiguration. Der Test umfasst 404 erfolgreiche HAGRID-Tests, darunter neun zur Netzaufbereitung und vier zur statischen und zeitabhängigen Kostenberechnung.
