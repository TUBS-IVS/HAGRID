# Flexible Tourdauer in der Region Hannover

**Für diesen Modelltag empfehle ich, Flex als eigene Variante zu behalten.** Die Zustellung braucht 56 Touren weniger und bringt netto 869 zusätzliche Pakete in Shops. Gleichzeitig fährt sie 3.935 km mehr. Die Mehrzeit nach sieben Stunden steigt von 184,2 auf 427,1 Stunden. 74 Touren dauern in der Simulation über neun Stunden. Bei einheitlichen Zuschlägen und ohne Zeitfensterstrafen spart Flex rund 6.044 € oder 0,98 %.

Region Hannover, 21 Kommunen · 13. Mai 2025 · 201.725 Pakete · Seed 42 · jsprit 1.8 · 27 MATSim-Iterationen pro Variante

[Gesamtdaten](benchmark-flex-region-2026-12-27.csv) · [2.898 Touren](benchmark-flex-region-2026-12-27-tours.csv) · [Verteilungen](benchmark-flex-region-2026-12-27-distribution.csv) · [Fremdlast und Iterationen](benchmark-flex-region-2026-12-27-load.csv)

## Laufzeit und Arbeitsspeicher

Jede Variante wurde von der regionalen Nachfrage bis zum Ende von MATSim neu durchgerechnet. Die Laufzeit ist die Summe der beiden Java-Prozesse inklusive Start und Ausgabe. Die RAM-Spitze ist der höhere der beiden maximalen Windows-Arbeitssätze. Die einmalige Shopaufbereitung, Kopien des Versuchsaufbaus und die Auswertung sind ausgenommen.

| Messgröße | Referenz | Flex | Änderung |
|---|---:|---:|---:|
| Gesamtlauf | 38 min 02 s | 42 min 51 s | +12,6 % |
| CPU-Zeit gesamt | 4.290,0 s | 4.982,4 s | +16,1 % |
| Maximaler RAM | 10,45 GiB | 11,13 GiB | +6,5 % |
| Planung | 854,9 s | 1.131,6 s | +32,4 % |
| Davon Van-Routing | 716,4 s | 933,0 s | +30,2 % |
| CPU-Zeit der Planung | 2.564,2 s | 3.215,8 s | +25,4 % |
| Maximaler RAM der Planung | 6,25 GiB | 8,47 GiB | +35,4 % |
| MATSim | 1.427,6 s | 1.438,9 s | +0,8 % |
| CPU-Zeit von MATSim | 1.725,8 s | 1.766,6 s | +2,4 % |

**277 von 288 zusätzlichen Sekunden entfallen auf die Planung.** Davon liegen rund 217 s zwischen Start des ersten und Abschluss des letzten der 299 Van-Carrier. In diesem Abschnitt nimmt auch die Java-CPU-Zeit von 2.383 auf 2.962 s zu. Eine zusätzliche Minute Differenz entstand bereits bei der Vorbereitung vor dem Van-Routing. Der auf diesem Rechner gemessene Mehraufwand lässt sich deshalb nur teilweise einer bestimmten Funktion zuordnen.

Beide Varianten liefen nacheinander mit derselben eingefrorenen JAR, Java 21, 12 GiB maximalem Heap, sechs logischen CPUs auf sechs verschiedenen physischen Kernen (0, 10, 13, 14, 17, 19), fünf Routing-Threads und deaktiviertem Tourencache. Die Reihenfolge war Flex-Planung, Referenzplanung, Referenzsimulation, Flex-Simulation. Die Prozessbindung lässt fremde Anwendungen auf diesen Kernen weiterhin zu. Die Messung erfasste Prozesszeit und Spitzenarbeitssatz etwa alle 0,35 s, den Verlauf der Fremdlast etwa alle 2 s. Mindestens 14,1 GiB RAM waren bei den Stichproben frei.

| Fremdlast auf zugewiesenen CPUs | Referenz | Flex |
|---|---:|---:|
| Planung | 7,24 % | 7,14 % |
| Van-Routing | 3,47 % | 3,09 % |
| MATSim | 25,84 % | 25,21 % |
| Gesamtlauf | 18,87 % | 17,26 % |

