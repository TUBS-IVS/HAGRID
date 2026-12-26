# MATSim Bicycle für HAGRID – Vergleich und Umsetzungsplan

## Ziel und Entwurf

Auf dem SUMO-1.25-Netz der Region Hannover sollen Steigung, Belag und Infrastruktur
die Zustellbarkeit und die Touren der Lastenräder beeinflussen. Die Regeln für
Pakete, White Label, Wellen, Van-Reserve und Kosten bleiben in HAGRID. Grundlage
sind der [Profilversuch](2026-12-24-hagrid-profile.md) und die
[Konfiguration](../../../runs/hannover/bike/profile.md) auf Stand `5e106ce`.
Java 21, MATSim und Bicycle 2025.0, HAGRID Freight, jsprit 1.8.

**Entscheidung.** Pro Szenarionetz berechnet der originale MATSim-Rechner aus
Referenztempo, Wegmerkmalen und Höhen einmal je gerichteter Kante die freie
Geschwindigkeit. HAGRID begrenzt sie anschließend wie bisher je Fahrzeug.
Dieses Modell setzt ein gemeinsames Fahrverhalten im Netz voraus. Verschiedene
Fahrzeuge dürfen langsamer sein. Bei unterschiedlichen Antrieben und
Lastkennlinien bräuchte jedes Profil künftig eigene Faktoren. Geänderte
Streckengeschwindigkeiten gehen in die bestehende Cache-Kennung ein.

Ein allein in QSim registriertes BicycleModule würde die vorgeschaltete
Paketauswahl und die von Freight selbst gebauten jsprit-Kosten umgehen.
Ein zusätzliches Modul über bereits korrigierten Kanten könnte die Geschwindigkeit
erneut absenken. Eine eigene Kopie der Formeln würde Wartung und Tests verdoppeln.
Deshalb wird nur der Geschwindigkeitsrechner des Contrib eingebunden.
Die Fahrzeiten der Planung entsprechen freier Fahrt. QSim kann durch Warten,
Kapazität und Zeitschritte abweichen. Die spätere Neuplanung darf diese
Beobachtungen weiter berücksichtigen.

## Vergleich am Quellcode

