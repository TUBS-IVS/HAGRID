# Radnetze für HAGRID

Für die Region Hannover mit allen 21 Gemeinden und 3 km Puffer gilt
die [Anleitung zum Regionalnetz mit SUMO 1.25.0](hannover-region.md).

## Geprüfter Radnetzausschnitt am Almstadtweg

`almstadtweg.py` erzeugt ein kleines MATSim-Netz für einen Integrationstest in
Hannover-Linden. Die 13 Knoten verbinden drei Äste entlang des Almstadtwegs,
des August-Baumgarte-Gangs und des Radwegs nach Südosten. Das Ergebnis ist ein
Baum mit 12 Abschnitten in je zwei Richtungen. Es gibt keine Ausweichroute.

Die Quelle ist der regionale Auszug `niedersachsen-260101.osm.pbf`, Stand
2026-01-01 21:21:30 UTC, © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright),
ODbL 1.0. Der Stand weicht vom Nachfragetag 13.05.2025 ab. Die Prüfung gilt für
diese Momentaufnahme und diese vier Wege. Das Verfahren prüft weder reale
Standorte noch die Befahrbarkeit für ein bestimmtes Lastenrad vor Ort.
HAGRID kann ein vorhandenes Radnetz für aktive Standorte mit 3 km Puffer
[zuschneiden](../cargobike-microhubs.md).

## Ausführung

Getestet mit Python 3.13, osmium 4.4.0, pyproj 3.7.2, Java 21,
MATSim 2025.0 und Eclipse SUMO 1.25.0 unter Windows. Die beiden Typdateien
müssen zur geprüften SUMO-Installation gehören. Das Skript benötigt keine
Netzverbindung. `$inputDir` enthält den eingefrorenen Mitte-Auszug
`mitte.osm` und das Ergebnis des direkten MATSim-Imports `mitte-direct.xml`.
Die Variablen `$source`, `$sumoHome` und `$out` bezeichnen die Niedersachsen-PBF,
den Ordner mit `bin/netconvert.exe` und einen neuen Ausgabeordner.

```powershell
$bike = 'runs/hannover/bike'
python -B -m unittest discover -s $bike
python -B "$bike/almstadtweg.py" --source $source --input-dir $inputDir `
  --sumo-home $sumoHome --output-dir $out
python -B "$bike/check_corridor.py" $inputDir "$out/mitte.net.xml"
```

Der Export schreibt `almstadtweg.xml` zuletzt. Das Verzeichnis enthält auch
`netconvert.log`, `mitte.net.xml` und `audit.json`. Letztere ordnet jeder
Link-ID den OSM-Weg, die gerichtete SUMO-Kante und den direkten MATSim-Link
mit ihren drei Längen in Metern zu. Sie protokolliert die SHA-256-Prüfsummen,
den Datenstand und die Anzahl der geprüften Abbiegebeschränkungen. Bei
Abweichungen das Protokoll prüfen und für den nächsten Start ein neues
Ausgabeverzeichnis verwenden.

## Eingaben wiederherstellen

Für den vorhandenen Versuch waren der erste Knoten jedes Wegs in
9,71–9,76° Ost und 52,36–52,39° Nord und das Attribut `highway` maßgeblich.
Alle Knoten der 8.026 so gewählten Wege blieben erhalten. Die ursprüngliche
Extraktion lässt sich im leeren Eingabeordner mit folgendem Python-Code
wiederholen. `source` ist der Pfad zur Niedersachsen-PBF. Das Skript prüft
die ursprüngliche XML-Datei bytegenau einschließlich des libosmium-Headers
(2.23.1). Eine andere Serialisierung erfordert einen Vergleich der Daten.

```python
import osmium as osm

ways = (osm.FileProcessor(source, osm.osm.NODE | osm.osm.WAY)
        .with_locations("sparse_mem_array")
        .with_filter(osm.filter.EntityFilter(osm.osm.WAY))
        .with_filter(osm.filter.KeyFilter("highway")))
with osm.BackReferenceWriter("mitte.osm", ref_src=source) as writer:
    for way in ways:
        if way.nodes:
            n = way.nodes[0]
            if n.location.valid() and 9.71 < n.lon < 9.76 and 52.36 < n.lat < 52.39:
                writer.add_way(way)
