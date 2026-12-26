# Lastenräder und Mikrohubs in HAGRID

## Modell und Ziel

Standorte, Flotte, Bediengebiete und Kosten werden zusammen mit den White-Label-Regeln
in der Szenariodatei festgelegt. Eine Variante aktiviert eine oder mehrere Ketten.
Die eigene Quelle je Betreiber und Standort, Vorabendversorgung, B2B/B2C, feste
Übergabereihenfolge und jsprit 1.8 bleiben erhalten. Alle Varianten eines Vergleichs
verwenden dieselben ursprünglichen Paket-IDs. Erst nach der Zuteilung optimiert
jsprit die Touren. Bei fehlender Eignung bleibt eine begründete Van-Reserve.

Ein Standort verweist optional auf ein gemeinsames Hubprofil. Standortdaten können
einzelne Werte ersetzen. Die Radstufe wählt das Fahrzeugprofil. Das erzeugt einen
eigenständigen MATSim-Typ mit Kosten, Länge, Geschwindigkeit und Paketkapazität.
Damit braucht eine profilierte Variante keinen archivierten XML-Radtyp. Alte
Dateien ohne Profile verwenden weiterhin die bestehenden Fahrzeugdaten.

## Fachliche Referenzen und Übertragbarkeit

| Größe | Ansatz für den Vergleich | Herkunft und Grenze |
|---|---|---|
| Paketplätze pro Ladung | 40, alternativ 60 | [Innsbruck, Tabelle A3](https://www.mdpi.com/2071-1050/13/24/13974) und [Ritzer et al. 2023, S. 3658](https://elib.dlr.de/200520/1/Ritzer2023%20-%20Traffic%20Impact%20on%20Last%20Mile%20Parcel%20Delivery%20with%20Cargo%20Bikes.pdf#page=3). Zwei verschiedene Simulationsannahmen. |
| Höchstgeschwindigkeit | 25 km/h | Beide Studien. In Innsbruck beträgt der angenommene Mittelwert 18 km/h. Im bestehenden regionalen Radnetz begrenzen die Links die freie Fahrt auf rund 15 km/h. |
| Fahrzeuglänge | 2,70 m | [Radkutsche Musketier, technische Daten](https://www.radkutsche.de/musketier/). Beispiel eines Gewerberads. Die Gesamtmasse von 300 kg enthält Rad und Fahrer. |
| Nutzlast pro Fahrt | 100 kg | Konservativer Modellwert innerhalb der in Innsbruck zusammengetragenen 50 bis 250 kg. Die [Nürnberger Untersuchung](https://www.c-na.de/pedelistics/wp-content/uploads/sites/15/2021/03/Abschlussbericht_Mikro-Depot-Konzept_Nuernberg_compressed.pdf) nennt unterschiedliche Nutzlasten je Bauform. Die Kombination mit 40 oder 60 Plätzen ist eine Annahme. |
| Kundenbedienung | 120 s pro Stopp oder 60 s plus 60 s je Paket | Innsbruck bzw. Ritzer et al. Die Pauschale fällt nur einmal je bedientem Stopp an. |
| Radkosten | 15 €/Tag, 20 €/h, 0,04 €/km | [Fallstudie Innsbruck, Anhang](https://www.mdpi.com/2071-1050/13/24/13974). Historische Kostensätze der Studie. Für Hannover nach Preisstand und Personaleinsatz aktualisieren. |
| Umschlag und Nachladen | 20 min initial, 10 min beim Nachladen | Innsbrucker Ansatz für ein vorsortiertes Depot. Ladezeit und Wartezeit nicht doppelt ansetzen. |
| Entladung am Hub | 5 s je Paket | Ritzer et al. modellieren Be- bzw. Entladen je Paket. Die Verwendung für den Zubringer ist eine HAGRID-Szenarioannahme. |
| Einsatzgebiet | 3.000 m gerichteter Weg pro Richtung als Ausgangswert | [Nürnberg](https://www.c-na.de/pedelistics/wp-content/uploads/sites/15/2021/03/Abschlussbericht_Mikro-Depot-Konzept_Nuernberg_compressed.pdf) betrachtet unter anderem Luftlinienradien von 1,29 und 2,03 km. Netzdistanz und Luftlinie sind nicht austauschbar. Der 3-km-Netzpuffer ist davon unabhängig. |

Bei fehlenden lokalen Betriebsdaten bleiben Tageskapazität, Miete, Umschlagpreis,
Fuhrparkgröße, Schichtzeiten und Tourlängen ausdrücklich Szenarioannahmen.
Ein Tagesdurchsatz hängt auch von Personal und Lagerfläche ab. Die Anzahl
der Paketplätze je Fahrt legt ihn nicht allein fest. Der Nürnberger Bericht
schildert ein Beispiel mit drei Nachladungen und 83 Aufträgen. Daraus folgt
keine allgemeine Anzahl von Fahrten für Hannover.

## Einen Vergleich aufsetzen

[Hannover-Beispiel](hannover-profiles.json) kopieren, Standorte und Betreiber prüfen,
dann die Datei wie in der [Startanleitung](../cargobike-microhubs.md) zunächst mit
`--validate-only` laden. Die Koordinaten in EPSG:25832 sind Testpunkte, keine
nachgewiesen verfügbaren Flächen. Das Beispiel prüft vier Varianten für dieselbe
Nachfrage am 13. Mai 2025 mit Seed 42. Das Gebiet umfasst die Region Hannover,
die Radeignung ist auf die Stadt Hannover beschränkt.

| Eintrag in `run.activeVariants` | Änderung gegenüber `wl_linden_40` |
| --- | --- |
| `wl_linden_40` | Referenz mit zwei Rädern und je 40 Plätzen in Linden |
| `wl_linden_60` | 60 Plätze je Rad, Nutzlast und Bedienzeit bleiben gleich |
| `wl_linden_wellen` | Dieselben zwei Räder in zwei festen Zeitfenstern mit eigenem Zubringer je Welle |
| `wl_zwei_hubs` | Zweiter Standort mit eigener Flotte und eigener Tageskapazität |

Die zweite Standortvariante misst den gemeinsamen Effekt von Standort und
Zusatzkapazität. Für einen reinen Standortvergleich eine Kopie der ersten Variante
mit nur der Kette `mitte40` anlegen. `variants.*.whiteLabel` schaltet die Bündelung.
Die Anbieter in `whiteLabel.providers` und in der Eignungsregel einer Kette
sind getrennte Entscheidungen. Im Beispiel wird Amazon gebündelt und bleibt
auf dem Van. `lastenrad` ist die optionale Variante mit getrennten Betreibern.

1. `hubProfiles` enthält die gemeinsamen Betriebszeiten, Paketgrenzen und Kosten.
   Ein Standort in `sites` kann jeden dieser Werte einzeln überschreiben.
   Jeder Hub braucht einen Zugang zum Straßen- und zum Radnetz. Bei expliziten
   Link-IDs müssen beide zum jeweils gewählten Netz passen.
2. `bikeProfiles` beschreibt je Rad Plätze, gesamte Paketmasse, Länge, Höchsttempo,
   Bedienzeiten sowie Tages-, Stunden- und Kilometerkosten. Für das alternative
   Bedienmodell aus Hamburg beide Zeitfelder auf 60 Sekunden setzen.
3. `chains` legt Quelle und Fahrzeugzahlen je Betreiber, Zubringer, Radprofil
   und Zustellgebiet fest. Zuerst gilt die kleinere Prioritätszahl, bei Gleichstand
   der kürzere geeignete Netzweg. Die Zuteilung prüft Paketplätze und Gewichte je
   Rad vorab in fester Reihenfolge. jsprit bestimmt anschließend die Touren.
   Der Vorabtest garantiert keine optimale Packung. Reicht eine Tour zeitlich
   oder räumlich doch nicht, gilt die normale strikte Prüfung der Planung.
4. Eine zweite Welle braucht denselben Hub, dieselbe Quelle, dieselbe Anzahl Räder
   desselben Profils und einen gesetzten Wert für `reloadSeconds`. Zwischen
   geplanter Rückkehr und neuer Freigabe müssen mindestens so viele Sekunden liegen.
   Jede Welle hat eigene Fahrzeug-IDs und eine eigene Versorgung. Die Entladung
   plus `handlingSeconds` muss vor der Freigabe abgeschlossen sein. Nachladen und
   Vorbereitung der nächsten Lieferung können parallel stattfinden. Eine dynamische
   Wiederverwendung früh zurückkehrender Räder ist nicht modelliert.

## MATSim Bicycle auf dem SUMO-Radnetz

SUMO 1.25 bestimmt die befahrbaren Verbindungen. `classify_links.py` fügt
OSM-Merkmale und auf Wunsch eine Höhe je Knoten hinzu. Es prüft die Prüfsummen
des Exports und des zugehörigen OSM-Auszugs. Es liest das bestehende MATSim-XML
und erhält die gerichteten Verbindungen und die von SUMO abgeleiteten
Abbiegebeziehungen. Alle zusätzlichen Dateien erhalten einen neuen Namen.

### Netz mit Höhen erzeugen

Die [Netzanleitung](region-hannover.md) beschreibt die Erzeugung von
`highways.osm.pbf`, `audit.json` und dem Radnetz. Für das Höhenraster ist
zusätzlich Rasterio erforderlich (getestet mit 1.4.3). Ein lokales, einbandiges
GeoTIFF in EPSG:25832 muss jeden Knoten einschließlich Puffer abdecken.
Die Höhen müssen nach Skalierung und Offset in Metern vorliegen. Raster ohne
Einheitenangabe werden als Meter gelesen. Die Interpolation zwischen den
Zellmittelpunkten ist bilinear. Am äußeren halben Pixel gilt der Wert am Rand.
Lücken, ungültige Werte oder falsche Projektionen brechen den Import ab.

```powershell
$out = '.superpowers/hannover-bike-125'
python -B runs/hannover/bike/classify_links.py --highways "$out/highways.osm.pbf" --network "$out/hagrid/hannover-cargobike.xml.gz" --elevation "D:/data/hoehen.tif" --output "$out/hannover-bicycle.xml.gz"
```

Ohne `--elevation` wird nur klassifiziert. HAGRID akzeptiert diesen Fall bei
`requireElevation: false`. Vorhandene Z-Koordinaten werden auch dann berücksichtigt.
Ein Wechsel zwischen Knoten mit und ohne Höhen auf demselben Link ist unzulässig.

### Szenario aktivieren

In einer Kopie der [Profildatei](hannover-profiles.json) den Abschnitt
`network` wie folgt setzen. Einen neuen Laufnamen oder ein neues
Ausgabeverzeichnis wählen. Die Datei enthält alle übrigen Einstellungen für
White Label, Quellen und Radflotten.

```json
{
  "network": {
    "reductionEnabled": true,
    "roadBufferKm": 10,
    "bikeBufferKm": 3,
    "preserveSupplyConnections": true,
    "reuseReducedNetwork": true,
    "bicycle": {
      "referenceSpeedKmh": 15,
      "requireElevation": true
    }
  }
}
```

Beim [Start von Step A](../cargobike-microhubs.md) die JVM-Option
`-Dhagrid.network.cargobike=<absoluter Pfad zu hannover-bicycle.xml.gz>`
angeben und mit `--validate-only` beginnen. Das unveränderte Ausgangsnetz
ohne Klassifikation führt im Bicycle-Modus zu einem Eingabefehler.
Step B verwendet die vorbereitete Datei im Netzwerkordner des Laufs.
Bei fehlender Datei gibt es für konfigurierte Geschwindigkeitsmodelle einen
Fehler, damit keine unkorrigierten Fahrzeiten in die Simulation gelangen.

### Wirkung und Grenzen

- Die [Fahrzeitfunktion](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/BicycleTravelTime.java)
  und der [Geschwindigkeitsrechner](https://github.com/matsim-org/matsim-libs/blob/2025.0/contribs/bicycle/src/main/java/org/matsim/contrib/bicycle/BicycleLinkSpeedCalculatorDefaultImpl.java#L46-L91)
  von MATSim Bicycle 2025.0 laufen nach dem Netzzuschnitt. Das Ergebnis in m/s
  wird im Netz gespeichert. Es gilt für die Reichweitenprüfung, die
  Transportkosten von jsprit und die zulässige freie Fahrt in QSim.
  Die tatsächlichen Zeiten in QSim können durch Warteschlangen, Zeitschritte und
  die Abwicklung am Stopp abweichen. Bei der Neuplanung bleiben längere beobachtete
  Zeiten wirksam.
- Das Referenztempo ist die gemeinsame Annahme für das Netz. Die ursprüngliche
  Linkgeschwindigkeit und das Fahrzeugmaximum sind zusätzliche Obergrenzen.
  Bei neutralem Belag, 5 % Anstieg und 15 km/h Referenztempo ergeben sich
  11,25 km/h bergauf und 15 km/h bergab. Das Modell berücksichtigt keine
  Gewichtsänderung während einer Tour. Ein langsames Fahrzeug begrenzt das Tempo
  nach der Berechnung. Es erhält keine eigene Steigungskurve.
- `bikeClass` liefert Wegart und Belag. Fehlende Beläge sind neutral, der
  OSM-Wert zur Steigung bleibt zur Kontrolle erhalten. Im Bicycle-Modus zählen
  die Z-Koordinaten. Auf `cycleway` setzt der Contrib 2025.0 den Belagsfaktor auf
  eins. Das Netz kann auch native `type`- und `surface`-Attribute statt `bikeClass`
  und einen positiven `bicycleInfrastructureSpeedFactor` enthalten.
- Das Personenverkehrs-Scoring und eine zweite Anwendung des Bicycle-Modells
  in QSim bleiben ausgeschaltet. Fahrzeiten im Gelände sind Modellannahmen.
  Besonders bei Brücken, Tunneln und kurzen Rampen sollte die Fahrbahnhöhe
  unabhängig geprüft werden.

## Manuelle Geschwindigkeiten für bestehende Szenarien

`network.bikeSpeedKmh` und `network.bicycle` schließen sich aus.
Ohne beide Einstellungen bleibt die freie Geschwindigkeit des Eingabenetzes erhalten.
Optional das unveränderte [SUMO-1.25-Netz](region-hannover.md) mit seinem
`audit.json` und genau dem ursprünglichen OSM-Ausschnitt ergänzen. Das Skript
prüft beide Prüfsummen und erzeugt eine neue Datei mit unveränderten Link-IDs.

```powershell
python runs/hannover/bike/classify_links.py --highways highways.osm.pbf --network hagrid/hannover-cargobike.xml.gz --output hannover-classified.xml.gz
```

Die neue Datei über `-Dhagrid.network.cargobike=<absoluter Pfad>` übergeben.
Die folgende optionale Ergänzung in `network` zeigt frei gewählte Beispielwerte in km/h.

```json
"bikeSpeedKmh": { "highway:cycleway": 18, "surface:gravel": 12, "incline:up": 9 }
```

Die Wegart bestimmt das Ausgangstempo. Belag und Neigung können es begrenzen.
Die Fahrzeughöchstgeschwindigkeit gilt weiter. Die Neigung stammt aus dem
richtungsabhängigen OSM-Tag `incline`. Manuelle Regeln ignorieren Höhen. Fehlende Werte
bleiben `unknown`, Steigung und Gefälle werden auf dem Rückweg vertauscht.
Die Regeln gelten für das gemeinsame Netz aller Varianten. Für einen Vergleich
zweier Netzannahmen getrennte Ausgabeverzeichnisse verwenden.

## Varianten auswerten

Nach Abschluss der Simulation je Variante den Zuteilungsbericht und das zugehörige
QSim-Verzeichnis mit `output_carriers.xml.gz` und `microhub-timing.json` angeben.

```powershell
python runs/hannover/bike/compare_hubs.py --case Linden40 A/summary/microhub-allocation.json A/qsim --case Linden60 B/summary/microhub-allocation.json B/qsim --output vergleich.csv
```

Die Auswertung vergleicht Radvarianten mit derselben Paketliste, Anbieter, Segment
und Masse. Datum, Ziele, Fahrzeitannahmen und Seed ebenfalls konstant halten.
Sie prüft die ausgewählten Pläne und die bestätigten Übergaben je Quelle,
Standort, Betreiber, Welle und Segment. `van` zählt alle Van-Pakete, `reserve`
nur den dokumentierten Rückfall. `capacity` zählt Tagesplätze aller Hubs,
`fleet` die verfügbaren Räder. `tours` umfasst auch die Versorgung.
`bikeKm`, `vanKm` und `supplyKm` trennen die Fahrstrecken nach Funktion.
`travelHours` summiert die Fahrzeit ohne Bedienung. Nicht zugestellte Pakete
oder abweichende Zuordnungen zu einzelnen Wellen verhindern eine Rangfolge.

`costEur` enthält Betriebskosten der ausgewählten Pläne einschließlich
Mikrohub-Umschlag, White-Label-Umschlag und zusätzliche Standortfixkosten.
Bei profilierten Rädern ersetzt die Tagesmiete aller reservierten Räder je
Standort und Betreiber die je Fahrt erfassten Fahrzeugfixkosten. Unbeschäftigte
Personalstunden und die Immobilienkosten bei `fixedEurPerDay = 0` sind
nicht eingepreist. In der CSV stehen einzelne Kostenanteile zur Kontrolle.
`pareto=True` kennzeichnet Varianten, die keine andere geprüfte Variante
bei Kosten, Van-Paketen und Reserve gleichzeitig erreicht und in mindestens
einer dieser Größen übertrifft. Die Standortauswahl beschränkt sich auf die
angegebenen Kandidaten.

## Abnahme

Ein neuer Profilfall muss mit der normalen Flottendatei ohne historischen Radtyp
validierbar sein. Paketplätze und Nutzlast müssen zugleich eingehalten werden,
auch nach Zusammenfassung, XML und Neuplanung. Ein Standortlimit gilt gemeinsam
für seine Betreiber. Der Vergleich weist Kapazität, Reserve, Kosten und bediente
Menge aus und kennzeichnet fehlende Daten ausdrücklich. Vergleichsläufe
mit unterschiedlicher Nachfrage dürfen keine gemeinsame Rangfolge erhalten.
