# hagrid/simulation/input — Eingabedaten (nicht versioniert)

Diese Datei ist getrackt und dient dem Java-Code als Root-Marker (`HagridPaths`);
die Unterordner sind git-ignoriert und werden lokal befüllt (getrackt sind nur die `.gitkeep`-Platzhalter).

| Ordner | Studie | Herkunft |
|---|---|---|
| `common/emissions/` | derzeit ungenutzt (frueher KPI-Emissionen der Lausitz-Studie) | EMEP/EEA-Faktoren, siehe `SOURCES.md` dort |
| `hannover/{config,demand,geodata,hubs,network,vehicles}/` | Hannover | Paketnachfrage 2025-05-13, Region-Hannover-Shapes, KEP-Hubs, MATSim-Netz; den Aufbau beschreibt die Ordnerliste in dieser Tabelle |

Migration von einem Checkout vor dem 2026-09-17: `tools/migrate-input-layout.ps1`
(danach `mvn -q clean install`). Ein leerer Baum wird nicht per Skript erzeugt: die
Ordner entstehen beim Migrieren bzw. beim Ablegen der Daten aus den Quellen oben.
Das frühere `tools/setup_hagrid_io.bat` beschrieb ein Layout, das es nicht mehr gibt, und ist
seit 2026-09-28 gelöscht.