with osm.SimpleWriter("mitte.osm.pbf") as writer:
    for item in osm.FileProcessor("mitte.osm"):
        writer.add(item)
```

Den direkten Import im Eingabeordner mit Java 21 und dem HAGRID-Klassenpfad
einschließlich `org.matsim.contrib:osm:2025.0` ausführen, etwa in JShell.
Zusätzliche Diagnoseattribute des ursprünglichen Versuchs sind optional.

```java
import java.nio.file.Path;
import org.matsim.api.core.v01.network.NetworkWriter;
import org.matsim.contrib.osm.networkReader.OsmBicycleReader;
import org.matsim.core.utils.geometry.transformations.TransformationFactory;

var transform = TransformationFactory.getCoordinateTransformation("EPSG:4326", "EPSG:25832");
var reader = new OsmBicycleReader.Builder().setCoordinateTransformation(transform).build();
var network = reader.read(Path.of("mitte.osm.pbf"));
new NetworkWriter(network).write("mitte-direct.xml");
```

## Prüfumfang und Modellannahmen

- Nur die vollständigen OSM-Wege 139151589, 26577065 und 39991999
  (`cycleway`) sowie 139151590 (`path`, `bicycle=designated`, gemeinsam
  mit Fußverkehr) sind vorgesehen. Die eingetragenen Gesamtbreiten betragen
  2 bzw. 3 m. Sie belegen keine nutzbare Breite je Richtung. Straßen mit
  gemeinsamem Kfz-Verkehr und unklare Zufahrten bleiben ausgeschlossen.
- Die Freigabe erfordert beide Richtungen. Private Wege, Treppen, Schieben,
  Zugangsbeschränkungen, unklare Einbahnregeln, bedingte Freigaben,
  Breitenbeschränkungen und markierte Hindernisse verhindern den Export.
  Die ausgewählten OSM-Knoten inklusive Zwischenpunkten tragen keine Tags.
  Jede Änderung daran verlangt erneute Prüfung.
- Der kleine Auszug enthält keine Relationen. Deshalb prüft der Import alle
  Restriktionsrelationen der Original-PBF einschließlich betroffener Wege
  und Zwischenknoten. Schon eine Berührung stoppt den Export.
- SUMO läuft ohne geschätzte Radwege oder interne Links. Jede gerichtete
  Kante benötigt eine eindeutige Radspur. Alle 48 im MATSim-Teilnetz
  möglichen Spurverbindungen einschließlich Wenden müssen existieren.
  Das ist kein physischer Nachweis eines Wendekreises.
- MATSim liefert die Koordinaten in EPSG:25832 und die Länge entlang der
  OSM-Geometrie. Die Prüfung projiziert die OSM-Punkte unabhängig und
  vergleicht auch die SUMO-Knoten in UTM 32N mit Nullversatz. Toleranzen
  betragen 5 cm für Knoten und direkte Längen sowie 10 cm für SUMO-Längen.
- `cb_<Weg>_<von>_<nach>` und `cb_<Knoten>` sind reservierte IDs.
  Vor dem Zusammenführen mit einem anderen Netz sind Kollisionen zu prüfen.
  Alle Links erlauben ausschließlich `cargobike`. Die Obergrenze 4,167 m/s
  stammt aus dem Versuchsfahrzeug. Die Kapazitäten stammen aus dem direkten
  Import. Diese Werte und die eine Modellspur pro Richtung sind unkalibriert.
  Der Versuch gibt keine zusätzliche Kapazität für Kfz-Fahrbahnen frei.

Als Prüffahrt dienen die Knoten `cb_1029492805` und `cb_25529741`.
Hin- und Rückweg messen jeweils 626,19 m. Am Verzweigungspunkt
`cb_25529748` (548509,837 m Ost, 5803113,057 m Nord) führt der dritte Ast
zum Knoten `cb_1524991411`. Die Tests prüfen auch den Abbruch bei fehlender
Rückspur, fehlender Verbindung, Netzversatz und einem Poller im Streckenverlauf.
