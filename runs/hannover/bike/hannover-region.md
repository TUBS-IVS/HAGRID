# Lastenradnetz für die Region Hannover mit SUMO 1.25.0

Das regionale MATSim-Netz versorgt alle 21 Gemeinden. Das Ergebnis
`hagrid/hannover-cargobike.xml.gz` ist die Quelle für HAGRID. Das vorgelagerte
SUMO-Netz `sumo125/bike.net.xml.gz` enthält auch nicht durchgängig erreichbare
Abschnitte. Der geprüfte Stand dient dem Modellversuch. Die Befahrbarkeit für
ein konkretes Lastenrad ist vor einer Betriebsstudie zu prüfen.

## Aufbau

Als Eingabe dienen die regionale OSM-Datei und der HAGRID-Gemeindelayer
`Region Hannover.shp` mit SHX, PRJ und DBF. Mit Python 3.13 wurden osmium 4.4.0,
GeoPandas 1.1.1, pyogrio 0.11.1, Shapely 2.1.2, pyproj 3.7.2, NumPy 2.3.3 und
SciPy 1.16.2 verwendet. `SUMO_HOME` zeigt auf die Installation mit
`bin/netconvert.exe` bzw. `bin/netconvert`. Die Versionsprüfung verlangt 1.25.0.

Ab der Repository-Wurzel mit einem neuen Ausgabeordner ausführen.
Die drei Schritte sind unabhängig wiederholbar mit den jeweiligen Eingaben
und einem unbenutzten Ziel. Für einen geänderten Export genügt der letzte Schritt.

```powershell
$bike = 'runs/hannover/bike'
$source = 'D:/data/niedersachsen-260101.osm.pbf'
$boundary = 'D:/data/hannover/geodata/Region Hannover.shp'
$out = '.superpowers/hannover-bike-125'
python -B "$bike/region.py" --source $source --boundary $boundary --output-dir $out
python -B "$bike/sumo_region.py" --input-dir $out --sumo-home $env:SUMO_HOME --output-dir "$out/sumo125"
python -B "$bike/export_bikes.py" --input-dir "$out/sumo125" --boundary $boundary --output-dir "$out/hagrid"
python -B -m unittest discover -s $bike
```

Die drei Protokolle `source.json`, `sumo125/sumo.json` und `hagrid/audit.json`
enthalten Prüfsummen, Parameter, Laufzeiten und die Abdeckung je Gemeinde.
Die großen Netzdateien verbleiben lokal. Beim
[Start der Szenarien](../cargobike-microhubs.md) die JVM-Option
`-Dhagrid.network.cargobike=<absoluter Pfad zu hannover-cargobike.xml.gz>`
für die aktive Radvariante angeben. Mit `--validate-only` lassen sich
Zugangslinks und Konfiguration vor der Planung prüfen. Ohne
[Radprofil](profile.md) benötigt der Fuhrpark den Fahrzeugtyp `ct_cep_bike`.
Mit Profil erzeugt HAGRID den Typ je Kette aus der Szenariodatei.

Für [MATSim Bicycle mit Höhen](profile.md#matsim-bicycle-auf-dem-sumo-radnetz)
das geprüfte Netz anschließend klassifizieren. Der Vergleich mit dem
[Bicycle-Prüflauf](../../../docs/superpowers/plans/2026-12-26-hagrid-bicycle.md) dokumentiert die
Datenquelle, die Netzkontrolle und den durchgängigen Versuch.

## Datengrundlage und Regeln

- © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright),
  ODbL 1.0, Niedersachsen vom 01.01.2026 um 21:21:30 UTC.
  Die Nachfrage vom 13.05.2025 ist älter. Die Gemeindeflächen werden in
  EPSG:25832 vereinigt und um 3.000 m erweitert. Alle schneidenden Wege
  bleiben vollständig erhalten, auch wenn beide Enden außerhalb liegen.
  Der zweite Puffer im HAGRID-Szenario betrifft den Zuschnitt um aktive Hubs.
- Der ungeprüfte SUMO-OSM-Import verlor im [Vorversuch](../../../docs/superpowers/plans/2026-12-23-hagrid-cargobike-microhubs.md)
  zulässige Gegenrichtungen und erlaubte private Wege. Deshalb berechnet
  `region.directions` das statische Radprofil vorab. SUMO erhält Knoten,
  Kanten mit der projizierten Geometrie und alle Fahrbeziehungen als PlainXML.
  Die Profileinstellungen für Zugang, Richtung und Straßenklassen sind in
  `region.py` einsehbar. Das Profil enthält auch Straßen mit Radverkehr.