Die parallelen Hardware-Threads waren in der Planung mit 8,08 % und 13,02 % unterschiedlich belastet. Für die stabilen MATSim-Iterationen 1 bis 24 erfüllt allein Iteration 11 die bisherige Schwelle von höchstens 20 % Fremdlast und maximal fünf Prozentpunkten Abstand. Unter Einbezug der parallelen Hardware-Threads erfüllt keine Iteration beide Grenzen. In einer ergänzenden Auswertung ohne 20-%-Obergrenze liegen zwölf gleich nummerierte Iterationen auf beiden CPU-Gruppen jeweils höchstens fünf Prozentpunkte auseinander. Sie dauern nach MATSim-Stoppuhr im Mittel 49,2 s und 50,6 s. **Der kleine MATSim-Unterschied ist bei dieser Last und einem Laufpaar nicht belastbar.**

## Tourenqualität und Paketbilanz

Alle Zustelltouren umfassen die Fahrt vom Depot oder Mikrohub bis zur Rückkehr, einschließlich Warten, Bedienung und eventueller Shopabgaben. Die Touren- und Paketwerte stammen aus der letzten Iteration 26. 170 Versorgungstouren je Variante sind in den Gesamtkilometern und Kosten enthalten und von der Mehrzeitanalyse ausgenommen.

| Messgröße | Referenz | Flex |
|---|---:|---:|
| Zustelltouren einschließlich zwei Radtouren | 1.477 | 1.421 |
| Pakete je Zustelltour | 136,6 | 142,0 |
| Zustellkilometer | 67.094,7 | 71.030,0 |
| Kilometer je Zustelltour | 45,4 | 50,0 |
| Gesamtkilometer einschließlich Versorgung | 77.471,6 | 81.406,9 |
| Summierte Dauer der Zustelltouren | 8.365,8 h | 8.511,9 h |
| Reguläre Zustellstopps | 57.375 | 57.375 |
| Verspätete reguläre Stopps | 162 | 151 |
| Touren mit verspätetem regulärem Stopp | 59 | 62 |
| Verspätung an regulären Stopps insgesamt | 30,51 h | 23,71 h |
| Vor Fensterbeginn registrierte reguläre Stopps | 9 | 12 |
| Rückkehr nach Ende der Fahrzeugverfügbarkeit | 128 | 36 |
| Beim ersten Versuch zugestellt | 187.673 | 187.673 |
| Fehlpakete nach erstem Versuch | 14.052 | 14.052 |
| Im Shop abgegeben | 2.556 | 3.425 |
| Anteil im Shop abgegebener Fehlpakete | 18,2 % | 24,4 % |
| Rückläufer | 11.496 | 10.627 |
| Insgesamt zugestellt einschließlich Shop | 190.229 | 191.098 |
| Touren mit einem / zwei Shopstopps | 283 / 11 | 392 / 23 |

Die Abfahrten verschieben sich. In der Referenz starten 556 Zustelltouren vor Mittag, mit Flex 744. In beiden Läufen liegen alle verspäteten regulären Stopps auf Touren mit Start ab Mittag. Die Fahrzeugverfügbarkeit ist im Flex-Profil weiter gefasst. Ein späteres Fahrzeugende erklärt mit, warum es trotz längerer Touren weniger verspätete Rückkehrten relativ zum Fahrzeugfenster gibt.

Beide Läufe haben dieselben 14.052 fehlgeschlagenen Paket-IDs. 1.582 Pakete erreichen in beiden Varianten einen Shop, 1.843 nur mit Flex und 974 nur in der Referenz. Der Nettogewinn von 869 entfällt mit 358 Paketen auf die Stadt und 511 auf das Umland. Es gab 305 bzw. 438 zusätzliche Shopstopps. Bei einem bzw. zwei Shopstopps endete die Übergabe nach Ladenschluss. Dabei gingen sechs bzw. 16 Pakete zurück. Die erfolgreichen Übergaben erfüllen die Anbieter-, Kapazitäts- und Wegregeln. 80 Pakete gingen in beiden Fällen auf die zwei Lastenräder in Linden.

## Wo die Mehrzeit entsteht

![Dauer der langen Zustelltouren und Überstunden nach Betreiber](benchmark-flex-region-2026-12-27.png)