| Projekt | Was der Code tut | Konsequenz für HAGRID |
| --- | --- | --- |
| [Bicycle 2025.0](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/BicycleLinkSpeedCalculatorDefaultImpl.java#L46-L91) | Multipliziert Referenztempo, Infrastruktur-, Oberflächen- und Steigungsfaktor. Die Linkgeschwindigkeit bleibt Obergrenze. Ein Anstieg braucht Höhen an beiden Enden. Bergab gibt es keinen Bonus. Auf `cycleway` greift die Belagstabelle dieser Version nicht. | Originalrechner verwenden. Auf einem Weg mit 5 % Anstieg und ansonsten neutralen Faktoren werden aus 15 km/h 11,25 km/h. Bei 25 km/h Ausgangstempo würde eine Kappung auf 15 km/h diesen Unterschied verdecken. |
| [BicycleModule](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/BicycleModule.java#L58-L82) und [Bewertung](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/AdditionalBicycleLinkScoreDefaultImpl.java#L28-L52) | Eigene Modusbindungen, Kosten für Komfort, Steigung und Infrastruktur sowie Ereignisse. | Beschäftigte und Paketdienstleister haben andere Ziele als private Radfahrende. Die HAGRID-Bewertung bleibt in Euro. Kein zusätzlicher Komfortmalus ohne Kalibrierung. |
| [Höhenbeispiel](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/network/CreateBicycleNetworkWithElevation.java) | Schreibt Rasterhöhen als Z-Koordinate auf Netzknoten. | Auf das bestehende gerichtete Netz übertragen. SUMO-Zugang, Link-IDs, Richtungen und Längen erhalten. Rasterabdeckung und fehlende Werte prüfen. |
| [FOCA, Zubringer und Mikrodepots](https://github.com/msmobility/foca/blob/e630748a2cadc0d0fd3ab6b9672cde075a0014bd/src/main/java/de/tum/bgu/msm/freight/modules/assignment/CarriersAndServicesGenerator.java#L134-L190) | Sammelt Pakete je Mikrodepot, plant die Anlieferung und bildet einen eigenen Rad-Carrier. Nutzt dort motorisierten Zugang, feste Schicht und eine unbegrenzte Radflotte. | Die Trennung haben wir bereits. Getrennte Zugänge, endliche Flotten, gemessene Übergabe, Tageskapazität und Nutzlast beibehalten. Keine parallele Depotklasse. |
| [FOCA, Moduswahl](https://github.com/msmobility/foca/blob/e630748a2cadc0d0fd3ab6b9672cde075a0014bd/src/main/java/de/tum/bgu/msm/freight/modules/shortDistanceDisaggregation/ContinuousApproximationModeChoice.java#L220-L279) | Vergleicht Kombinationen nach Gebiet und Ladungsklasse einschließlich Zubringer, Zusatzumschlag, Zustellkosten und Dichte. | Später als Vorauswahl für Standort- und Flottensuche nutzbar. Nur tatsächlich geroutete, vollständig zugestellte Varianten über `compare_hubs.py` vergleichen. Keine Änderung der vereinbarten regelbasierten Zuteilung. |
| [FOCA, Netz](https://github.com/msmobility/foca/blob/e630748a2cadc0d0fd3ab6b9672cde075a0014bd/src/main/java/de/tum/bgu/msm/networkEdition/PrepareNetworkForCargoBikeMode.java#L109-L135) und [Fahrzeit](https://github.com/msmobility/foca/blob/e630748a2cadc0d0fd3ab6b9672cde075a0014bd/src/main/java/de/tum/bgu/msm/freight/modules/assignment/MyNonCongestedTravelTime.java#L16-L43) | Ergänzt Radlinks mit einem Sonderattribut und prüft den Fahrzeugtyp bei den Fahrzeiten. | Bestehende getrennte Modusnetze und echte Zugangsrechte erhalten. Keine künstliche Gegenrichtung und keine Strafzeit als Ersatz für ein Verbot. |
| [LEAD Lyon](https://github.com/Horizon-LEAD/lead-lyon/blob/8eb7492a65addabe0a8c7eb14aa1988ba1575d53/parcels/lead-java/src/main/java/lead/backend/examples/GeneratePreset.java#L41-L92) und [IRTX](https://github.com/Horizon-LEAD/irtx-jsprit/blob/a42e2d88be24c0c13ecb1b1cf6f03b7a7b660de9/README.md#L168-L200) | Bündelungszentren mit zugelassenen Fahrzeugtypen und Betreiberprofilen. Auswertung je Tour mit Kosten, Energie und Emissionen. Optional Näherung über Luftlinie. | Standorte, Betreiber und Fahrzeuge bleiben getrennt konfigurierbar. Energie je Tour ist eine spätere Erweiterung mit lokalen Verbrauchsdaten. Das geprüfte Netz bleibt maßgeblich. |
| [LMLSimulations](https://github.com/yannismate/LMLSimulations/blob/79fcd8576c7c5aac04c990639e8eaf88f55c0b44/src/main/java/de/tum/logistics/problems/MicroHubDeliveryProblem.java) | Ein endliches jsprit-Problem je Hub, 40 Plätze, 30 % Flottenaufschlag und SUMO-Ausgabe. | Die Aufteilung pro Hub passt zu unseren Wellen. Flottengröße als Szenarioparameter belassen. Keine pauschale Reserve, keine zweite Betriebssimulation. |

## Was entfällt und was bleibt

- Im Bicycle-Pfad entfallen die eigene Belagstabelle und pauschale OSM-Steigungsgrenzen.
  `network.bikeSpeedKmh` bleibt für bestehende Experimente und schließt
  `network.bicycle` aus. Ein späterer Ausbau der alten Schnittstelle lohnt sich
  erst nach Migration der gespeicherten Szenarien.
- `BikeAccess` prüft gerichtete Reichweite, Rückweg und Schicht. `MicroHubAllocator`
  prüft Anbieter, Masse, Plätze und Kapazitäten. `ModeNetworks` trennt Netze.
  `ZoneBasedTransportCostsFactory` schützt den Fahrzeugdeckel bei der Neuplanung.
  Der Contrib ersetzt keine dieser Aufgaben.
- Das regionale Ausgangsnetz enthält 153.752 Knoten ohne Z. Bei 360.475 von
  362.864 gerichteten Links fehlt die OSM-Neigung. Ohne Höhenquelle ist nur
  die Wirkung von Belag und Infrastruktur belegbar.

## Umsetzung und Prüfreihenfolge

1. [x] `ScenarioFile`, `ScenarioFileLoader`, `ScenarioFileLoaderTest`. Optionale
   Netzkonfiguration und Prüfung vor dem Lauf. Konflikte, Nulltempo, fehlende
   Attribute und geforderte Höhen mit der Link-ID melden. Alte Dateien beibehalten.
2. [x] `hagrid/simulation/pom.xml`, `RegionalBikeNetwork` und Adapter. Originalen
   Contrib nach dem Zuschnitt einmal anwenden. Gegenrichtung, 5 % Anstieg,
   Schotter, unbekannter Belag und Kappung durch den Link testen.
3. [x] `classify_links.py` und `test_region.py`. Optionales Höhenraster in Metern
   auf die vorhandenen Knoten abbilden. Unvollständige Abdeckung und NoData
   ablehnen. Ohne Raster bleibt die bisherige Ausgabe nutzbar.
4. [x] XML-Übergang und Wiederverwendung des vorbereiteten Netzes absichern.
   Verlorene Netze beim Simulationsstart erkennen. An einer Fahrt die Zeit in
   Reichweitenprüfung, Freight und QSim gegenprüfen. Auto-Netz unverändert lassen.
5. [x] Gesamttests und Vergleich auf demselben Hannover-Prüffall mit identischen
   Paketen, Flotte, Seed und Threads. Prozesslaufzeit, Arbeitssatz, Touren,
   Strecken, Zeiten und Übergaben prüfen. Begrenzte Aussagekraft dokumentieren.

## Region Hannover am 26.12.2026

Ausgangsdaten © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright)
unter ODbL 1.0, siehe [SUMO-Export 1.25.0](../../../runs/hannover/bike/region-hannover.md).
Höhen aus [LGLN (2026), DGM1](https://lgln-geodaten.niedersachsen.de/startseite/geodaten_karten/3d_geobasisdaten/dgm/digitale-gelandemodelle-dgm-143150.html)
unter [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
Bearbeitung für den Versuch mit folgendem Verfahren.

1. Über den [WCS](https://opendata.geoservices.lgln.niedersachsen.de/dgm_wcs?service=WCS&request=GetCapabilities&version=2.0.1)
   den Datensatz `ni_dgm1` auf einem **20-m-Ausgaberaster** anfordern. EPSG:25832,
   X von 512000 bis 592000, Y von 5771800 bis 5839800. Vier Spalten und zwei
   Zeilen mit jeweils 20 × 34 km. Die erste Kachel verwendet diese Abfrage.

   ```text
   https://opendata.geoservices.lgln.niedersachsen.de/dgm_wcs?service=WCS&version=2.0.1&request=GetCoverage&coverageId=ni_dgm1&format=image%2Ftiff&subset=x(512000,532000)&subset=y(5771800,5805800)&scaleSize=x(1000),y(1700)
   ```

2. Acht GeoTIFFs mit `rasterio.merge.merge` zusammenfügen. Pro Knoten die
   Höhen bilinear aus benachbarten Zellmitten interpolieren, wie im
   [Import](../../../runs/hannover/bike/profile.md#matsim-bicycle-auf-dem-sumo-radnetz)
   beschrieben. Die Übernahme des jeweils nächsten Zellwerts erzeugte bei
   kurzen Abschnitten an Zellgrenzen künstliche Sprünge.
3. Zeilenweise mit dem klassifizierten SUMO-Export vergleichen. Nach Entfernung
   der Z-Koordinaten sind die beiden entpackten Netze identisch. 153.752 Knoten
   haben endliche Höhen zwischen 22,43 und 419,21 m. Auf 362.864 gerichteten
   Kanten fehlt 108.103-mal die Oberfläche. Ohne Angabe bleibt der Faktor neutral.
4. Die absolute Höhendifferenz durch die jeweilige Linklänge teilen. Das
   99. Perzentil beträgt 9,28 %, das Maximum 41,13 %. 439 gerichtete Links
   überschreiten 18 % im Betrag, davon 220 bergauf. Bei +18 % erreicht
   der Steigungsfaktor von Bicycle 2025.0 seine Untergrenze. Das ist eine
   Prüfschwelle. Alle Links sind erhalten. Brücken, Tunnel und kurze Rampen
   benötigen bei konkreten Standortentscheidungen eine Prüfung vor Ort.

SHA-256 der lokalen Versuchsdateien, einschließlich der Kompressionsmetadaten.
Die Daten des WCS können sich bei späterem Abruf ändern.

| Datei | SHA-256 |
| --- | --- |
| `lgln-dgm20.tif` | `ea876fdb129700fe3a8026e3beaea472087e45f5413424ef7b0d57b44f520f01` |
| `hannover-bicycle.xml.gz` | `bd80355e8213c5700fcdde418e1a4205e546a48f530f6e435e65865bb5e5457f` |

## Ergebnis des Prüflaufs in Linden

Die vier Varianten der Profildatei mit `network.bicycle` bestehen die
Eingabeprüfung des gebauten HAGRID-JARs einschließlich der Rad- und
Straßenzugänge für Linden und Mitte. Die durchgängige Messung verwendet den
kleinen White-Label-Prüffall aus `CargoBikeTourTest` mit drei Paketen, einem
Rad mit 40 Plätzen, Anderten als Quelle, einem Teststraßennetz mit vier Links
und dem echten Radnetz. Der Test lädt das gesamte entpackte Radnetz und
schneidet es mit 3 km Puffer auf 61.374 Links zu. An 21.831 Links unterschreitet
Bicycle ohne Höhen das neutrale Tempo, mit Höhen an 41.600.

Die Zeiten reichen vom Start einer frischen JVM bis zum Ende nach QSim
(Iterationen 24 bis 26). Die separate Rasteraufbereitung und die Erzeugung
der regionalen Nachfrage sind nicht enthalten. Java 21, 6 GiB maximaler Heap,
vier feste logische CPUs (2, 7, 8, 9), zwei Routing-Threads, jsprit 1.8 mit
acht Iterationen und Seed 42. Die Spalte Fremdlast gibt den geschätzten Anteil
anderer Prozesse an der Kapazität der vier CPUs während des Versuchs an.

| Variante | Laufzeit s | CPU-Zeit s | RAM-Spitze MiB | Fremdlast | Planung und Ausgabe s | Radfahrzeit s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Bestand A | 30,092 | 34,641 | 2.722,2 | 15,23 % | 1,577 | 106 |
| Bicycle ohne Höhen | 31,001 | 36,484 | 2.394,8 | 14,76 % | 1,572 | 106 |
| Bestand B | 29,390 | 34,828 | 1.887,0 | 25,64 % | 1,410 | 106 |
| Bicycle mit Höhen | 32,066 | 37,297 | 2.154,4 | 13,78 % | 1,590 | 109 |
| Bestand C | 30,580 | 36,609 | 1.733,0 | 16,64 % | 1,591 | 106 |

- Der Lauf mit Höhen lag 1,974 s bzw. 6,6 % über dem Median der Kontrollen.
  Gegenüber der letzten Kontrolle entfielen 1,38 s der Differenz von 1,49 s
  auf Start und Netzvorbereitung. Die gemessene Planungszeit einschließlich
  Ausgabe liegt im Bereich der Kontrollen. Der Spitzenarbeitssatz des Prozesses
  schwankt bereits ohne Bicycle um 989 MiB. Ein Einzelversuch pro Modell
  erlaubt keine belastbare Aussage zur Speicherwirkung oder zur Laufzeit bei
  voller Regionsnachfrage.
- Identische ausgewählte Touren und Stoppfolgen in allen fünf Läufen, geprüft
  anhand der Service-IDs und Routen sowie der acht in QSim befahrenen Radlinks
  und des Zustelllinks. Fünf Touren inklusive Versorgung, zwei Pakete per Rad,
  eines regulär per Van, keine Reserve. 420,486 m Rad, 400 m Van, 1.200 m
  Versorgung. Entladung, Umschlag und Freigabe wurden vor der Radabfahrt
  eingehalten. Die Modellkosten stiegen von 106,0849 auf 106,1016 Euro.
- Ausgeschlossen ist der erste Höhenlauf mit einem Rundungsfehler bei der
  horizontalen Distanzberechnung. Er ordnete die Lieferung der Gegenrichtung
  zu. Der Regressionstest mit den Koordinaten aus Linden sichert die einheitliche
  Projektion für 2D und 3D ab. Die Tabelle enthält den korrigierten Höhenlauf.
- 535 HAGRID-Java-Tests und 166 Python-Tests bestanden. Das ausführbare JAR
  enthält Bicycle 2025.0 und jsprit 1.8. Für einen kontrollierten Vergleich
  größerer Varianten zuerst die steilen Abschnitte im jeweiligen Einzugsgebiet
  sichten und die Referenzgeschwindigkeit anhand von Lastenradfahrten prüfen.
