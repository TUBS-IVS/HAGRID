# White Label und Lastenräder in Hannover

Die [Beispieldatei](../../docs/superpowers/plans/2026-12-23-hagrid-scenario.example.json) enthält vier Varianten für den 13. Mai 2025. Die Koordinaten und Flottenzahlen sind Versuchsparameter. Die Messungen und die Grenzen der Datengrundlage stehen im [gemeinsamen Plan](../../docs/superpowers/plans/2026-12-24-hagrid-jsprit18-logistics.md).

Für regionale Läufe mit dem SUMO-Radnetz die [aktuelle Konfiguration](logistics-concepts.json) und die [Anleitung](logistics-concepts.md) verwenden. Die ältere Vorlage oben benötigt den Fahrzeugtyp `ct_cep_bike`. Am Beispielstandort `mh_mitte` findet HAGRID im regionalen Netz innerhalb von 50 m keinen geeigneten Radlink. Vor einem eigenen Lauf einen erreichbaren Standort wählen.

## Einen Lauf vorbereiten

1. Die JSON-Datei kopieren und unter `run.activeVariants` die gewünschten Varianten in Ausführungsreihenfolge eintragen. Für einen ersten Versuch ohne Radnetz genügt `["baseline", "white_label"]`.
2. Datum und Gebiet setzen. `hannover_region` wählt alle 21 Gemeinden, `hannover_city` nur die Stadt. Dieselben Daten und denselben `run.comparisonSeed` für alle verglichenen Varianten verwenden. Der Seed bestimmt Gewichte und Zustellversuche. Für die Suche ist `routing.jsprit.seed` zuständig.
3. Für Radvarianten die Standortkoordinaten, Depotkennungen, Zeitfenster und Flotten mit den eigenen Eingabedaten abgleichen. Als Koordinatensystem gilt EPSG:25832. Der Betriebsstandort eines Zustellunternehmens wird über die bestehende Hubtabelle aufgelöst.
4. Eine mit Java 21 gebaute HAGRID-Version mit jsprit 1.8 verwenden. In der Repository-Wurzel prüft der folgende Windows-Aufruf die gewählte Datei vor dem Start. Das Skript erwartet das aktuelle Paket unter `hagrid/simulation/target/hagrid-1.0-SNAPSHOT.jar` sowie die Eingaben unter `hagrid/simulation/input/hannover`.

```powershell
$scenario = (Resolve-Path 'docs/superpowers/plans/2026-12-23-hagrid-scenario.example.json').Path
& .\runs\hannover\run_stepA_v2dev.bat --scenario $scenario --validate-only
```

Nach erfolgreicher Prüfung startet derselbe Befehl ohne `--validate-only` die Planung. Das generierte `run_hagrid_sim.bat` im Verzeichnis `hagrid/simulation` startet Step B. Der DEV-Starter hat eigene Speicher- und JVM-Vorgaben. Die gemessenen Varianten im Plan verwenden die dort genannten kleineren Limits. Ohne `--scenario` bleibt der bisherige Java-Start erhalten.

## Varianten wählen

| Variante | Bündelung | Aktive Ketten | Zustellung |
|---|---|---|---|
| `baseline` | aus | keine | Anbieter mit Vans |
| `white_label` | an | keine | Ausgewählte Anbieter teilen Vans und Versorgung |
| `cargo_bike` | aus | `bike_mitte` | Getrennte Betreiber, Rad und Van |
| `combined` | an | `bike_mitte` | Gemeinsamer Betreiber `wl`, Rad und Van |

`whiteLabel.providers` bestimmt die beteiligten Anbieter. Nur sie werden zusammengefasst. `transshipmentHubId` bestimmt den optionalen Umschlagpunkt. `costPerParcelEur` bepreist den White-Label-Umschlag. Der Mikrohub hat einen eigenen Satz `handlingCostPerParcelEur`. Beide Gebühren fallen für unterschiedliche Übergaben an. Bei 100 gepoolten Paketen und 30 Radpaketen ergeben 0,125 EUR und 0,10 EUR genau 15,50 EUR. Eine Zubringerlieferung zählt nicht erneut als Kundenpaket.

## Zugang und Flotte