| Dauer der Zustelltour | Referenz | Flex |
|---|---:|---:|
| Bis einschließlich 7 h | 1.082 | 1.008 |
| Über 7 bis 7½ h | 253 | 155 |
| Über 7½ bis 8 h | 124 | 87 |
| Über 8 bis 8½ h | 16 | 58 |
| Über 8½ bis 9 h | 2 | 39 |
| Über 9 h | 0 | 74 |
| **Über 7 h insgesamt** | **395 (26,7 %)** | **413 (29,1 %)** |
| Davon über 8 h | 18 | 171 |
| Summierte Mehrzeit über 7 h | 184,2 h | 427,1 h |
| Davon Zeit oberhalb von 8 h | 3,5 h | 154,8 h |
| Davon Zeit oberhalb von 9 h | 0 h | 35,9 h |
| Mittlere Mehrzeit je betroffener Tour | 28,0 min | 62,0 min |
| Median der Mehrzeit je betroffener Tour | 24,4 min | 46,0 min |
| 95. Perzentil der Tourdauer | 7 h 45 min 42 s | 9 h 01 min 22 s |
| Längste Tour | 8 h 43 min 56 s | 10 h 24 min 46 s |

Die Überschreitungen betreffen vor allem die Länge der einzelnen Touren. Es kommen 18 Touren über sieben Stunden hinzu, aber 153 Touren mehr liegen über acht Stunden. Alle 74 Touren über neun Stunden starteten vor Mittag und hatten keinen Shopstopp. 63 lagen in der letzten Prognose bereits über 8½ Stunden. 63 von insgesamt 72 Touren mit so wenig Puffer überschritten neun Stunden. Diese 74 sehr langen Touren allein verursachen 183,9 Stunden Mehrzeit über sieben Stunden.

| Zielgebiet | Touren Referenz / Flex | Über 7 h Referenz / Flex | Mehrzeit Referenz / Flex | Über 9 h mit Flex |
|---|---:|---:|---:|---:|
| Nur Stadt Hannover | 619 / 614 | 90 / 91 | 48,2 / 59,1 h | 0 |
| Nur Umland | 802 / 750 | 282 / 302 | 123,9 / 350,8 h | 73 |
| Gemischte Touren | 56 / 57 | 23 / 20 | 12,1 / 17,2 h | 1 |

Das Gebiet richtet sich nach den ursprünglichen Paketadressen. Das Umland umfasst alle 20 Kommunen außerhalb der Stadt Hannover und enthält auch städtische Siedlungen. Eine gemischte Tour bedient beide Gebiete. Die Zusammensetzung kann sich zwischen den Varianten ändern.

| Betreiber | Touren Referenz / Flex | Zustell-km Referenz / Flex | Mehrzeit Referenz / Flex | Über 9 h mit Flex |
|---|---:|---:|---:|---:|
| DPD | 150 / 138 | 12.289 / 12.127 | 46,2 / 100,1 h | 15 |
| FedEx | 101 / 88 | 7.611 / 7.198 | 26,6 / 64,8 h | 13 |
| GLS | 132 / 118 | 10.268 / 9.871 | 45,9 / 98,0 h | 21 |
| UPS | 175 / 161 | 11.579 / 11.197 | 53,2 / 120,4 h | 25 |
| White Label | 919 / 916 | 25.347 / 30.637 | 12,3 / 43,7 h | 0 |

Im Verbund von DHL, Hermes und Amazon spart Flex drei Touren bei 5.290 zusätzlichen Kilometern. Die übrigen Betreiber zusammen sparen 53 Touren und 1.354 km. Bereits vor MATSim steigt die geplante White-Label-Fahrleistung von rund 28.722 auf 33.502 km. Damit entsteht der Unterschied schon bei der Tourenbildung. Die spätere Shopabgabe kann ihn allein nicht erklären.

## Kosten des Modelltags

**96,3 % der ausgewiesenen Einsparung entfallen auf geringere Zeitfensterstrafen.** HAGRID berechnet dafür 5 € je verspäteter Sekunde. Das ist eine Bewertungsannahme des Modells. Die Beträge sind keine nachgewiesenen Vertragsstrafen oder Lohnkosten.