- Treppen, private oder bedingt freigegebene Abschnitte, markierte Barrieren,
  Schiebestrecken und ausgeschilderte Breiten- oder Höhenlimits werden
  vorsorglich ausgeschlossen. Bei Fußwegen ist eine explizite Radfreigabe
  erforderlich. Bei Wegen und Feldwegen wird ohne gegenteilige Kennzeichnung
  Befahrbarkeit angenommen. Eine Prüfung von Oberfläche, realer Durchfahrtbreite,
  Steigung und Wendekreis steht aus. Die Regeln können legale Verbindungen
  ausschließen und die Van-Reserve vergrößern.
- Unter 1.304 untersuchten Abbiegerelationen gelten 21 Ausnahmen für Fahrräder.
  1.265 Regeln betreffen einzelne Knoten. Bei 17 Verboten über Zwischenwege
  sperrt das Modell vorsorglich den letzten Abbieger auch für andere Zufahrten.
  Relation 19342246 enthält nur den Ausgangsweg 1413946839. Dieser Weg bleibt
  ausgeschlossen. Jede weitere unvollständige Regel löst einen Fehler aus.
- SUMO bekommt auch ein explizites Ende je Zufahrt ohne Folgeverbindung.
  Andernfalls erzeugte der erste Regionalimport 68 zusätzliche Abbieger.
  Der Export prüft Versatz, Knotenpositionen, Endpunkte, Längen,
  Radspurfreigaben und sämtliche erlaubten Fahrbeziehungen gegen die Eingaben.
  Bei widersprüchlichen Abbiegerechten je Zufahrt entstehen getrennte
  MATSim-Knoten und ausgehende Linkkopien. So kann der Router kein Verbot
  durch einen gemeinsamen Knoten umgehen.
- MATSim verwendet die größte in beiden Richtungen erreichbare Komponente.
  Link-IDs beginnen mit `cb_<OSM-Weg>_<von>_<nach>`, zusätzliche Zustände
  tragen `~<Nummer>`. Alle Links erlauben nur `cargobike`.
  Die Modellwerte 4,167 m/s, 375 Fahrzeuge pro Stunde und eine Spur je Richtung
  sind unkalibriert. Auf gemeinsam genutzten Straßen modellieren die getrennten
  Netze keine gegenseitige Behinderung mit Kfz. Für Kapazitätsstudien und
  Rückschlüsse auf Mischverkehr reicht dieser Stand nicht aus.

## Messung vom 24. Dezember 2026

| Schritt | Ergebnis | Dauer |
|---|---|---:|
| Regionalauszug | 177.102 OSM-Wege mit Highway-Tag | 113,87 s |
| Radprofil und SUMO 1.25.0 | 170.788 Knoten und 388.567 gerichtete Kanten | 214,78 s |
| MATSim-Export und Abdeckung | 153.752 Knoten und 362.864 gerichtete Links | 54,60 s |

Die Zeiten stammen aus Einzelläufen bei wechselnder Rechnerlast. Im finalen
SUMO-Netz stimmen alle 1.043.451 Fahrbeziehungen mit der Vorgabe überein.
Die Warnungen über mehrdeutige Wendemanöver, Sackgassen, sechs abweichende
Kreuzungsformen und die großen UTM-Koordinaten stehen in `netconvert.log`.
Die HAGRID-Links verwenden die Länge entlang der OSM-Linie und die ursprünglichen
Knotenkoordinaten. Eine mikroskopische SUMO-Verkehrssimulation wurde nicht geprüft.

26.152 gerichtete Kanten liegen außerhalb der nutzbaren Komponente. Die übrigen
362.415 Kanten ergeben zusammen mit 449 Kopien für getrennte Abbiegebeziehungen
die 362.864 MATSim-Links. Die Summe von 35.933,663 km zählt jede Fahrtrichtung
und lässt Kopien aus. Die Längenangabe beschreibt keine Radweglänge im baulichen Sinn.

Für jeden Knoten sind Hin- und Rückweg zum Knoten `cb_25529748` am Almstadtweg
nachgewiesen. Das [Prüfprotokoll](hannover-region.audit.json) enthält je Gemeinde
eine Beispielroute zum nächstgelegenen Netzknoten am inneren Repräsentativpunkt
der Gemeindefläche. Diese Stichproben belegen keine Erreichbarkeit jeder Adresse
oder eine realistische Tourreichweite.

## HAGRID und QSim