- `sites` beschreibt physische Mikrohubs mit gemeinsamen Tagesplätzen, Öffnungszeiten und Umschlagdauer. Pro Modus ist entweder eine zulässige `linkId` oder ein maximaler Suchabstand `maxSnapDistanceM` zum Standort erforderlich.
- `chains.*.eligibility` filtert nach ursprünglichem Anbieter, Gemeinde, B2B/B2C, Stoppart und Einzelgewicht. `maxCustomerSnapM` begrenzt den Abstand vom Kunden zum nächsten Radlink. Ohne Angabe gelten 50 m. Eine abgeschnittene Karte darf keine entfernten Kunden auf den letzten erfassten Weg verschieben.
- `byOperator` definiert für jedes Unternehmen bzw. `wl` eine feste Quelle und je Stufe die Anzahl der Fahrzeuge. Weniger Prioritätspunkte gewinnen. Danach entscheiden die kürzere zulässige Rundfahrt und stabile Kennungen. Diese Regeln bestimmen die Paketzuteilung. jsprit 1.8 bestimmt die Touren.
- Ein Radplatz entspricht einem Paket. `maxParcelKg` gilt pro Paket. Ein [Radprofil](bike/profile.md) definiert zusätzlich die gesamte Nutzlast in kg pro Fahrt, Bedienzeiten und Kosten. Ohne Profil gilt weiterhin die Fahrzeugdefinition `ct_cep_bike` aus der XML-Datei.
- Der gerichtete Radweg muss hin und zurück jeweils `maxOneWayM` einhalten. Die vollständige Tour einschließlich Rückkehr muss in `maxTourM` und die Schicht passen. Ein Fahrzeug fährt höchstens eine Tour pro Welle. Die Radnetzdatei heißt standardmäßig `network/cargobike_network_zones_MH_V3_clean.xml.gz`. Eine explizite JVM-Eigenschaft `-Dhagrid.network.cargobike=...` kann eine extern vorbereitete Datei auswählen.
- Die Links müssen `cargobike` erlauben. Gleichnamige Knoten und Kanten müssen räumlich und topologisch kompatibel sein. Der [geprüfte OSM-Ausschnitt](bike/README.md) umfasst den Almstadtweg. Für eine regionale Studie ist ein entsprechend geprüftes Netz über die gewählten Einzugsgebiete zuzüglich Puffer erforderlich.
- Der Eingang am Vorabend wird mit Tagesversatz −1 verrechnet. Die angegebene Morgenfreigabe gilt erst, wenn die letzte Entladung und der anschließende Umschlag beendet sind. Tatsächliche Verletzungen in QSim führen zum Abbruch. Eine fachlich nicht vollständig lösbare Radgruppe kehrt vor Erzeugung der Versorgung einmal in die Van-Zustellung zurück. Ein technischer Fehler bricht den Lauf ab.

## Dasselbe Netz in beiden Stufen verwenden

Das [Regionalnetz Hannover mit SUMO 1.25.0](bike/hannover-region.md) liefert die Datei
`hannover-cargobike.xml.gz` für `-Dhagrid.network.cargobike`. Nach dem Zuschnitt
verbindet HAGRID abgeschnittene Randstücke und getrennte Bediengebiete über
vorhandene gerichtete Radlinks. Die Verbindung muss für Hin- und Rückwege möglich
sein. Fehlt sie schon in der Netzquelle, stoppt die Vorbereitung vor dem Schreiben.
Diese Verbindungen erweitern die Einsatzgrenzen der Räder nicht.

Bei `network.reductionEnabled=true` schneidet HAGRID das bereitgestellte Radnetz für alle aktiven Standorte zusammen zu. Der Radius je Standort ist `maxOneWayM` plus `bikeBufferKm` in Metern. Mindestens zwei Kundensuchabstände bleiben als Rand erhalten. Auch außerhalb werden Kanten behalten, wenn sie zu einer gerichteten Rundfahrt innerhalb von `maxTourM` gehören können. Der Puffer vergrößert die zulässige Einsatzreichweite nicht. Ohne Reduktion bleiben alle zugelassenen Radlinks erhalten.

Step A schreibt das verwendete Radnetz als `*_cargobike_network.xml.gz` in den Netzordner der Variante. Step B liest zuerst diese Datei. Die Quelldatei bleibt unverändert. Ein fehlender Abschnitt in der Quelle lässt sich durch den Puffer nicht ergänzen. Deshalb die Radnetzabdeckung vor der fachlichen Auswertung prüfen. Ein zu kleiner Ausschnitt kann Pakete zur Van-Reserve verschieben.

## Reproduzierbar vergleichen

Ein optionaler Abschnitt auf der obersten JSON-Ebene steuert die gemeinsame Suche.

```json
{
  "routing": {
    "threads": 6,
    "jsprit": { "iterations": 8, "seed": 42 }
  }
}
```

Explizite Iterationen unter `run.planning` oder `run.simulation` gehen vor. JVM-Werte `hagrid.routing.threads` und `hagrid.jsprit.seed` überschreiben die jeweiligen Dateiangaben. Die zwei MATSim-Iterationen im Beispiel sind für den Funktionscheck gedacht. Die reguläre jsprit-Neuplanung setzt frühestens ab Iteration 25 ein. Für einen Vergleich mit Neuplanung z. B. 100 MATSim-Iterationen einstellen und die tatsächlich neu geplanten Carrier prüfen. Der Workerwert ist eine Obergrenze. Step B begrenzt zusätzlich die Anzahl der Carrier pro Neuplanungsrunde.

Die Ausgaben je Variantenkennung unter `hagrid-output` enthalten die aufgelöste Konfiguration in `scenario.json`. Geänderte Eingaben benötigen eine neue Variantenkennung oder ein anderes Ausgabeverzeichnis. Bei Radbetrieb dokumentiert `summary/microhub-allocation.json` die Zuteilung und die Gründe für die Van-Reserve. `microhub-timing.json` im Simulationslauf beschreibt die letzte geprüfte Iteration. Nur vollständige Läufe mit gültiger Zeitkette vergleichen.

Für unveränderte Konzepte vergleicht `python runs/hannover/compare_networks.py <Lauf-A> <Lauf-B>` die ausgewählten Pläne eines konventionellen Regionalfalls. Für geänderte Konzepte sind andere Touren beabsichtigt. Dann Paketidentität, Fahrzeugart, vollständige Versorgung, reale Fahrleistung, Abfahrten, Pünktlichkeit, Umschlag und Betriebskosten pro Stufe vergleichen.

Neue Zielarten wie Packstationen und weitere Transportstufen wie eine Cargo-Tram erfordern eigene Regeln und Prüfungen. Nicht unterstützte Stufentypen werden abgewiesen. Die automatische Optimierung von Standort- und Konzeptkombinationen ist ein späterer Arbeitsschritt.