| Bestandteil | Referenz | Flex |
|---|---:|---:|
| Fahrzeugfixkosten | 383.750,35 € | 373.157,95 € |
| Entfernungskosten | 31.681,41 € | 33.202,12 € |
| Zeitabhängige Fahrkosten | 7,00 € | 7,00 € |
| Bedienzeit | 179.595,02 € | 179.784,90 € |
| Umschlag Mikrohub und White Label | 17.452,63 € | 17.452,63 € |
| Gebuchte Überstundenzuschläge | 5,00 € | 4.189,32 € |
| Zeitfensterstrafen einschließlich Shopstopps | 549.355,00 € | 428.670,00 € |
| **Modellkosten gesamt** | **1.161.846,41 €** | **1.036.463,91 €** |
| Ohne Zeitfensterstrafen, gebuchte Zuschläge | 612.491,41 € | 607.793,91 € |
| Gleicher Überstundentarif für beide Tourensätze | 1.351,44 € Zuschläge | 4.189,32 € Zuschläge |
| **Ohne Strafen, mit gleichem Überstundentarif** | **613.837,84 €** | **607.793,91 €** |
| Je zugestelltem Paket einschließlich Shops, gleiche Bewertung | 3,23 € | 3,18 € |

Die Referenz prüft bei jedem Servicebeginn, ob seit dem ersten Service mehr als 7½ Stunden verstrichen sind. Die einmalige Pauschale von 5 € wurde im gesamten Referenzlauf nur bei einer Tour ausgelöst. Für den Tarifvergleich wurde die Pauschale durch die nach tatsächlicher Dauer berechneten Zuschläge ersetzt. Das ändert die Bewertung derselben gefahrenen Touren. Es wurde keine dritte Variante neu optimiert.

Der Transportertyp hat im regionalen Fahrzeugdatensatz einen Fahrkostensatz von 0 €/s. Das Profil verwendet für seine Zuschläge 28,80 €/h aus dem HAGRID-Servicesatz, beim Lastenrad 20 €/h aus dem Fahrzeugprofil. Zwischen sieben und acht Stunden gelten 25 %, danach 50 %, jeweils nur auf die zusätzliche Zeit. Die Rechnung fügt keinen vollständigen Grundlohn für sämtliche Fahrstunden hinzu. Ohne detaillierte Lohn- und Fixkostenaufteilung lässt sich aus den rund 6.044 € Differenz keine betriebliche Rendite ableiten. Die White-Label-Kosten fallen einmal je zugehörigem Paket an. Die Reservierung der Räder und die Mikrohub-Bedienkosten sind jeweils einmal enthalten.

## Vergleichsgrundlage und Prüfungen