Der Netztest mit `--validate-only` hat den Radzugang
`cb_139151589_1524991337_25529748` und den Kfz-Zugang `1717174` im
regionalen Straßennetz gefunden. Der Testpunkt in Linden stammt aus dem
Versuch und ist kein bestätigter Betriebsstandort.

Der erste Zuschnitt mit 3 km Einsatzradius und 3 km Puffer ließ 147 der
61.138 Links außerhalb der größten beidseitig erreichbaren Komponente.
MATSim brach beim Aufbau des Routers ab. HAGRID erhält jetzt die Links im
Puffer und ergänzt fehlende Hin- und Rückwege durch eine Breitensuche ab
der erreichbaren Grenze im Quellnetz. Die Ergänzung verwendet nur reale
Radlinks. Mit den zusätzlichen 236 Links akzeptierte QSim alle 61.374 Links
und 26.773 Knoten. Das sind 83,1 % weniger Links als im regionalen MATSim-Netz.
Die Lastenradregeln prüfen weiterhin die tatsächliche Streckenlänge.

Der lokale Integrationsversuch verwendet den Dreipaketfall aus
`CargoBikeTourTest`, den Linden-Punkt, das regionale Radnetz, einen
synthetischen Kfz-Ring aus vier Links und den archivierten Radtyp mit
23 Plätzen und ungeprüften 7,5 m Fahrzeuglänge. Die Originaleingaben blieben
unverändert. Gemessen wurde die Java-Ausführung einschließlich Netzlesen,
Planung, XML und QSim bis einschließlich Iteration 26. Java 21,
`-Xmx6g -XX:ActiveProcessorCount=4 -XX:TieredStopAtLevel=1`, Seed 42,
zwei Routing-Threads und jsprit 1.8 mit höchstens acht Iterationen.

| Variante | Radlinks | Gesamt [s] | CPU [s] | Peak-Arbeitssatz [MiB] | Touren |
|---|---:|---:|---:|---:|---:|
| White Label und Rad, ganzes Netz | 362.864 | 92,154 | 127,00 | 4.392,2 | 5 |
| White Label und Rad, zugeschnitten | 61.374 | 44,984 | 49,61 | 1.790,9 | 5 |
| Rad ohne White Label, zugeschnitten | 61.374 | 49,589 | 53,34 | 1.904,2 | 5 |

Beim Vergleich der beiden kombinierten Fälle sank die gemessene Gesamtzeit
um 51,2 % und der Spitzenarbeitssatz um 59,2 %. Die ausgewählten Pläne aller
fünf Carrier waren in beiden Varianten nach jsprit und nach der letzten
QSim-Iteration jeweils XML-identisch. Auch Strecken, Scores und
Übergabezeiten stimmten überein. Alle drei Paket-IDs wurden in jedem
Verarbeitungsschritt abgeglichen. Der Zuschnitt lief zuerst. Es gab je
Variante einen abgeschlossenen Lauf bei nicht kontrollierter Hintergrundlast.
Die Werte gelten für diesen Testfall mit dem vollständigen Regionalnetz als
Eingabe. Eine Hochrechnung auf die regionale Nachfrage wäre unbegründet.

Bei Lastenrad allein und kombiniert mit White Label blieb jedes der drei
Pakete in den beiden Zwischenständen und im Endplan genau einmal enthalten.
Zwei Pakete reisten per Rad, eines per Van. In beiden Fällen gab es fünf
Touren einschließlich Versorgung und Zubringer. Der geplante Radstart war
08:30 Uhr. Nach der Neuplanung startete das Rad in der letzten QSim-Iteration
um 10:34:41 Uhr. Der letzte Zubringer war um 07:49:22 Uhr entladen,
15 Minuten Umschlag und die früheste Freigabe um 08:30 Uhr waren eingehalten.

Im kleinen Vergleichsnetz mit 24 Links war der Kundenlink
`cb_139151590_1356419043_25529741`. Im Regionalnetz endet er bereits am
OSM-Knoten `9223557905`. Der Unterschied von 437,959 m zu 420,486 m im
Routingplan folgt aus der Segmentierung desselben Weges. Er ist kein
Optimierungsgewinn von jsprit.

Die HAGRID-Suite nach der Korrektur bestand mit 524 Tests. Die Python-Suite
für Auswertung und Hannover bestand mit 156 Tests und 20 Untertests,
einschließlich eines echten SUMO-Imports mit gesperrtem Abbieger. Die
regionalen Paketmengen, die reale Flotte und der Betrieb aller Standorte
zusammen wurden hier nicht simuliert.