- Die [Konfiguration](logistics-concepts.json) liefert das [Profil flex](logistics-concepts.md#flexible-tourdauer). Für den Versuch wurde die vorbereitete [regionale Shopkonfiguration](benchmark-parcel-shops-region-2026-12-27.md) mit 181 nutzbaren Shops, maximal 1.500 m Fußweg, Hauptshop und optionalem Ausweichshop übernommen. Die beiden Eingabedateien unterscheiden sich ausschließlich durch `variants.parcel_shop.overtimeProfile`. Beide verwenden denselben Variantennamen für konsistente Zufallszahlen.
- Die Referenz verwendet sieben Stunden als Grenze im jsprit-Lauf. Flex erlaubt im Plan bis zu neun Stunden und bewertet Mehrzeit bereits beim Einfügen von Stopps. Dabei berücksichtigt es die Fixkosten einer zusätzlichen Tour. Das Profil ändert auch die Fahrzeugverfügbarkeit, prüft spätere Abfahrtsänderungen erneut und begrenzt die Shoprückkehr anhand der tatsächlichen Abfahrt. Der Vergleich misst das gesamte Profil und kann die Wirkungen dieser Änderungen nicht einzeln trennen.
- Der Ausgangsplan enthält 0 bzw. 267 Touren über sieben Stunden und erreicht höchstens 6:59:59 bzw. 8:59:59. Die zuletzt ausgewählten Pläne enthalten nach den MATSim-Änderungen 148 bzw. 318 Touren über sieben Stunden und in beiden Fällen keine über neun. Prognosezeiten stammen aus letzter erwarteter Wegabfahrt plus Wegdauer abzüglich Tourstart. Die Auswertung zählt die tatsächliche Dauer von `Freight tour starts` bis `Freight tour ends`, inklusive Fahrten, Warten, Bedienung und Rückkehr. Die neun Stunden begrenzen nur die Planung. Mehrzeit bezieht sich auf die Zustelltour und ist keine vollständige Arbeitsschicht.
- Der regionale Messaufbau verwendet in beiden Varianten die bisherigen Depotanschlüsse ans gefilterte Straßennetz, Überführungen ab 05:30 und Zubringer ab 07:00. Zwei vorhandene Java-Klassen aus dem regionalen Versuchsaufbau setzen die Depotanschlüsse und die frühere Überführung um. Nach identischer Prüfung der Versorgungsaufträge und Fahrzeuge nutzten beide Simulationen denselben geprüften Versorgungsplan. Seine [Aufteilung der Tour 6 ab Anderten](benchmark-parcel-shops-region-2026-12-27.md) hält die Rückkehrfrist der Überführung ein. 103 Eingangstouren, 66 Überführungen und ein Mikrohub-Zubringer wurden gefahren.
- Die Planung verwendet acht jsprit-Iterationen. Je Aufruf des regulären Replannings wird eine jsprit-Iteration verwendet. Die Zeiten umfassen alle 27 MATSim-Iterationen. Die letzten Touren sind eine gemeinsame Stichprobe eines Tages und eines Seeds. Gleich nummerierte Touren in beiden Varianten sind wegen der Neuplanung nicht zwingend dieselben Touren.
- Straßen- und Radnetz, zeitliche Netzänderungen, Fahrzeugtypen, Paketzuordnung, Shopregeln und simulierter Versorgungsplan sind in beiden Varianten per Prüfsumme identisch. Alle 201.725 Paket-IDs und die 14.052 Fehlpaket-IDs wurden abgeglichen. In beiden Läufen sind alle Aufträge eingeplant und alle Fahrer zurückgekehrt. Keine steckengebliebenen Fahrzeuge. MATSim hat in beiden Läufen die Endzeit der letzten Aktivität eines Versorgungsfahrers automatisch auf unendlich gesetzt. Die Prüfung der Tourenden und Mikrohub-Übergaben war erfolgreich.
- Die gefahrenen Strecken wurden aus Linkereignissen summiert und mit den Carrier-Kostenattributen abgeglichen. Die geplante reguläre Stoppfolge wurde mit den Ereignissen abgeglichen. Die Shopauswahl wurde aus den geplanten Adressen nachgerechnet und gegen Anbieterrechte, Kapazitäten und tatsächliche Abgaben geprüft. Die 1.421 Flex-Zuschläge stimmen fahrzeugweise mit der unabhängigen Berechnung aus der Tourdauer überein.

## Daten lesen

Die CSV-Dateien verwenden Komma als Trennzeichen und Dezimalpunkt. `rigid` bezeichnet die Referenz. `flex` bezeichnet das Zeitprofil. In der Übersicht stehen `wall` und `cpu` in Sekunden, `peakMiB` in MiB, `other` und `sibling` in Prozent. `initial` beschreibt die Erstplanung, `forecast` den letzten ausgewählten Plan und `actual` die tatsächliche Fahrt. Die Dauerstatistiken sind in Stunden, `extraMean` und `extraMed` in Minuten. Perzentile verwenden den nächsthöheren Rang. Die Spalten `above7`, `above8` und `above9` zählen Touren. Das Suffix `h` bezeichnet die aufsummierte Zeit über der jeweiligen Schwelle. Die Klassengrenzen sind links offen und rechts geschlossen. In der Tourendatei sind Zeiten mit `_s` in Sekunden angegeben.

`costEur` umfasst alle Modellkosten inklusive Zeitfensterstrafen und White-Label-Umschlag. `tariff` bezeichnet den einheitlich bewerteten Zuschlag, `adjustedExTW` die Kosten mit diesem Zuschlag ohne Zeitfensterstrafen. `costTotal` ist die Summe der Carrier-Attribute vor dem gesonderten White-Label-Umschlag. Die Lastdatei unterscheidet den bisherigen Vergleich bei geringer Fremdlast (`matchedLow`), dessen Erweiterung um die Hardware-Threads (`matchedLowWithSiblings`) und die ergänzende Prüfung auf ähnliche Last beider CPU-Gruppen (`matchedWithSiblings`).
