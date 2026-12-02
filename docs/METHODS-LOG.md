# HAGRID Methods-Log — Entscheidungen, Limitations, zurückgezogene Befunde

> Split 2026-12-02: missing entry numbers are Lausitz entries. They continue in TUBS-IVS/LUPIN; the complete log is at tag lausitz-split.

Sammlung der **methodischen Substanz** quer über die HAGRID-/Lausitz-Arbeit: was entschieden
wurde und warum, welche Kennzahlen wie belastbar sind, was sich als nicht haltbar erwiesen hat,
und was bewusst außerhalb des Scopes liegt.

**Konsument ist das Paper** (Methods · Limitations · Discussion), nicht die Tagesplanung.
Deshalb gliedert dieses Dokument nach Zweck, nicht nach Szenario oder Datum — der
jsprit-Rauschboden betrifft 1c, 1d *und* das Emissions-Paper.

**Abgrenzung zu den Nachbardokumenten:**

| Dokument | Inhalt | Lebenszyklus |
|---|---|---|
| [BACKLOG.md](BACKLOG.md) | was noch **zu tun** ist | stirbt beim Erledigen |
| **METHODS-LOG.md** (hier) | was wir **wissen/entschieden** haben und was davon nicht trägt | wird nie gelöscht, nur annotiert |
| [BACKLOG-DONE.md](BACKLOG-DONE.md) | was **erledigt** wurde, mit Nachweis/Commit | Archiv |

Erledigtes, das ändert *wie eine Zahl zu lesen ist*, steht in **beiden**: Nachweis in
BACKLOG-DONE, Konsequenz für die Zahl hier.

BACKLOG, BACKLOG-DONE und PAPER-RUNS sind seit 2026-11-03 lokale Arbeitsdateien (nicht
versioniert, ebenso `tools/jsprit-cache-proof.{ps1,sh}`). Verweise von hier dorthin lösen nur in
einem Arbeits-Checkout auf, nicht im öffentlichen Repo.

**Status-Marken:** `trägt` = gemessen/belegt und über dem Rauschen · `vorläufig` = gesetzt, aber
noch nicht belegt · `zurückgezogen` = war ein Befund, ist keiner mehr · `offen` = Entscheidung
steht aus.

**Pflege:** wird im Arbeits-Workflow mitgepflegt. Jeder Eintrag trägt Datum, Status und — wo es
einen gibt — den Reproduktionspfad. _Zuletzt aktualisiert: 2026-11-24._

---

## 1 · Methodische Entscheidungen

### 1.3 Nachfragemodell (PANDA → HAGRID)

- **Wohnfläche kommt aus dem Zensus-2022-Gebäudebestand × Leerstandskorrektur, nicht aus OSM**
  — `trägt` · 2026-07-27 (B8)
  Entschieden per **blindem Bake-off** von fünf Kandidaten gegen zwei **vorab** festgelegte Gates
  (blinder Hannover-CV darf nicht schlechter werden UND Anker muss näher an BIEK). Der Gewinner
  (`PANDA/zensus_wohnflaeche.py`) nimmt **beide** Achsen: blinder wMAPE **9,8 %** (OSM: 10,1 %)
  *und* Ankerabstand **+0,9 %** (OSM: +22,2 %). Robust über neun Kombinationen der
  Klassenkonstanten (Anker +3,6…+4,8 %).
  Neue Parameter: `w_efh` 0,20 → **1,28** · `w_mfh` 0,12 → **0,99** · `rate_einwohner`
  0,051 → **0,018** (Zensus zählt Netto-Wohnfläche, OSM zählte Brutto-GF mit Nebengebäuden).
  Diagnostisch wichtig: nur den *Split* zu ersetzen (Kandidat C2) brachte fast nichts (+20,7 %) —
  der Fehler saß in der **Fläche selbst**. Details: `PANDA/docs/transferability.md` → B8.

- **Nachfrage-Band = ±10 % erklärte Sensitivität, kein Konfidenzintervall** — `trägt` · 2026-07-28
  Drei Arme um ein extern verankertes Zentralniveau. Die ±10 % decken BIEKs eigene Ungenauigkeit +
  den Bootstrap-KI (7,5–13 % wMAPE) grob ab. Räumliche Verteilung über die Arme unverändert.
  Treiber `run_lmd_band.ps1`, Tags `bandz_{central,low,high}`.
  Niveaus **wie gemessen** (Eingaben jetzt archiviert als `level_ctrsnap_*`): low 5.426 · central
  6.020 · high 6.618 Pakete auf 1.053 Segmenten. Niveaus **aktuell gestaged** (nach dem
  Zentroid-Snap-Fix, → §2.8): **5.461 / 6.058 / 6.642** auf 1.131 Segmenten — gleiche Erwartungs-
  werte (5.412 / 6.013 / 6.615), abweichende Realisierung nur wegen der stochastischen Rundung
  auf mehr Segmenten. Überholte Stände: `level_osm_{central,low}` (OSM-Proxy),
  `level_ctrsnap_{central,low,high}` (Zensus + Zentroid-Snap).
  (Ersetzt das asymmetrische Zwei-Run-Band, → §3.2.)

- **Residual-PLZ statt `00000`-Sentinel** — `trägt` · 2026-07-28
  `_segment_plz` stimmte nur über OSM-Gebäude ab, also bekam jedes Segment, das ausschließlich
  Residualnachfrage trägt, den Sentinel `00000`: **58 Punkte mit 570 Paketen (9,8 %)**. Jetzt
  stimmen auch die Residualzellen mit ihrer eigenen PLZ ab → **0 Sentinel-Punkte**. Im
  integrierten LMD-Pfad war das harmlos (`LmdDemandReader.group()` gruppiert nach Provider,
  `postal_cod` fließt nur in `ParcelStatisticsLogger`), es verfälschte aber die PLZ-Statistik und
  hätte im Hannover-Legacy-Pfad (`DemandProcessor`, Schlüssel `provider_PLZ`) eine Scheingruppe
  erzeugt.
  Dabei gefunden und mitbehoben: `export_demand.run()` übergab `_segment_plz` die **unprojizierten**
  Zellen, während die Segmente in EPSG:25832 lagen. Vorher folgenlos (die Funktion nutzte keine
  Geometrie), mit dem Residual-Join aber ein **stiller** Fehler — `shapely.STRtree` kennt kein CRS
  und liefert bei Mismatch einfach keine Treffer. `distribution.py` prüft die CRS-Gleichheit
  jetzt explizit und hat einen Regressionstest dafür.

- **Gemessenes Ergebnis des Bandes** — `trägt` · 2026-07-28
  (`bandz_{low,central,high}`, je `maxIter=0 jspritIter=100`, 1 h 46 / 1 h 34 / 1 h 40, Stand je
  Arm per SHA256 verifiziert.) Pakete 5.426 / 6.020 / 6.618 · Fahrzeuge 59 / 63 / 67 ·
  Gesamtkosten 11.524 / 12.097 / 13.438 € · € je Paket 2,124 / 2,009 / 2,031 ·
  `parcels_unassigned = 0` überall (7,5-h-Cap bindet nie).
  **Belastbare Bogen-Elastizitäten** über die volle Spanne: Fahrzeuge **0,62** · Tour-Stunden
  0,93 · **Gesamtkosten 0,76**. Die 0,76 reproduzieren die erste Bandmessung exakt — auf einem
  *anderen* Nachfragemodell und mit drittem Arm.
  **Konsistenzbefund:** der neue Central-Run landet operativ fast exakt auf dem alten Low-Run
  (6.020 vs. 5.946 Pakete, 2,009 vs. 2,012 €/Paket) → die Umverteilung OSM→Zensus *innerhalb* der
  Region ändert die LMD-Effizienz bei gleichem Niveau praktisch nicht. **Niveau-Unsicherheit ist
  erster Ordnung, Muster-Unsicherheit zweiter.**
  Nicht belastbar sind die Fahrleistungs-Kanäle desselben Experiments → §2.1/§3.1.

### 1.5 Reproduzierbarkeit

- **jsprit-Seed ist steuerbar: `-Dhagrid.jsprit.seed`** — `trägt` · 2026-07-28, Commit `06c2707`
  **Gotcha für jeden, der das nachbaut:** jsprits globales `RandomNumberGeneration.setSeed()`
  wirkt **nicht** — `Jsprit.Builder` holt seinen RNG über `newInstance()`, das immer den festen
  `DEFAULT_SEED` nimmt. Tragender Hook ist `Builder.setRandom()` vor `buildAlgorithm()`.

- **MATSim-Seed ist CLI-Key, nicht globaler Default** — `trägt` · 2026-07-27
  Vorher globaler Default → Runs waren nicht per Punkt reproduzierbar. Enabler für Fehlerbänder.

- **Berichtsregel für km-basierte KPIs: ≥10 Sim-Runs, Mittelwert + Min/Max** — `trägt` · 2026-07-28
  Ersetzt die frühere 3–5-Seed-Empfehlung. Begründung: §2.1 (Rauschboden) + §2.2 (Iterationskosten).

- **Berichtsregel für Paketausfälle: absolute Zahlen nie aus einem Einzellauf** — `trägt` ·
  festgesetzt 2026-11-17 (vorher BACKLOG-Punkt). Die Zahl nicht zugestellter Pakete streut über
  MATSim-Seeds mit einem Variationskoeffizienten von **19,3 %** (258–399 bei n=5), die Zustellquote
  nur mit 1,1 % (§2.52). Daraus folgt: Aussagen der Form „χ kostet N Pakete“ oder „Arm A verliert
  N Pakete mehr als Arm B“ nur als Mittel über einen Seed-Fächer mit Spannweite. Aus einem
  Einzellauf wird die **Quote** berichtet, nicht die Zahl. Gilt für Paper-Tabellen und für
  Dashboard-Kacheln mit absoluten Ausfallzahlen. Die 19,3 % sind eine Untergrenze, weil der Fächer
  die Paketpopulation festhält (§2.52, Limitation 1).

- **jsprit-Ergebnis-Cache für den Lausitz-LMD-Vorlauf** — `trägt` · 2026-10-02, Commits `88a71f0`…`afa6e4d` (Spec/Plan 2026-10-01, unversioniert)
  - **Was:** Ein Lauf übernimmt das Ergebnis der jsprit-Suche nur bei identischem Schlüssel. In den Schlüssel gehen ein:
    - der Inhalt aller fünf Eingabedateien, bei Shapefiles samt Begleitdateien;
    - die Vorlauf-Parameter und `hagrid.jsprit.seed`;
    - ein Hash über alle JAR-Einträge einschließlich Manifest;
    - die Java-Version.
  - **Bewusst nicht im Schlüssel** sind Lauf-ID, Tag, MATSim-Seed und Flotte. Das stützen 23 Baseline-Läufe vom 15.08. bis 30.09. mit Flotte 100–150 und Seeds 1337–1341, deren Carrier-Dateien byte-gleich waren.
  - **Was trotzdem immer läuft:** Netz, Nachfrage und Carrier-Aufbau, damit die MATSim-IDs in derselben Reihenfolge entstehen. Beim Treffer wird die Datei an der jsprit-Stelle eingelesen.
  - **Sicherungen:**
    - Ein Widerspruch zweier Rechnungen mit gleichem Schlüssel sperrt den ganzen Cache der Maschine (`BLOCKED.json`).
    - Ändert sich eine Eingabe während des Einlesens, ist der Lauf vom Cache ausgeschlossen.
    - Ein JAR, das jünger ist als die JVM, schaltet den Cache ab. Seit 2026-11-02 wird das direkt vor dem Ablegen noch einmal geprüft: Wurde das JAR ersetzt, während jsprit lief, legt der Lauf nichts ab und vergleicht auch nicht (`jar-changed`).
    - Seit 2026-11-02 nutzt nur das erste Lausitz-Szenario einer JVM den Cache. Ein zweites, anderes Szenario legt seine MATSim-IDs nicht als erstes an und rechnet deshalb ohne Cache (`bypass`/`other-scenario-in-jvm`). Dasselbe Szenario ein zweites Mal trifft weiter.
    - Jeder Fehler im Cache endet im Rechnen ohne Cache, nie im Abbruch des Laufs.
  - **Laufvergleich auf dem Dev (02.10.)**, Baseline und 1d je mit `off`/`miss`/`hit`/`verify`:
    - Alle Ausgaben sind A gegen B (Treffer) und A gegen C (zweiter frischer Lauf) gleich: Ergebnisdatei, DRT-CSVs, `modestats`, `output_carriers`, `modular_tour_stats`.
    - **Das Kriterium hat der User nach dem ersten Gate-Lauf festgelegt:** die Lauf-ID wird herausgerechnet, und die Events werden als Menge je Zeitschritt verglichen.
    - Grund: Schon zwei frische Läufe mit gleichem Seed sind nicht byte-gleich. Die DRT-CSVs tragen die Lauf-ID, und `qsim.numberOfThreads=12` ordnet die Events innerhalb eines Zeitschritts in rund 90.000 von 115.000 Zeitschritten um. Die 7,98 Mio. Events selbst sind identisch. Zwei Seeds unterscheiden sich in 92.580 Zeitschritten (Negativkontrolle).
    - `verify` bestätigt die abgelegte Datei byte-gleich.
  - **Laufzeit:** Der Baseline-Treffer braucht 8 statt 78 min für Vorlauf plus 2 Iterationen; der jsprit-Vorlauf allein dauerte 4.218 s.
  - **Bedienung:** Schalter `-Dhagrid.jsprit.cache=on|off|verify`, Standard `on`. Der Status je Lauf steht in `run_metadata.json` (`jsprit_cache`, `jsprit_cache_key`, `jsprit_cache_source_run`).
  - **Grenzen:** Der Nachweis gilt je Maschine und JAR. Ein JAR aus einem neueren Stand rechnet beim ersten Lauf neu.
  - **Produktionsnachweis auf allen vier Maschinen (02./03.11.)**, ein JAR (`40cdc9b`, SHA-256 `c74327c7…`), echte Paper-Baseline (Flotte 120, `jspritIter=100`, Freight) mit 2 MATSim-Iterationen, Skript `tools/jsprit-cache-proof.ps1` bzw. `.sh` (lokal, nicht versioniert):

    | Maschine | OS / Java | `miss` | `hit` | `verified` |
    |---|---|---|---|---|
    | Sim | Windows / Temurin 21.0.8 | 93 min | 5,8 min | 94 min |
    | IVS100 | Windows / Temurin 21.0.3 | 94 min | 4,9 min | 93 min |
    | VM | Ubuntu 20.04 / Temurin 21.0.8 | 158 min | 12 min | 152 min |
    | Dev | Windows / Oracle 21.0.10 | 297 min | 14 min | ~5 h |

    - Alle zwölf Ergebnisdateien tragen SHA-256 `2c1195c3…` wie die 23 Baseline-Läufe vom 15.08.–30.09.: Der Cache liefert über Maschinen, Betriebssysteme und Java-Versionen dieselbe Datei wie ein Lauf ohne Cache.
    - Gleiche Java-Version ergibt denselben Schlüssel über Betriebssysteme hinweg (Sim und VM `9d87bcc6…`), eine andere Version einen anderen (`386c3cd3…`, `5a27c667…`).
    - Auf der VM liefen vorher die 102 Cache-Unit-Tests grün, auch die Sperrtests über Prozessgrenzen (fcntl).
    - Der Dev-Laptop (Core Ultra 7 255U) rechnet den Vorlauf einfädig in rund 5 h, also gut dreimal so lange wie der Sim; für erste Läufe eines neuen JARs taugt er nicht.

---

## 2 · Limitations & Rauschböden

### 2.1 jsprit-Rauschboden auf der Fahrleistung: 6,5 %

`trägt` (gemessen, nicht geschätzt) · 2026-07-28 · Reproduktion: identischer Central-Stand,
identische 100 Iterationen, nur anderer `-Dhagrid.jsprit.seed`.

Pakete und verpasste Pakete bitgleich, aber: **Fahrzeug-km −6,5 %** · km/Paket −6,5 % ·
Tour-Stunden −3,2 % · Touren −1,6 % · **Gesamtkosten nur −0,8 %**. Je Carrier bis **±30,6 %** km
(ups 494→343), Tourenzahlen kippen mit (dhl 24→22, ups 4→3) — **dieselbe Größenordnung wie die
„Effekte" zwischen den Bandarmen.**

**Signal-Rausch je Kennzahl:**

| Kennzahl | S/R | Verdikt |
|---|---|---|
| Gesamtkosten | 6× / 14× | **trägt** |
| Touren | 4× | **trägt** |
| Tour-Stunden | 2,4× / 3,4× | knapp |
| km/Paket | **0,5×** | **im Rauschen** |

**Nebenbefund mit Folgen:** der Alternativ-Seed findet die *bessere* Lösung (−6,5 % km bei
−0,8 % Kosten) → der Default-4711-Lauf ist **beliebig, nicht gut**; Distanzen sind bei 100
Iterationen unkonvergiert und **pessimistisch verzerrt**. Kosten dagegen praktisch ausoptimiert.

Mechanismus: die Zielfunktion ist **fixkostendominiert (81 %)** → jsprit optimiert die
Fahrzeugzahl (saubere +4-Schritte) und behandelt Distanz als schwachen Term. **Fahrzeugzahl
konvergiert, Tourengeometrie nicht.**

**Annotation 2026-08-11 — der Mechanismus ist richtig, aber eine Ebene zu flach beschrieben
(→ §2.33).** Zwei Präzisierungen: (a) die **81 % sind basisabhängig**, kein Modellwert — gemessen
81,4 % auf `bandz_central`, 72,2 % auf `basew21`, 88,3 % auf dem Hannover-Lauf `230v2`; die Spanne
kommt fast vollständig aus dem fenster­abhängigen Overtime-Artefakt (§2.33 Punkt 4). (b) Distanz
ist nicht nur ein *schwacher* Term — **Zeit ist gar keiner** (`costsPerSecond = 0` in allen
Vantypen), und der Fixsatz hängt an der Tour, nicht an ihrer Dauer. Deshalb kann kein
Iterations-Hochlauf die Geometrie stabilisieren: der Solver hat schlicht kein Signal, eine Tour zu
verkürzen.

**Annotation 2026-07-30 — unabhängig reproduziert bei `jspritIter=1000`, und ein neuer Kanal.**
Die 1000-Iterationen-Sonde (§2.2) fand auf einem Carrier über 3 Seeds **7,61 % km-Spanne bei
0,00 % Tourenspanne** und, mit Mischsatz gerechnet, **~0,7 % Gesamtkosten-Spanne** — die
Signal-Rausch-Struktur dieses Abschnitts (−6,5 % km / −0,8 % Kosten) ist damit auf anderer
Konfiguration und zehnfacher Iterationszahl bestätigt.
**Zusätzlich instabil ist der FLOTTENMIX**, nicht nur die Geometrie. Touren je Van-Typ
(`_s`=100 / `_m`=165 / `_l`=230 Pakete):

| Seed | `_s` | `_m` | `_l` | Σ Touren |
|---|---|---|---|---|
| 4711 | 6 | 13 | 0 | 19 |
| 1234 | 8 | 10 | 1 | 19 |
| 9876 | 6 | 12 | 1 | 19 |

Die **Anzahl** steht bombenfest, die **Größenverteilung** verschiebt sich. Konsequenz, die noch
nirgends berücksichtigt ist: Emissionsfaktoren hängen in der EMEP/EEA-Zuordnung an der
Fahrzeuggrößenklasse (§1.4), also propagiert der instabile Mix als **zusätzlicher Rauschkanal in
die Emissions-KPIs — oben auf die km-Instabilität**. Für den `[H]`-Nachhaltigkeitspunkt heißt das:
der Multi-Seed-Fächer ist auch dort Pflicht, und die Faktor-Sensitivität je Größenklasse muss
gegen diese Streuung gestellt werden.

### 2.2 `jspritIter=100` genügt nicht für km-basierte KPIs

`trägt` · 2026-07-28 · **Betrifft direkt die distanzbasierten Emissionen.**
Ausreichend für Flotten- und Kostenaussagen; nicht für Fahrleistung, km/Paket oder
distanzbasierte Emissionen.

**⚠️ Kostenannahme korrigiert 2026-07-30 (die Zahl trug nicht, der Befund trägt).** Die
ursprüngliche Fassung nannte „~4 h pro Carrier, also ~20 h je Arm" auf Basis einer nach 2 von 7
Carriern abgebrochenen Messung. Aus dem `base10c`-Lauf (night1d-Batch, 29./30.07.) ist die
jsprit-Phase jetzt **vollständig** ausgelesen — jsprit loggt seinen Algorithmus-Start je Carrier
als JVM-Laufzeit, damit ist die Phase exakt zerlegbar:

| Carrier | Jobs | @`jspritIter=100` | ×10 (obere Schranke, s. u.) |
|---|---|---|---|
| 1 (größter) | 824 | 22,3 min | ≤ 3,7 h |
| 2 | 599 | 11,2 min | ≤ 1,9 h |
| 3 | 457 | 10,1 min | ≤ 1,7 h |
| 4 | 398 | 8,2 min | ≤ 1,4 h |
| 5 | 356 | 7,9 min | ≤ 1,3 h |
| 6 | 198 | 2,4 min | ≤ 0,4 h |
| 7 | 143 | 2,0 min | ≤ 0,3 h |
| **Σ (7 Lausitz-Carrier)** | **2.975** | **64 min** | **≤ 10,7 h** |

**Laufzeit skaliert mit `jobs^1,4`** (gemessen, nicht geschätzt: die Exponentenschätzung ist über
drei unabhängige Carrier-Paare stabil — 824/143, 824/398, 599/198 ergeben 1,38 / 1,38 / 1,40).
Superlinear, aber **nicht** quadratisch.

⚠️ **Die ×10-Spalte war eine obere Schranke und ist zu niedrig — gemessen 2026-07-30.** Grund für
die Unsicherheit: `configureAlgorithm` hängt ein `IterationWithoutImprovementTermination` an, dessen
Geduld selbst von der Iterationszahl abhängt (`calculateNoImprovementThreshold`:
`min(iters/4, round(14·ln iters))` → **25** bei 100, **97** bei 1000).

**Sonde (3 Seeds × größter Carrier, `jspritIter=1000`, Dev-PC, Java 21.0.10):** Setup 3,8 min,
jsprit-Phase **~5,0 h** für **einen** Carrier (875 Services). Meine ×10-Hochrechnung sagte 3,7 h —
also **~35 % zu niedrig**. Die Annahme, die Kostenmatrix-Aufwärmung sei ein großer, nicht
skalierender Einmalblock, war falsch: sie verteilt sich über die frühen Iterationen.
**Hochrechnung auf einen ganzen Arm wird hier bewusst NICHT mehr gemacht** — genau dieser Schritt
hat die zurückgezogene 20-h-Zahl erzeugt (§3.8). Festzuhalten ist nur: der größte Carrier allein
kostet auf dieser Maschine ~5 h, und der Dev-PC-Laptop ist nicht der Sim-PC.

Gegenprobe: `base10c` startete 23:29:12, `ITERATION 0 BEGINS` um 00:34:39 → 65,5 min bis zur
MATSim-Schleife. Der Rest des Laufs (150 MATSim-Iterationen) sind ~4 h 50.
**Fehlerursache der alten Zahl:** linear vom *größten* Carrier hochgerechnet. Die Carrier sind
extrem ungleich (Faktor 11 zwischen Nr. 1 und Nr. 7, deckt sich mit §2.1: dhl 24 Touren, ups 4);
die beiden größten ergeben @1000 zusammen 5,6 h — das *ist* die abgebrochene 5,8-h-Messung, und
„4 h pro Carrier" war Carrier 1 allein. → Zurückziehung §3.8.

**Folge für die gewählte Antwort — jetzt auf dem besseren Argument (gemessen 2026-07-30):** der
Iterations-Hochlauf ist verworfen, weil er **nicht wirkt**, nicht weil er teuer ist. Die Sonde
misst bei `jspritIter=1000` auf einem Carrier über 3 Seeds:

| Seed | Plan-km | Touren |
|---|---|---|
| 4711 | 586,2 | 19 |
| 1234 | 576,0 | 19 |
| 9876 | 542,9 | 19 |

**km-Spanne (max−min)/Mittel = 7,61 %** bei **0,00 % Tourenspanne**. Die Streuung bei 1000
Iterationen ist damit **nicht kleiner** als der 6,5-%-Rauschboden bei 100 (§2.1) — dieselbe
Größenordnung. Der Mechanismus aus §2.1 ist exakt reproduziert: **Fahrzeugzahl konvergiert,
Tourengeometrie nicht.** Mehr Iterationen können das nicht heilen, weil die Zielfunktion
fixkostendominiert ist und Distanz ein schwacher Term bleibt.
⇒ **Der Multi-Seed-Fächer (§1.5) ist keine Bequemlichkeit, sondern die einzige Antwort.**
Vorbehalte: n=3 (die 7,61 % sind eine Spannweite aus drei Ziehungen, keine Streuungsschätzung),
ein Carrier statt Arm (auf Armebene kann sich über 7 Carrier etwas wegkürzen), andere Maschine.
Die *qualitative* Aussage trägt trotzdem. Reproduktion: Sonde via
`-Dhagrid.jsprit.onlyCarrier=largest` + `-Dhagrid.jsprit.seed=…`, km aus den `<route>`-Linklisten
des routed Carrier-XML gegen die Netz-Linklängen (0 nicht auflösbare Links).

**Nebenbei bestätigt:** die Carrier werden in `routeWithDurationCap` strikt **sequenziell** auf
einem Thread gelöst (BACKLOG-Punkt Carrier-Parallelisierung) — für die Sonde irrelevant (ein
Carrier), für Armläufe der Hebel.

### 2.5 Berichtete Zustellquote ist ~14 % zu optimistisch

`offen` (Mechanismus nicht identifiziert) · 2026-07-27
Die berichtete Quote weicht in **beiden** Bandarmen reproduzierbar um −14 % von den
konfigurierten Provider-Quoten ab (475 statt 552 bzw. 388 statt 452 verpasste Pakete;
providerweise z. B. Hermes −8 pp, DHL +3 pp). Weil es **systematisch** ist, hebt es sich in
Vergleichen weg und das Band ist unberührt — eine *absolut* berichtete Zustellquote wäre aber zu
optimistisch. Einstieg für die Ursachensuche:
`CarrierGenerator.adjustDeliveryRatesConsideringB2B:252`, `determineMissedParcels:1049`,
Sollwerte `HagridConfig.java:190-196`.

✅ **Nachtrag 2026-11-03 — `trägt` (Mechanismus quantifiziert).** Gemessen mit
`analysis/common/delivery-rate/` (`measure_all.py`, `decompose.py`). Ein Java-`Random`-Port spielt
das Lausitz-Overlay nach und trifft alle `missedParcels` der 8 Läufe exakt (56/56 Provider).

| Region | Regel im Code | Folge |
|---|---|---|
| Lausitz | `LmdCarrierBuilder` nimmt das Soll direkt als **B2C-Quote** (B2B 99, Deckel 98) | Gesamtquote liegt schon im Erwartungswert über dem Soll (B2B-Anteil 11,3–11,5 %, UPS 69 %, FedEx 78 %) |
| Hannover | `adjustDeliveryRatesConsideringB2B` rechnet so zurück, dass die **Gesamtquote** trifft; Ausnahme UPS/FedEx behalten das Soll als B2C-Quote (`CarrierGenerator:290-297`) | fünf Provider in allen 28 Provider-Läufen innerhalb ±2,3 σ der Code-Erwartung; UPS/FedEx erwartet 97,2/97,8 %, berichtet 96,9–97,9 % (B2B-Anteil 82/88 %, gezählt über die Attribute `b2b`/`b2c`, weil verschmolzene Services `MIXED` sind) |

Zerlegung Lausitz, gepoolte fehlende Pakete (Band central / low / high / DRT_BASELINE):

| Anteil | Wert |
|---|---|
| Semantik (B2C- statt Gesamtquote) | −12,8…−13,1 % der konfigurierten Fehlzustellungen = **72–90 % der Abweichung** (90 / 72 / 85 / 78) |
| Tagesbias je Provider (`Random(4711 + provider.hashCode())`) | **+4,3…+4,7 %** gepoolt; je Provider dominant (Bias FedEx −10,78 pp, UPS −7,23, Hermes −7,42, DHL +2,17) — daher Hermes −8,4 pp, DHL +3,0 pp |
| Restzug (eingefrorene Binomialziehung) | −6…−9 % (−1,5…−2,1 σ), gleiches Vorzeichen in allen Armen |

- Die fünf DRT_BASELINE-Arme (`b120rgs`, `s1338`–`s1341`) sind **eine** Stichprobe: Das Overlay
  hängt nicht am MATSim-Seed. Die Bandarme sind über die ähnliche Nachfrage korreliert.
- Die Zählungen 475/552 und 388/452 oben lassen sich mit den heutigen Läufen nicht reproduzieren
  (393/460, 339/414, 427/505, 387/463), die Größenordnung schon.
- **Folge:** Absolute Lausitz-Zustellquoten sind nicht zitierfähig. Armvergleiche bleiben
  unberührt, das Overlay ist deterministisch. Das Overlay ist rein kosmetisch (kein Einfluss aufs
  Routing, ein Simulationstag). Deshalb wurde die Regel **nicht** vereinheitlicht (User 2026-11-03).
  Lausitz speichert seither nur den Tagesbias als Carrier-Attribut `dailyDeliveryBias`. Touren und
  Abfahrten sind byte-gleich, denn derselbe `missedRng` speist auch den Abfahrts-Jitter und die
  Ziehreihenfolge blieb unverändert.

### 2.6 Kostenfunktion: Platzhalter nur noch in Hannover — Lausitz rechnet direkte Betriebskosten

**Stand 2026-09-28, am Code geprüft. Der frühere Titel „Kostenfunktion ist ein Platzhalter"
gilt nur noch für Hannover.** Welches Modell läuft, entscheidet
`economics.extract` am `study_area` des Laufs
([economics.py:300-304](../analysis/lausitz/kpi/economics.py#L300-L304)):

- **Lausitz → direkte Betriebskosten C** aus
  [cost_model.py](../analysis/lausitz/kpi/cost_model.py), parametrisiert durch
  [cost_parameters.csv](../analysis/lausitz/kpi/cost_parameters.csv) v0.7-draft (Herleitung → §1.6).
  C hat vier Terme: Personal `c_time × durH` (Arbeitgeber-Vollkosten je *produktiver* Stunde: 28,99 €/h LMD,
  33,45 €/h DRT), Fahrzeugkapital je Betriebstag (Vans 14,80 / 16,60 / 18,80 €, DRT-Fahrzeug
  22,74 €; 1d zusätzlich mit dem `modular_premium_factor`-Band 1,00–1,20), Verschleiß
  0,11 €/km und Energie aus den `*_energy_final`-Zeilen des Emissionskanals (Diesel netto
  1,5546 €/l, Band 1,18–1,85 €/l als `cost_total_diesel_low/high`). Overhead = 0 per Beschluss.
  Damit bepreist C die Zeit, die dem Platzhalter und dem jsprit-Satz fehlte (§2.33 Punkt 1).
  `cost_model.selftest()` reproduziert bei **jedem** Build die sechs im CSV dokumentierten Sätze
  und bricht sonst ab; die zwölf jüngsten lokalen Lausitz-Läufe tragen alle `cost_total`, keine
  `*_placeholder`-Zeile und kein `cost_model_failed`. Auf dem Dashboard trägt die Gesamtkachel C
  („Direkte Betriebskosten" im DRT-Tab, „Kosten Van-Flotte" im LMD-Tab). **Behoben 2026-09-28:**
  bis dahin standen im LMD-Tab daneben noch vier Anzeigen mit jsprit-Sätzen: die Kachel
  „Fixkosten", das Diagramm „Kosten je Provider" und die €-Spalten beider Provider-Tabellen. Das
  widersprach der eigenen Regel „never both". Sobald `cost_lmd_total` existiert, blendet
  `render_lmd._has_unified_cost` sie jetzt aus; in Hannover bleiben sie stehen, weil es dort keine
  andere Kostenzahl gibt. Eine Aufteilung von C nach Provider existiert nicht, deshalb gibt es in
  Lausitz vorerst keine €-Zahl je Provider. Bereits gebaute `kpi_dashboard.html` zeigen den alten
  Stand, bis sie neu gebaut werden.
- **Hannover → weiterhin der Platzhalter** unten (`_legacy`, 25 €/Fzg-Schicht-h, jede Zeile mit
  `_placeholder`-Suffix), User-Entscheidung 2026-08-28. Die €-Zahlen des Hannover-Sweeps kommen
  ohnehin aus einem dritten Pfad, dem Java-Legacy-Board mit den jsprit-Sätzen (§2.33).
- **Was in beiden Gebieten auf dem alten Stand bleibt:** C ist rein post-hoc. Gegen die Kosten
  **geplant** (jsprit) und **gescort** (MATSim) wird unverändert mit den Legacy-Sätzen aus
  `lmd-vehicle-types.xml` (154,41 / 171,78 / 189,15 € je Tour, `costsPerSecond = 0`); §2.20 und
  §2.33 gelten also für die Tourenbildung weiter. Diese Legacy-Beträge stehen auch in den
  Lausitz-CSVs noch als `freight_fixed_costs`, `freight_var_costs_*`, `freight_total_costs`
  ([extract_freight.py:91-96](../analysis/lausitz/kpi/extract_freight.py#L91-L96)). Das sind
  jsprit-Planungskosten, nicht C, und sie werden nie neben `cost_total` zitiert.
- **Was an C noch vorläufig ist (unvollständig, aber kein Platzhalter):** der Kopf der
  Parameterdatei sagt weiter „v0.7-draft … do not cite", Zitierfreigabe steht aus.
  Überstunden- und Abendzuschlag sind nicht instrumentiert (als `cost_*_instrumented = 0`
  ausgewiesen). Die durH-Basis ist eine Setzung mit Vorzeichenwirkung
  ([economics.py:12-30](../analysis/lausitz/kpi/economics.py#L12-L30)). Freier Fahrerwechsel ist
  unterstellt (`cost_drivers_per_vehicle_min`), Deflationierung findet nicht statt. Für
  Ein-Flotten-Arme gibt es **keine** €/Fahrt oder €/Paket, weil die M11-Zurechnung nicht in der
  Pipeline steckt; die M11-Zahlen in §2.38 sind außerhalb von `economics.py` gerechnet. **Defekt
  gefunden und behoben 2026-09-28:** das Tor erkannte 1c nicht als Ein-Flotten-Arm. 1c schreibt
  nur `parcels_delivered`, `economics._direct_cost` suchte aber nur `parcels_handled` und
  `parcels_served`. 1c fiel dadurch in den Zweig „reiner Pax-Lauf" und schrieb
  `cost_per_ride = cost_total / drt_rides`, also die **gesamten** Verbundkosten einschließlich
  Fracht auf die Fahrgäste (gemessen `d1c_f140…s1337`: 9,997 €/Fahrt aus 91.802 €). Der alte
  Test prüfte nur 1d (`parcels_served`). Jetzt ist `parcels_delivered` der dritte Rückfall
  ([economics.py:218-230](../analysis/lausitz/kpi/economics.py#L218-L230)), und
  `test_shareduse_arm_emits_no_per_unit_cost` speist die echte Ausgabe von `extract_shareduse`
  ein. Probe an den gespeicherten Eingangszeilen aller 13 lokalen 1c/1d-Läufe mit Kostenzeilen:
  `cost_total` bleibt gleich (±0,1 € CSV-Rundung), 1d bleibt unverändert, und 1c trägt statt
  `cost_per_ride` das Flag `cost_per_unit_separable`. **Bereits geschriebene 1c-CSVs führen die
  falsche Zeile weiter**, lokal wie auf den Rechenmaschinen, bis sie mit dem Fix neu gebaut
  sind. Eine 1c-€/Fahrt-Zahl aus ihnen nie verwenden.
- **Defekt gefunden und behoben 2026-10-02 (externes Review, Punkt 1):** `drt_vehicles` und
  `drt_vehicle_km` kommen aus den CSVs des Laufs, `drt_tour_hours_total` nur aus der
  Event-Rekonstruktion. Bei einem `--no-events`-Build galt die DRT-Flotte deshalb als **nicht
  vorhanden**, und die Baseline schrieb die Kosten der Van-Flotte allein als `cost_total`, mit der
  Quelle „van fleet only". Jetzt verweigert `economics._direct_cost` eine gezählte Flotte ohne
  Stunden oder km und meldet `cost_model_failed` (für die Vans ebenso). Ein `--no-events`-Build
  der Baseline hat also keine Kostenzahl mehr. Betroffen war lokal kein Lauf: 0 von 65
  `kpis_long.csv` mit `cost_total` und DRT-Flotte. Die Rechenmaschinen sind ungeprüft.

**Status:** Hannover `vorläufig` wie unten. Lausitz: alle Parameter, die in C eingehen, stehen im
CSV auf `SET` oder begründet auf `OPTIONAL`. `REVIEW` tragen nur Crosscheck-Zeilen und
`max_daily_working_hours_legal`, das nur die Fahrerzahl-Zeile speist und nicht C. `TODO` ist
allein `autonomy_supervision_ratio`, und die liegt außerhalb des Scopes. Trotzdem bleibt der Stand
`vorläufig`, bis die Parameterdatei zum Zitieren freigegeben ist.

**Ursprünglicher Eintrag (2026-07, gilt so nur noch für Hannover):**

`vorläufig` · Alle €-KPIs stehen unter diesem Vorbehalt.
[`analysis/lausitz/kpi/economics.py`](../analysis/lausitz/kpi/economics.py) (damals
`analysis/kpi/`) rechnet mit 25 €/Fahrzeug-Schicht-h (20 Arbeit + 5 Fahrzeug); das DRT-Dashboard trägt zwei
Platzhalter-Karten (Bottom-up 25 € / Literatur-Benchmark 68 €). Widersprüchliche Literaturwerte
noch unaufgelöst (150.000 € pauschal mit Verweis Currie/Fournier vs. 408.000 € Benchmark /
35,25 € pro Fahrt). Betrifft auch die Elastizitäts-Aussage aus §1.3, die über Fixkosten läuft —
die *Richtung* ist robust, das Niveau nicht.

**Erweiterung 2026-08-11: die LMD-Seite ist ebenfalls nicht belastbar, und aus einem anderen
Grund.** Dieser Abschnitt las sich bislang so, als sei nur die DRT-Seite ein Platzhalter und die
LMD-Kosten aus Hannover gesetzt. Gesetzt sind sie — aber ohne dokumentierte Quelle, ohne
zeitproportionalen Term und mit zwei Scoring-Defekten. Die vollständige Zerlegung, die Messung und
die Folgen stehen in **§2.33**. Für die Formulierung im Paper heißt das: *alle* €-Zahlen stehen
unter Vorbehalt, nicht nur die DRT-seitigen.

### 2.9 CV-Batterie auf dem Zensus-Prädiktor: was das Nachfragemodell jetzt trägt

`trägt` · 2026-07-29 (war `offen` seit 2026-07-27) · Die komplette Batterie ist auf dem
Prädiktor neu gerechnet, mit dem auch exportiert wird (PANDA B10; Vorprüfung: der
`.spatial_cache`-Refit reproduziert `fitted_params.json` exakt). Für die Studie relevant:

- **Besser geworden, aber nicht in anderer Größenordnung:** blind 9,8 % wMAPE (KI 7,2–12,9),
  Median-|Δ| 6,1 % statt 8,2 %. Die ±10 % des Bandes decken das KI weiter ab (§1.3).
- **Neu belastbar:** das Skill-KI gegen eine Pro-Kopf-Baseline **schließt die Null aus**
  (+39 %, KI [+10 ; +52], P(>0) 99,5 %; vorher +36 % mit KI [−9 ; +51]). Der Satz „das Modell
  schlägt *Pakete ∝ Einwohner* nachweisbar" ist jetzt tragfähig — vorher war er es nicht.
- **Sub-PLZ-Grenze unverändert:** ρ 0,56 (100 m) / 0,87 (300 m) / 0,92 (500 m). Die
  ≳300-m-Lesart aus §2.8 bleibt genau so stehen; die Bevölkerungsgewichtung ist bei 100 m
  weiter die bessere (ρ 0,65) — das Gebäudegewicht rechtfertigt sich nur über B2B in
  einwohnerlosen Gewerbezellen.
- **Zurückgezogen:** der Cross-Carrier-Transferbefund → §3.7.
- **Zurückgezogen:** „die Lausitz ist pro Kopf EFH-lastiger" → §3.2 (Nachtrag).
- **Kriterien-Bewegung:** das ländliche Skill-Kriterium (K3) ist nicht mehr rot — Punkt-
  schätzungen begünstigen das Modell in fünf von sechs Holdouts, ein KI schließt die Null
  aus (vorher keins). Nicht durchgängig grün: fünf KIs kreuzen weiter die Null. Der
  Ankerabstand ist mit **+0,8 %** erledigt; **die Begründung für das Band ist damit nicht
  mehr der Ankerabstand, sondern das ±29-pp-Prognoseintervall der Extrapolationskurve an
  Hoyerswerdas Betriebspunkt.** Am Band selbst ändert das nichts.
- **Altersterm: K6 erfüllt, Übernahme bewusst vertagt** (User-Entscheidung 2026-07-29). Das
  präregistrierte Kriterium ist jetzt in beiden Bedingungen erfüllt — die gefittete Variante
  stimmt im Vorzeichen zu (`a65plus` = 0,59 × `a18_49` statt 1,5 ×), die exogene kostet
  in-region nichts (−0,01 pp). Nach der eigenen Regel wäre der exogene Term zu übernehmen;
  **entschieden ist, ihn erstmal nicht zu nehmen**, weil (a) die Zustimmung aus einer
  Randlösung (`a50_64` genau 0) auf kollinearen Altersspalten kommt und die gefittete
  Variante blind schlechter ist, und (b) der Effekt mit **−1,3 %** klein gegen das ±10-%-Band
  ist, aber Neuexport + neues Band kosten würde. **Für das Paper heißt das: die
  Einwohnerzahl geht ungewichtet ins Modell, und die Demografie wird als Sensitivität
  berichtet (−1,3 bis −1,8 % des Lausitz-Niveaus), nicht als Korrektur.** Wiederaufnahme
  nur zusammen mit einem ohnehin fälligen Neuexport → BACKLOG.
- **Verschobene Abhängigkeit, als Limitation zu führen:** das Modell ist nach B8 überwiegend
  ein **Flächenmodell** — Wohn-GF trägt zwei Drittel des prognostizierten Totals, der
  Einwohner-Term ein Viertel (OSM-Ära: 71 % Einwohner). Der Transfer hängt damit primär an
  der Zensus-2022-Gebäudeaufnahme samt Leerstandskorrektur.
- **Nicht nachgezogen:** der Kandidaten-Bake-off (`PANDA/docs/bakeoff_model_selection.md`).
  Wer dessen Tabelle zitiert, zitiert OSM-Ära-Zahlen.

Reproduktion: die acht `studies/run_cv*.py` in PANDA, Reihenfolge und Artefakte in
`PANDA/docs/transferability.md` → B10. Überholte Artefakte: `PANDA/archive/cv_pre_zensus/`.

### 2.30 Demand-Input-Drift Dev-PC ↔ Sim-PC: 0,53 % verschiedene Nachfrage

`trägt` · 2026-07-31. `hagrid-input/**` ist git-ignoriert und synchronisiert **nicht** über
Maschinen: Dev-PC-Demand (MD5 `eb52b4fb`, Stand 2026-07-28 15:19) ≠ Sim-PC-Demand (`8c39f76c`,
2026-07-28 10:23) → 6052 vs. 6020 Pakete (+0,53 %). **Intern konsistent** sind damit:
Baseline↔1c (basew21/chid600w21, beide Dev-PC, 6052/6051 Pakete) und die komplette
1d-θ-Kurve (alle Punkte Sim-PC, 6020). **Nicht exakt konsistent** ist jeder
Baseline↔1d-Vergleich: die 0,53 % sind ein *Muster*-, nicht nur ein Niveau-Unterschied
(anders platzierte Pakete). Optionen (Entscheidung offen, BACKLOG `[H]`):
(a) Inputs synchronisieren + Gewinner-θ-Punkt (und ggf. Baseline) auf synchronisiertem Stand
neu rechnen — sauber für die Paper-Headline; oder (b) 0,53 % als Caveat im Methods-Kapitel
ausweisen — klein gegen das ±10-%-Nachfrageband und den 6,5-%-km-Rauschboden (§2.1).
Der m1d015-Nachschuss lief bewusst **vor** jedem Sync, um die Kurve nicht intern zu brechen.

**Annotation 2026-08-10 — welcher Stand der richtige ist, und eine Falle beim Syncen.** Per
SHA256 nachgezählt: die aktive Datei auf dem **Dev-PC** ist `fdac2435ebc56d41` = der archivierte
Stand **`level_central`**, also der aktuelle PANDA-Stand (Zensus + Zentroid-Snap-Fix, 1131
Segmente, §2.8). Der **Sim-PC** fährt `bc86ecc580b0a81f` = `level_ctrsnap_central`, einen Stand
zurück. Damit ist die Richtung des Syncs festgelegt (Dev → Sim) und die Bewertung der
bestehenden Läufe eindeutig: **`basew21` und `chid600w21` fahren den aktuellen Stand und bleiben
gültig; die komplette θ-Kurve fährt den überholten.**
⚠️ **Falle:** auf dem Sim-PC existiert ein Verzeichnis `hagrid-input/lausitz/demand/level_central`,
das ebenfalls `bc86ecc5` enthält — den **alten** Stand unter dem Namen des neuen. Wer dort
„level_central einspielt", holt die falsche Datei und hält sie für die richtige. Die aktuelle
Datei liegt physisch nur auf dem Dev-PC. Beim Sync also nach SHA256 prüfen (wie
`run_lmd_band.ps1` es tut, nicht nach Dateigröße — `.dbf` ist fixed-width) und das fehlbenannte
Verzeichnis umbenennen. Nicht syncen, solange dort ein Lauf aktiv ist: eine getauschte
Eingabedatei würde von einem Folgelauf derselben Kette still aufgegriffen.
**Konsequenz für die θ-Entscheidung:** die Kandidaten müssen auf dem aktuellen Stand ohnehin neu
laufen → **keine Seed-Replikate auf der überholten Datei kaufen.** Ein Lauf je Kandidat
(θ=0,10 und 0,15) auf dem aktuellen Stand erledigt „Gewinner-θ-Rerun" und „Demand-Sync"
zusammen und ist dann erstmals gepaart gegen `basew21`.

**Annotation 2026-11-17 — der Sync ist erledigt (seit 2026-08-25).** Per SHA256 nachgeprüft: alle
fünf Shapefile-Teile der aktiven Nachfrage sind auf dem Dev und in jedem Sim-Checkout (`HAGRID`,
`HAGRID-head`, `HAGRID-n5`, `HAGRID-n5d10`, `C:\hbus`) bytegleich, `.dbf` = `FDAC2435…`
(`level_central`). Der alte Sim-Stand liegt dort als `_pre-sync-2026-08-25` (`BC86ECC5…`). Damit
fahren alle Läufe seit dem 25.08. dieselbe Nachfrage, belegt auch durch den bitgleichen
Dev↔Sim-Lauf vom 10.09. (6.052 Pakete auf beiden). Offen bleibt nur der Anschluss an die älteren
Sim-Läufe vor dem 25.08. (die alte θ-Kurve), und der ist durch die 1d-Kampagne ab September überholt.

### 2.33 Die LMD-Kostenfunktion bepreist keine Zeit — der Tagesfixsatz je Tour ist der ganze Personalkanal

`trägt` (gemessen, nicht geschätzt) · 2026-08-11 · betrifft **alle** LMD-€-Zahlen, Hannover wie
Lausitz-Baseline, weil beide Pfade dieselbe `ScoringFunctions` binden
(`HAGRIDSimulationModule:64` bzw. `FreightRunComposer:53-54`).

**Was in die berichtete Summe eingeht** (`DashboardGenerator:1352-1357,1788-1789`, Python-Zwilling
`extract_freight_provider.py:184-204`) — gemessen auf `BASECASE_13052025_230v2` (663 Zustelltouren,
97.528 Pakete, 30.282 km, 4.449 Tour-h):

| Term | Formel | Wert | Anteil |
|---|---|---|---|
| Fixkosten | 663 Touren × 189,15 €/Tag | **125.406,3 €** | **88,3 %** |
| Distanz | Linklängen × 3,864e-4 €/m | 11.180,0 € | 7,9 % |
| Overtime | 5 € pauschal je Aktivität > 7,5 h | 5.425,0 € | 3,8 % |
| Zeit | Fahrzeit × `costsPerSecond` = **0** | **0,0 €** | 0 % |
| **Σ** | | **142.011,4 €** | |

**Was getrackt, in Euro ausgewiesen und dann aus der Summe geworfen wird:** `costActivity`
93.904,9 € (Standzeit × **0,008 €/s**, hardcoded `ScoringFunctions:139`) und
`costTimeWindowPenalty` 31.005,0 € (Verspätung × 5 €/s ≙ 18.000 €/h — ein Scoring-Gerät, kein
Preis). Beide werden im Dashboard als Balken *gezeichnet*.

**1. Es gibt keinen zeitproportionalen Kostenterm.** `costsPerSecond="0.0"` steht explizit in allen
`ct_cep_*`-Vantypen (`lmd-vehicle-types.xml`, `HAGRID_vehicleTypes2.0.xml`), während `ct_car`
(0,00628) und `ct_bus` (8e-4) Werte tragen — die Null ist eine Typentscheidung, kein Default.
Der einzige echte Zeitterm (`costActivity`) ist aus der Summe genommen. **Kein Bug, eine Setzung
— aber eine, die das Modell blind macht für alles, was Zeit kostet.**

**2. Der Fixsatz ist eine Tagespauschale je _Tour_, unabhängig von der Dauer.** Auf 230v2 (Median
7,35 h, Mittel 6,71 h) liegen **32 % der Touren unter 7 h**, 7 % unter 3 h; die kürzeste (0,72 h)
zahlt 189,15 € ≙ **263 €/h**, die längste (12,64 h) ≙ 15 €/h. Für jsprit heißt das: Touren
zusammenlegen lohnt, Touren *verkürzen* nie. Das ist der eigentliche Mechanismus hinter §2.1/§2.2
(„Fahrzeugzahl konvergiert, Tourengeometrie nicht") — Distanz ist nicht nur ein schwacher Term,
Zeit ist gar keiner.

**3. Dass im Fixsatz ein Fahrer steckt, ist Inferenz, kein Beleg.** Eine Quelle für 171,78/189,15 €
existiert im gesamten Repo nicht, `ct_cep_size_s` (154,41 €) ist aus den beiden anderen linear
interpoliert (§2.7). Zwei Indizien für den Fahrer: 189 €/Tag ist für Kapital+Wartung+Versicherung
eines Transporters zu hoch (real 30–60 €), und 125.406 € / 4.449 Tour-h = **28,2 €/h implizit** —
praktisch identisch mit den 28,8 €/h, die das Activity-Scoring separat ansetzt. Gegen-Indiz:
189,15 € lassen sich **nicht** in ein plausibles Fahrzeug *plus* einen vollkostenrechnenden Fahrer
zerlegen (Arbeitgeber-Vollkosten 25–30 €/h wären über 7 h schon 175–210 €). Der Satz ist also
zusätzlich zu niedrig, vermutlich Netto-Lohnbasis.

**4. Zwei echte Defekte im Scoring** (im Unterschied zu 1.–3.):
- `costFix` im Carrier-Attribut ist **immer 0** — `CostAttributeWriter.finish()` schreibt, bevor
  `VehicleEmploymentScoring.getScore()` akkumuliert (`SumScoringFunction` ruft erst alle `finish()`).
  Folge: das Java-Attribut `costTotal` (230v2: 148.635,6 €) ist `dist+activity+overtime+twPen`
  **ohne** Fix, die Board-Summe ist `dist+fix+overtime` **ohne** activity/twPen. **Zwei Totale mit
  disjunkten Auslassungen, keins davon sind die Kosten.** Die Python-Schicht umgeht es (rechnet fix
  selbst aus den Fahrzeugtypen), der Java-Pfad nicht.
- Overtime: `isExceedingWorkTime` wird deklariert und **nie auf `true` gesetzt**
  (`ScoringFunctions:146,184`) → 5 € feuern je Aktivität statt einmal je Tour; Bezugspunkt ist
  zudem die erste Aktivität des **Carriers**, nicht der Tour. Der Term ist damit
  fenster­abhängig statt arbeitszeit­abhängig: **35 €** auf `bandz_central` (08:00–20:00) gegen
  **1.920 €** auf `basew21` (07:30–21:00, 16,5 % der dortigen Summe). Der Fixkostenanteil
  verschiebt sich dadurch mit: 81,4 % (`bandz_central`) vs. 72,2 % (`basew21`) vs. 88,3 % (230v2)
  — **der „81 %" aus §2.1 ist basisabhängig, nicht eine Modellkonstante.**

**5. Zwei Distanzmaße im selben Blob, systematisch 4,6 % auseinander.** `distKm` (aus dem
geparsten Carrier-Plan) × `costPerKm` ergibt konsistent mehr als `costDist` (aus dem
MATSim-Scoring der ausgeführten Legs): Verhältnis **0,950–0,958 über alle 14 lokal vorliegenden
Hannover-Boards**, 0,983 auf `bandz_central` (Lausitz, iter0). **Nicht** die
Low-Util-Re-Allokation — auf 230v2 liegt keine Tour unter der 5-%-Schwelle (Minimum-Loadfactor
5,20), ratio = 1,0. Die Richtung (gescorte Strecke kürzer) und der Kontrast iter150 ↔ iter0 passen
zu „Plan vs. nach Re-Routing ausgeführt", erklären die 1,7 % Restlücke bei iter0 aber nicht.
**Mechanismus ungeklärt.** Für €-Summen irrelevant (4,6 % auf einen 7,9-%-Posten = 0,4 % der
Gesamtkosten), für jede €/km- oder km-Kennzahl nicht.

⚠️ **Nachtrag 2026-11-03 (Code gelesen, nichts gemessen):**

| Größe | Quelle heute | Zählweise |
|---|---|---|
| `distKm` | **eventbasiert**, nicht der Plan: `DashboardGenerator.precomputeEventMaps:177-186` | Σ Linklängen der Link-Leave-Events je Fahrzeug |
| `costDist` | `ScoringFunctions.handleLeg:315-323` → Attribut `costDistance` | je Leg Startlink + Zwischenlinks + Ziellink ⇒ jeder Stopp-Link doppelt (Ziel von Leg i, Start von Leg i+1) |
| jsprit-Distanz | `ZoneBasedTransportCosts.computeAndCacheTransportData:1106-1109` | Startlink + Zwischenlinks, ohne Ziellink; geht in keine der beiden Größen ein |

- **Vorzeichen widerspricht:** Die Doppelzählung macht `costDist` *länger*, gemessen wurde es
  *kürzer*. Entweder wirkt ein zweiter Effekt, oder die Messung vom 2026-08-11 stand noch auf dem
  planbasierten `distKm`. Ungeklärt.
- **Fixort wäre `ScoringFunctions`.** Die Klasse läuft auch in Lausitz
  (`FreightRunComposer:54`, U-Turn-Strafe 0), und `costDistance` speist dort
  `extract_freight_provider.py:227` (`cost_dist`).
- Der Fix verschiebt damit auch Lausitz-Zahlen und ist **gestoppt** (User 2026-11-03).

**Konsequenz für die Kapazitäts-Sensitivität (Hannover).** Die Kostenkurve folgt heute der
**Tourenzahl** (−81 % von cap 30→280), nicht den **Tourstunden** (−37 %). Probeweise nachgerechnet
mit einem Zwei-Term-Modell (F_Fzg 40 €/Tag + w 21,31 €/h, niveauverankert auf 189,15 € bei 7 h,
Distanz und Overtime unverändert):

| cap | Touren | Tour-h | alt € | neu € | Δ |
|---|---|---|---|---|---|
| 30 | 3.357 | 7.095 | 672.391 | 322.864 | **−52,0 %** |
| 100 | 1.077 | 4.723 | 227.670 | 167.671 | −26,4 % |
| 190 | 671 | 4.468 | 141.558 | 136.672 | −3,5 % |
| 280 | 652 | 4.451 | 142.329 | 139.923 | −1,7 % |

Fast reiner Low-Cap-Effekt. Vorzeichen und Monotonie bleiben, die **Stärke** nicht: die Ersparnis
cap 30 → 280 fällt von **−78,8 % auf −56,7 %**. Das Kostenminimum wandert von cap 240 auf 190,
liegt aber in einem Plateau von 2,4 % Spanne — daraus ist keine Optimum-Aussage zu bauen.
**Ausdrücklich unberührt:** der Arbeitszeit-/Kapazitäts-Crossover bei ~170. `classify()`
(`extract_sweep.py:109-119`) prüft nur `durH > 7.0` und `parcels > 0.9·cap`; da geht kein Euro ein.

**Konsequenz für 1c/1d (die paper-relevante).** Die drei Größen, die die Integrationsszenarien
überhaupt ausmachen — χ-Umwegzeit, 2 × 420 s Rüstzeit, Deadhead zur Idle-Position — kosten
allesamt **Zeit**, und Zeit hat in dieser Kostenfunktion den Preis null. §2.20 hält fest, dass die
*Zielfunktion* Rüstzeit und Deadhead nicht kennt; hier kommt dazu, dass auch die *nachträgliche
Abrechnung* sie nicht sichtbar machen könnte. Eine Kostenaussage über 1c/1d ist damit vor dem
Neubau der Kostenfunktion strukturell nicht möglich — unabhängig davon, dass beide Arme heute
ohnehin **gar keine** Fracht-€-KPI exportieren (nur die Baseline hat ein `analysis/freight/`).

> **Nachtrag 2026-09-28 (am Code geprüft):** die *nachträgliche Abrechnung* ist für Lausitz neu
> gebaut (§2.6). C bepreist Zeit über `c_time × durH`, und χ-Umweg, Rüstzeit und Deadhead landen
> damit in `drt_tour_hours_total`. Seitdem haben 1c und 1d eine Kostenzahl (`cost_total`), und
> der Armvergleich läuft darüber. Unverändert gilt der Abschnitt für alles, was *in* der
> Simulation mit Kosten rechnet. `lmd-vehicle-types.xml` trägt weiter die Tagespauschalen und
> `costsPerSecond = 0`, jsprit plant also gegen die alte Funktion (§2.20). Der Overtime-Defekt aus
> Punkt 4 steht noch im Code: `isExceedingWorkTime` wird deklariert und gelesen, aber nirgends
> gesetzt (`ScoringFunctions:146,184`). Beides wirkt auf die Legacy-Zeilen `freight_*_costs` und
> das Hannover-Board, nicht auf C.

**Beschlossene Korrekturregel für den Hannover-Sweep** (Entscheidungen 2026-08-11, hierher
verschoben aus dem BACKLOG 2026-08-17, weil es Festlegungen sind und keine offene Arbeit):

- **Regel = „Zwei-Term-Rekonstruktion"** — `F_Fzg + w × durH` statt der Tagespauschale,
  niveauverankert über `F_Fzg + w × 7 h = 189,15 €`. Vorzug vor Pro-rata-Umlage, Schichtstaffel und
  Fahrzeug-statt-Tour-Zählung (letztere ist auf diesen Daten wirkungslos: Fahrzeuge == Touren), weil
  sie **strukturell identisch mit dem späteren echten Fix** ist — der Ad-hoc ist ein Prototyp, kein
  Wegwerfcode. Zwei Defekte fallen gratis mit: `max(0, durH − 7) × w × Zuschlag` ersetzt die kaputte
  5-€-Overtime-Pauschale, und der Lohnterm über `durH` **subsumiert** `costActivity` (nicht
  zusätzlich draufrechnen — Doppelzählung). `costTimeWindowPenalty` bleibt draußen (5 €/s ist ein
  Scoring-Gerät, kein Preis).
- **Kalibrierung `F_Fzg ≈ 40 €/Tag` → `w = 21,31 €/h`** (User-Vorentscheidung). Bewusst akzeptiert:
  das liegt unter Arbeitgeber-Vollkosten (25–30 €/h, vgl. die 28,99/33,45 €/h in
  `cost_parameters.csv`) und unterzeichnet die Personalkosten weiter um ~⅓ — jetzt aber **sichtbar
  an einer Zahl** statt versteckt in einer Tagespauschale. Die Niveaukorrektur gehört in den echten
  Fix, nicht in den Ad-hoc.
- **Darstellung: beide Kurven zeigen**, Konventionswechsel explizit, kein stiller Tausch.
- **Distanzkosten nicht neu rechnen** — `costDist` aus `CARRIER_DETAIL` unverändert übernehmen, dann
  fasst die Korrektur die 4,6-%-Lücke aus Punkt 5 gar nicht an und behält Anschluss an alle
  berichteten Zahlen.
- **Terminierung: erst wenn v2–v4 vollständig sind**, dann gesammelt — alle Läufe sollen auf
  derselben Kostenversion stehen. v4 ist ein Reseed-Replikat auf identischem Codestand, gibt dem
  Board also **drei** Ziehungen statt zwei (Struktur wie der Multi-Seed-Fächer, §1.5/§2.1).
  Erwartung: die Korrektur **verkleinert** die Reseed-Spanne, weil die Tourenzahl zwischen Seeds
  stärker schwankt als die Tourstunden.

**Reproduktion:** Zerlegung aus den `COSTS` / `SUMMARY` / `CARRIER_DETAIL`-JSON-Blobs der
Java-Dashboards (`hagrid-matsim-output/*/analysis/HAGRID_Dashboard_*.html`); Carrier-Attribute
gegengelesen aus `*.output_carriers.xml.gz`. Sweep-Nachrechnung auf
`analysis/hannover-sweep/sweep_kpis.csv`. Umsetzung → BACKLOG `[H]` Hannover-Sweep: Kostenkorrektur
im Postprocessing.

---

### 2.34 Die Tourenzahl war systematisch ~21 % zu hoch — greedy Konstruktionsheuristik, nicht Rauschen

`trägt` (gemessen, nicht geschätzt; Ursache behoben 2026-08-11) · betrifft **alle** jsprit-geplanten Touren,
Hannover wie Lausitz, weil beide Pfade dieselbe Methode binden
(`HAGRIDRouterUtils#configureAlgorithm`, aufgerufen aus `Router:741` bzw.
`LausitzFreightPreprocessor:374`).

`HAGRIDRouterUtils:232` setzte `Jsprit.Parameter.CONSTRUCTION` auf `BEST_INSERTION` und überschrieb
damit jsprits eigenen Default `REGRET_INSERTION`. Eine Quelle oder Begründung für die Abweichung
existiert im Repo nicht.

**Mechanismus.** `BEST_INSERTION` ist greedy je Job: jeder Job landet dort, wo er *im Moment seiner
Einfügung* am billigsten ist. Eine frische Route zu eröffnen kostet dabei nur die Depot-Stichfahrt,
weil die **Fixkosten des Fahrzeugs während der Insertion unsichtbar** sind — jsprits
`FIXED_COST_PARAM` ist per Default 0, und der Fixkosten-Zweig in
`JobInsertionCostsCalculatorBuilder.build()` ist in jsprit 1.8 auskommentiert. Die *Zielfunktion*
berechnet `vehicleCostParams.fix` je Route korrekt, bewertet aber nur fertige Lösungen.
Ruin-and-Recreate kann den Anfangsfehler nicht heilen: eine halb geleerte Tour zahlt ihre volle
Tagespauschale weiter, jeder Zwischenzustand ist also schlechter und wird verworfen. Das ist die
Kehrseite von §2.33 Punkt 2 — dort steht „Touren zusammenlegen lohnt", hier steht, dass der
Optimierer es nicht getan hat.

**Messung, volle Lausitz-LMD-Route, 7 Carrier, 3.123 Deliveries, `jspritIter=100`, identische
Inputs incl. Service-Area-Clip, gegen `DRT_BASELINE_13052025_basew21_iter150_jsprit100`:**

| | vorher (`BEST`) | nachher (`REGRET`) | Δ |
|---|---|---|---|
| Touren | 52 | **41** | **−11 (−21,2 %)** |
| Distanz (plan-basiert) | 3.002,4 km | 1.984,5 km | **−33,9 %** |
| Kosten (Fix + Distanz) | 9.502,17 € | 7.797,24 € | −17,9 % |
| Arbeitsstunden | 289,7 h | 263,2 h | −9,1 % |
| Schichtnutzung | 79,6 % | **91,7 %** | |
| ungenutzte Fahrzeugtage | 10,61 | 3,40 | |
| Touren an der 7-h-Grenze | 11 | 26 | |
| Anteil `ct_cep_size_s` | 31/52 (60 %) | **5/41 (12 %)** | |

Pakete und Stops sind je Carrier auf beiden Seiten identisch, `unassignedJobs=0` überall — die
Ersparnis ist keine ausgelassene Arbeit. Kleine Carrier ändern sich kaum (fedex 2→2, ups 3→3),
die großen stark (amazon 11→8, hermes 7→5, dhl 19→15).

**Das ist Bias, nicht Rauschen, und widerspricht §2.1/§2.2 nicht.** Die Fahrzeugzahl konvergierte
stabil — nur auf einen systematisch zu hohen Wert. Die Distanzänderung (−33,9 %) liegt beim
Fünffachen des dort dokumentierten jsprit-Rauschbodens von 6,5 % auf der Fahrleistung.

**Was ausgeschlossen wurde** (Zehn-Arm-Probe auf Carrier `dpd`, 408 Services, je einvariabel):
- **Fahrzeugkosten sind nicht die Ursache.** Bei Kapazität 100 / 165 / 230 ergeben sich *immer* 5
  Touren; `ct_cep_size_s` teurer zu machen ändert nichts an der Tourenzahl. Der kleine Van ist
  innerhalb einer 5-Touren-Struktur die korrekte, billigste Wahl — er war Symptom, nicht Ursache.
- **`FIXED_COST_PARAM` ist nicht der Hebel.** Auf 1.0 gesetzt: 5 Touren bleiben 5, −0,3 % Gesamt.
  `IncreasingAbsoluteFixedCosts` bepreist die Fixkosten des *eingesetzten* Fahrzeugs, bestraft also
  das Upgrade auf den größeren Van, während der Gewinn erst nach dem Zusammenlegen anfällt.
- **Die Ruin-Größe ist nicht die Ursache.** HAGRIDs Anteile (radial 48, random 81 Jobs bei 408) sind
  nicht kleiner, sondern **größer** als jsprits eigene, hart gedeckelte Defaults (20–50 / 70). Alle
  Ruins über die Deckel hinaus vergrößert (radial 122, random 163, incl. `WORST_*`/`CLUSTER_*`, die
  HAGRID nicht überschreibt und die die höchstgewichteten Strategien sind): **Tourenzahl bleibt 5.**

**Laufzeit: +9,2 %, nicht 0.** Gepaarte Messung 2026-08-12 (beide Arme **gleichzeitig** gestartet,
leere Maschine, identische Inputs/`-Xmx`/Seed, einzige Code-Differenz die eine `CONSTRUCTION`-Zeile
gegen `git HEAD`, im Bytecode gegengeprüft):

| | Wall | jsprit | s/Tour | s/km |
|---|---|---|---|---|
| `BEST` | 11.240 s (187,3 min) | 11.071 s | 212,9 | 3,69 |
| `REGRET` | 12.274 s (204,6 min) | 12.100 s | 295,1 | 6,10 |
| Δ | **+9,2 %** | +9,3 % | +38,6 % | +65,4 % |

**Die zuerst hier notierte Aussage „Laufzeit ist kein Argument" war eine Übertragung von einem
Carrier auf sieben und ist falsch.** Auf `dpd` mit reinem M-Van-Menü war `REGRET` 22 % schneller
(722 s gegen 931 s) — auf der vollen Route ist es 9 % langsamer. Je Ergebnis-Einheit ist der
Abstand größer, weil `REGRET` länger rechnet *und* weniger Touren/km erzeugt. +17 min je
Baseline-Arm gegen −21 % Fahrzeuge und −34 % Fahrleistung bleibt ein guter Tausch, ist aber ein
Tausch und keine Gratisverbesserung. Kein Arm bricht früh ab (beide 100/100 Iterationen), der
Unterschied ist also Kosten pro Iteration, nicht Konvergenzgeschwindigkeit.

**Zwei Validierungen, die die Tabelle oben tragen:** (a) der `BEST`-Arm reproduziert die
Produktions-Baseline `basew21` **exakt** — 52 Touren, 3.002,4 km, 9.502,17 €, gleicher Typenmix je
Carrier —, die Gegenüberstellung ist also kein Harness-Artefakt; (b) der `REGRET`-Arm liefert in
zwei Läufen sechs Stunden auseinander und unter verschiedener Maschinenlast identische Zahlen
(41 / 1.984,5 km / 7.797,24 €), die Richtung ist also nicht Suchrauschen.

**Konsequenz für bestehende Läufe.** Alle vor dem 2026-08-11 geplanten Touren tragen die zu hohe
Tourenzahl. Betroffen: die **Lausitz-Baseline** und **1d Modular** (`runModular` bindet dieselbe
Methode); **1c** rechnet selbst kein jsprit (Pakete fahren auf der DRT-Flotte), seine
Vergleichsbasis aber schon. Ebenso der komplette **Hannover-Sweep cap 30→400** — und dort mit
zusätzlicher Wucht, weil dessen Kostenkurve laut §2.33 der *Tourenzahl* folgt, also genau der
Größe, die hier um ein Fünftel falsch war. Der Arbeitszeit-/Kapazitäts-Crossover bei ~170 (§2.33)
ist neu zu vermessen, nicht fortzuschreiben.

**Nachtrag 2026-09-30 — der Hannover-Teil trägt nicht (→ §2.77).** `BEST_INSERTION` saß nur in
`configureAlgorithm` und baute in Hannover damit nur die Step-A-Startlösung (`jsprit=1`). Die
gefahrenen Touren des Sweeps plant `CarrierVehicleReRouter` in der Schleife von Grund auf neu, mit
jsprits Default `REGRET_INSERTION` (an `160v2` belegt). Der ~170-Crossover ist aus diesem Grund
nicht neu zu vermessen. Betroffen bleiben Lausitz-Baseline und 1d.

**Offen:** Seed-Fächer auf dem Fix (Einzellauf, jsprit-Default-Seed) — die Richtung ist weit
außerhalb des Rauschbodens, die exakte Höhe nicht abgesichert. `FAST_REGRET` steht weiter auf
`false` (= jsprit-Default) und ist der nächste Kandidat.

**Reproduktion:** `LausitzFreightPreprocessor.run` mit `hagrid-input/lausitz`, Vergleich
plan-gegen-plan aus beiden `*carriers.xml` (Kosten aus der Fahrzeugtypen-Tabelle neu gerechnet, weil
die Java-Kostenattribute laut §2.33 Punkt 4 unvollständig sind). Gepinnt durch
`JspritConstructionHeuristicTest` (48 dauergebundene Stops: 4 Touren mit `REGRET`, 5 mit `BEST`;
mutationsgeprüft). Teilergebnis zum BACKLOG-Item „jsprit-Upgrade 1.8 → 2.x": Spike-Frage (i) ist
positiv beantwortet — 1.8 genügt, der `[L]`-Fork-Port ist dafür nicht nötig.

**Nebenbefund, nicht untersucht:** plan-basierte Distanz 3.002,4 km gegen 3.724,3 km in
`analysis/freight/TimeDistance_perVehicleType.tsv` (event-basiert, nach `LmdTourRetimer`-Reroute)
— 19 %, deutlich mehr als die 4,6 % aus §2.33 Punkt 5, aber ein anderes Messpaar.

### 2.49 Stem % im Java-Dashboard: nur der Hinweg, und Zähler/Nenner auf verschiedenen Basen

`trägt` · entdeckt 2026-08-28 beim Gegenlesen eines Papersatzes. Betrifft die Spalte **Stem %**
der Routing-Efficiency-Tabelle in `DashboardGenerator` — also die Zahl, aus der die
Hannover-Kapazitätsstudie ihre Anfahrtsanteile zitiert.

**Zwei Defekte in einer Kennzahl.**

1. **Nur das erste Leg.** Gezählt wurde `t.legs().getFirst()`, also Depot → erster Stopp. Der
   Rückweg vom letzten Stopp zum Depot fiel raus. Der Spalten-Tooltip nannte die Zahl trotzdem
   „dead mileage" — als Leerfahrtanteil war sie damit zu niedrig, als Anfahrtsanteil korrekt.
2. **Gemischte Distanzbasis.** Der Zähler kam aus den *geplanten* Routen-Links des Carrier-Plans,
   der Nenner (`evtTourKm`) aus den *gefahrenen* Link-Leave-Events. §2.33 dokumentiert zwischen
   Plan- und Ausführungsdistanz eine systematische Lücke von ~4,6 % mit ungeklärtem Mechanismus;
   die ging ungeprüft in jeden Prozentwert ein.

**Behoben 2026-08-28** (User-Entscheidung): beide Depot-Legs, Zähler *und* Nenner aus denselben
Event-Visits und denselben Netzwerk-Linklängen. Die Berechnung liegt jetzt in
`precomputeEventMaps()`, sodass Provider-Tabelle, TOTAL-Zeile und Fahrzeug-Blob dieselbe Zahl
benutzen; der planbasierte Pfad ist entfernt.

**Einschränkung, bewusst in Kauf genommen.** Bereits gefahrene Runs werden **nicht** neu erzeugt —
alle vorhandenen Dashboards tragen weiter die alte Definition. Alte und neue Boards sind
maschinell unterscheidbar: der `ROUT_EFF`-Blob eines neuen Boards führt zusätzlich `stemInPct` und
`stemOutPct`, ein alter nicht. Wer beide Vintages in eine Zeitreihe mischt, mischt zwei
Definitionen.

**Was unter der alten Definition gemessen ist** (v2/v3/v4, je 38 Caps, Σ stem km / Σ km):

| | c = 30 | c = 400 |
|---|---|---|
| netzwerkweit | **37,3 %** (37,1–37,4) | 24,3 % (24,1–24,6) |
| Provider-Maximum (amazon) | **42,1 %** (42,0–42,2) | 28,1 % (27,9–28,2) |

Die im Paperentwurf zitierten **35,0 % / 40,0 %** sind damit zurückgezogen: sie stammen aus der
Zeile **c = 40** des alten Provider-Exports (dort netzwerkweit 34,96 %, amazon 40,0 %), nicht aus
dem niedrigsten Cap. Wer die Zahl als Anfahrtsanteil zitiert, nimmt die Tabelle oben.

**Gemessen 2026-09-29, ohne neue Simulation.** `HAGRIDAnalysisRunner` baut das Board aus Events,
Carriers und Netz eines fertigen Laufs neu. Die 14 v2-Läufe Cap 160–290 liegen auf dem Dev
vollständig vor; neues und altes Board desselben Laufs haben identische km und Fahrzeugzahlen
(Kontrolle), der Unterschied ist allein die Definition (Σ stem km / Σ km, netzwerkweit):

| | alt (nur Hinweg, Plan/Event) | neu: Hinweg | neu: Rückweg | neu: gesamt |
|---|---|---|---|---|
| Spanne über 14 Caps | 24,2–25,8 % | 25,3–27,0 % | 21,9–24,1 % | **47,2–51,0 %** |
| Mittel | 24,7 % | 25,8 % | 22,6 % | 48,4 % |

Zwei Effekte, getrennt messbar: die gemeinsame Event-Basis hebt den Hinweg um **+1,1 bis +1,3 pp**
(das ist die Plan/Ausführungs-Lücke aus §2.33), und der Rückweg bringt noch einmal fast so viel
wie der Hinweg — sein Anteil an der Gesamtzahl liegt bei 46–47 % in jedem Cap. Das
Provider-Maximum verdoppelt sich ebenso (27–31 % → 55–64 %). ⚠️ **Nicht extrapolieren:** gemessen
ist nur v2 bei 160–290; die Paperzahl c=30 (37,3 % alt) ist unter der neuen Definition nicht
gemessen, die Läufe liegen auf dem Sim. Neue Boards unter
`Desktop\Sim_Results\0726\Run1\Dashboards_newstem`; `extract_sweep.py` weist die Definition je
Board aus (`stem_def`) und bricht bei einer Serie ab, die beide mischt.



### 2.51 Ein Pfad von 252 Zeichen tötet einen fertigen Lauf im Shutdown — und die JVM bleibt stehen

`trägt` · gemessen 2026-09-01 auf dem Sim-PC. **Infrastruktur-Defekt, Kosten 34 h Maschinenzeit.**

Zwei unabhängige Defekte, die zusammen einen ganzen Seed-Fächer verschluckt haben.

**(a) Natives SQLite bricht ab Pfadlänge 252.** `DrtZonalWaitTimesAnalyzer.notifyShutdown` schreibt
ein GeoPackage über GeoTools → JDBC → `org.sqlite.core.NativeDB._open`. Per Bisektion auf dem
Sim-PC gemessen, mit dem Treiber aus dem Projekt-Jar:

| Pfadlänge | 240 | 245 | 248 | 250 | **251** | **252** | 255 | 263 |
|---|---|---|---|---|---|---|---|---|
| `sqlite_open` | OK | OK | OK | OK | **OK** | **FAIL** | FAIL | FAIL |

Das ist MAX_PATH 260 minus die 8 Bytes, die SQLite für den Journal-Namen reserviert.
`LongPathsEnabled=1` hilft nur Java, nicht nativem Code — im selben Lauf-Verzeichnis liegen
295-Zeichen-PNGs, die Java anstandslos geschrieben hat. Die erste Fassung des Tests hatte **keine
Trennschärfe** (sie scheiterte bei jeder Länge, auch bei nachweislich funktionierenden) und wurde
erst mit Positivkontrolle brauchbar.

⚠️ **Die bestehenden Tags stehen exakt auf der Kante.** Der Tag steckt im Verzeichnis- *und* im
Dateinamen, jedes Zeichen kostet also zwei:

| Tag | Pfad des `.drt_waitStats_drt_zonal.gpkg` | |
|---|---|---|
| `d1c_dep7_f140_chi600_evensplit` | **251** | das letzte funktionierende Zeichen |
| `d1c_dep7_f140_chi600_evensplit_s1338` | 263 | FAIL |
| `d1c_f140_c600_es_s1338` | 235 | OK |

Ein Zeichen mehr in irgendeinem künftigen Tag — 1c, 1d oder Hannover — und derselbe stille
Shutdown-Crash nach voller Rechenzeit. Der dauerhafte Fix ist ein kürzerer Ausgabe-Root, nicht
kürzere Tags (→ BACKLOG).

✅ **Nachtrag 2026-11-03 — Fix (a) umgesetzt:**

| Punkt | Stand |
|---|---|
| Kürzerer Root | `-Dhagrid.output.root` oder `HAGRID_OUTPUT_ROOT` verlegt die MATSim-Ausgabe. Die Property schlägt die Umgebungsvariable, leer gilt als nicht gesetzt, relativ wird gegen den Pipeline-Root aufgelöst (`HagridPaths.resolveMatsimOutputBase`, Anleitung `runs/README.md`) |
| Startprüfung | `OutputPathGuard`: `len(outputDir) + 1 + len(runId) + len(".drt_waitStats_drt_zonal.gpkg")` gegen **251**, vor jeder Rechenarbeit. `validateAll` prüft alle Szenarien eines Batches, `runSimulation` jedes einzeln |
| Reaktion | Windows: Abbruch mit beiden Längen. Sonst: WARN (die Grenze ist MAX_PATH-bedingt). Längster projizierter Pfad (ITERS-PNG) > 259 ⇒ WARN |
| KPI-Schicht | `run_metadata.json` trägt `hagrid_output_dir` + `input_root`. `analysis/lausitz/kpi/run_paths.py` findet Geschwisterordner darüber (explizit > Metadaten > alte Konvention) |
| Nachweis | `OutputPathGuardTest` reproduziert das Paar 251/263 der Tabelle oben mit synthetischem Präfix, dazu Verdrahtungstest und Mutationsprobe. Der echte Sim-Pfad wurde nicht nachgemessen |

(b) bleibt Sache des Watchers (CPU-Akkumulation, siehe oben).

**(b) Die JVM beendet sich nach dem Absturz nicht.** Die Exception tötete `main`, aber der
`MemoryObserver`-Heartbeat ist ein Non-Daemon-Thread und loggte weiter im Minutentakt — bei
eingefrorenem CPU-Zähler (38.991,6 s in zwei Messungen 30 s auseinander). Also kehrte `cmd /c` nie
zurück, die Kette rückte nie vor, und die drei folgenden Seeds starteten nie.

**Was der Watcher nicht konnte:** beide Liveness-Zweige fragten „läuft ein Prozess?“ — und eine
verkeilte JVM antwortet mit ja. Ersetzt durch **CPU-Akkumulation**: vier aufeinanderfolgende
5-Minuten-Proben mit exakt unverändertem CPU-Zähler töten den Arm (eine gesunde MATSim-JVM zeigt
nie 20 Minuten exakt null CPU), dahinter ein 9-h-Wallclock-Deckel; die Kette läuft danach mit dem
nächsten Seed weiter.

**Datenlage des verlorenen Arms:** alle 150 Iterationen waren fertig, aber `analysis/` und die
Shutdown-CSVs (`shareduse_channel_stats`, DRT-Legs, Vehicle-Stats) fehlen vollständig.
Events/Plans/Trips liegen vor — eine Rekonstruktion daraus stünde aber auf einer ~3 % anderen
Basis als die CSV-gestützten Replikate und wurde deshalb bewusst **nicht** gemacht; der Lauf wurde
verworfen.

---

### 2.73 Repo-Umbau 2026-09-17 ist verhaltensneutral (Belege)

_(Nummerierung: §2.67 bis §2.72 hat die parallele Emissions-Session vergeben (§2.67 committet als
`e26a045`, §2.68–§2.72 beim Umbau noch uncommittet im Arbeitsbaum), daher §2.73.)_

Umbau nach Spec `docs/superpowers/specs/2026-09-17-repo-restructure-design.md`: Modul
`parcel-demand-2-matsim-pipeline` → `hagrid/`, Pakete `hagrid.core/hannover/lausitz`, Inputs
`input/{common,hannover,lausitz}`, Analysen/Runs/Notebooks/Fremdcode in eigene Wurzelordner. Keine
Zerlegung von Klassen, Output-Wurzeln und Konzeptnamen unverändert.

Belege (Dev-PC, Jar jeweils frisch gebaut, Hashes in
`%USERPROFILE%\hagrid-restructure-evidence\{before,after}\hashes.txt`):
- P1 `PrepareLausitzDrtInputs` (`drt_baseline`, f120): fünf `*_drt_*.xml.gz` entpackt sha256-gleich;
  `*_drt_inputs.properties` nach Pfadnormalisierung gleich.
- P2 `drt_baseline`, 2 Iterationen, jsprit 10: `drt_vehicle_stats*.csv`, Carrier-Pläne (u. a.
  `*_lmd_carriers_routed.xml`), `output_events.xml.gz` (entpackt). Über P1+P2 zusammen **94**
  Dateien verglichen: **90** byte-identisch, **1** (`*_drt_inputs.properties`) nur im
  Timestamp-Kommentar verschieden, den Java `Properties.store()` schreibt (nach Herausfiltern der
  `#`-Zeilen identisch), **3** Event-Dateien (`ITERS/it.0`, `ITERS/it.2`, `output_events`) nur in
  der Zeilenreihenfolge verschieden — als Multiset identisch (it.0: 7.995.132 Zeilen beidseitig;
  it.2: 7.988.542 beidseitig; sortierter Diff leer). 90 + 1 + 3 = 94. Ursache der Event-Reihenfolge
  ist `qsim.numberOfThreads = 12` (mit `global.numberOfThreads = 12`,
  `eventsManager.synchronizeOnSimSteps = true`) in der Run-Config: Events verschiedener
  QSim-Threads innerhalb eines Zeitschritts interleaven nichtdeterministisch — ein Bestandsbefund
  der Simulation, keine Folge des Umbaus. Wall-Clock P2: vorher 14:05–17:33, nachher 02:44–04:13.
- P3 Hannover `basecase`, 1 Iteration: **nicht durchgeführt** — geteilte Hannover-Inputs liegen
  nicht auf dem Dev-PC; Nachholen auf dem Sim nach dem Ausrollen (BACKLOG). Die freight/jsprit-Kette
  ist stattdessen durch P2s LMD-Carrier belegt (byte-identische `*_lmd_carriers_routed.xml`) sowie
  durch den Golden-Hash in `LausitzFreightPreprocessorTest` in der Suite.
- Statisch: Pipeline **657** Tests / 0 Fehler / 0 Errors — aufgeschlüsselt **649** vor dem Umbau
  (`1bf707b`) **+ 3** `HagridPathsTest$RootMarkerDetection` **+ 4** `ArchitectureRulesTest`
  **+ 1** `KpiDashboardTriggerTest.scriptFor` = **657**; freight **272** / 0 / 0
  (9 skipped). KPI-Pytests **489** grün (Zahl vor und nach dem Umzug identisch).
  `ArchitectureRulesTest` mit Mutationsprobe (eine verbotene Referenz eingefügt ⇒ Test wird rot).
  `tools/check-run-scripts.ps1`: 0 Befunde über **57** Skripte (`runs/**`,
  `analysis/common/run-monitoring/**`, `tools/**`). Selbsttests der beiden
  PowerShell-Werkzeuge grün (19 ok bzw. 8 ok).

⚠️ **Präzisierung zu „bitidentisch".** Der Begriff gilt in diesem Eintrag und in Befund 4 von
§2.67 (Dev↔Sim) für **CSV-, Plan- und Carrier-Ausgaben**. **Event-Dateien sind es nicht**: unter
mehrthreadiger QSim (`qsim.numberOfThreads = 12`) interleaven Events verschiedener Threads
innerhalb eines Zeitschritts nichtdeterministisch, sie sind nur als **Multimengen** identisch (P2
oben: drei Event-Dateien, sortierter Diff leer, Zeilenzahl beidseitig gleich). Wer einen
Determinismus-Beleg aus §1.5 oder §2.67 zitiert, muss diese Grenze mitzitieren — ein
zeilenweiser Event-Vergleich ist kein gültiger Reproduktionstest.

Eine **bewusste** Verhaltensänderung gibt es: `run_stepA_v2dev.bat` und
`run_stepB_v2dev_batch.bat` referenzierten ein nie gebautes `-shaded.jar` und brachen mit „JAR not
found" ab; sie starten jetzt das echte Jar, laufen also erstmals durch (Spec §11 Pkt 8).

Nebenbefund aus dem Diff: Alte MATSim-XML mit dem Klassennamen
`hagrid.utils.demand.Delivery$ParcelType` verliert das `type`-Attribut beim Einlesen **still** —
MATSims `ObjectAttributesConverter` scheitert an `Class.forName` und verwirft das Attribut, ohne zu
scheitern. `XMLParcelTypeFixer` greift dabei **nicht**: sein Muster sucht den Wert `Mixed`
(`<attribute name="type"[^>]*>Mixed</attribute>`), nicht den veralteten Klassennamen, und sein
Replacement enthält `$ParcelType` — `String.replaceAll` liest `$P` als Gruppenreferenz und wirft
`Illegal group reference`, bevor irgendetwas geschrieben wird (vorbestehender Fehler, BACKLOG). Step-A-
Ausgaben von **vor** dem Umbau wiederzuverwenden — was `resume_sweep.ps1` konstruktionsbedingt tut —
ist deshalb zu vermeiden oder ausdrücklich zu messen. Die Systemproperty `hagrid.pipeline.root`
behält ihren Namen; sie ist im Rewrite-Mapping explizit ausgenommen (Spec §11.11).

Einschränkung: Läufe von vor dem Umbau tragen Pfade des alten Layouts in `run_meta.json`/Logs; die
KPI-Analyse liest sie weiter, weil sie relativ zum Laufordner rechnet (`run_dir.parent.parent`).


**Nachtrag 2026-09-25 — erster End-to-End-Beleg über 250 Iterationen, und die Herkunft des 1d-JAR.**
Die Belege oben stammen aus Tests und Kurzläufen (P2: zwei Iterationen); ein voller paper-tauglicher
Lauf auf dem umgebauten Stand lief bis hierhin nicht. Nachgeholt als Probe `d1d_f130_d30_th02_head`
auf dem Sim (Checkout `HAGRID-head`, e9d81d1, `mvn clean install -DskipTests`, 21.09. 23:49 →
22.09. 12:54, 13:05 h), verglichen gegen den 1d-Referenzlauf `d1d_f130_d30_th02` vom Dev (08.09.),
Spec zeichengleich:

| Artefakt | Ergebnis |
|---|---|
| `analysis/kpis_long.csv`, 211 gemeinsame KPIs | **wertgleich, 0 Abweichungen** (9.156 Fahrten · 6.052/6.052 Pakete · 54/54 Touren · 51.135,7 km) |
| `*.drt_customer_stats_drt.csv`, 252 Zeilen | identisch ohne die Namensspalte (md5 `db823d0dec8f`) |
| `*.drt_vehicle_stats_drt.csv`, 252 Zeilen | identisch (md5 `631cb1f2eafd`) |
| `*.modular_tour_stats.csv`, 41 Zeilen | identisch (md5 `55c7d92f1e16`) |
| Population nach Prepare | `F76FE8A8…` byteidentisch — das neue Input-Layout liefert dieselbe Population |

Das belegt zweierlei. Erstens ist der Umbau **auch über 250 Iterationen** verhaltensneutral, und zwar
für 1d — den Arm mit der meisten umgebauten Mechanik (`hagrid.lausitz.modular`). Zweitens ist der
JAR vom 06.09. 13:55, mit dem die gesamte 1d-Kurve gefahren wurde, **verhaltensgleich zum Stand
e9d81d1**: er stammte aus einem uncommitteten Arbeitsbaum (Commit 8a3e8bb ist erst vom 08.09.) und
existierte nur noch als Kopie auf dem IVS100. Die 1d-Ergebnisse hängen damit an einem Commit statt
an einer Binärdatei; weitere 1d-Läufe werden **gebaut, nicht kopiert**. Nebenbei ist es der erste
1d-Arm, der auf zwei Maschinen (Dev → Sim) dasselbe Ergebnis liefert — für die Baseline war das
belegt (§2.67), für 1d nicht.

⚠️ Zwei Einschränkungen. Der HEAD-Lauf schreibt **16 KPIs mehr** (`kpi_group=environment`:
`*_co2e_ctg`, `*_pm10_total`, `emission_factor_set`). Das ist der **Vintage des KPI-Bauers**, nicht
des Laufs — die Referenz-CSV entstand vor der WTW-Umstellung (§2.71), die Rohausgaben sind identisch.
Wer KPI-CSVs verschiedener Läufe nebeneinanderlegt, vergleicht deshalb möglicherweise zwei
Bauer-Stände; Abhilfe ist ein Neubau der KPIs aus den Rohausgaben, kein Neulauf. Und: `mvn clean
install` **mit** Tests brach auf dem Sim nach 17 min in einem jsprit-Test auf dem vollen Lausitz-Netz
ohne absehbares Ende ab (`-q` verschluckte den Namen); der Beleg oben steht auf `-DskipTests` plus
der Dev-Suite. Welcher Test das ist, ist offen (BACKLOG).

---

### 2.75 Repo-Umbau Teil 3 (2026-09-24/25): Modul nach `hagrid/simulation/`, verhaltensneutral

_(Nummerierung: §2.74 steht uncommittet im Arbeitsbaum der parallelen Emissions-Session im Haupt-Checkout, daher §2.75.)_

Umbau nach Spec `docs/superpowers/specs/2026-09-21-module-folder-design.md`: Maven-Modul `hagrid/` → `hagrid/simulation/`, weil `hagrid/` künftig auch `demand/` als Dachordner trägt.
Unverändert: Klassennamen, -pakete, Jar-Name/-Inhalt, Output-Wurzeln (`hagrid-output`, `hagrid-matsim-output`) und die Systemproperty `hagrid.pipeline.root`.

Belege (Worktree `HAGRID-r3`, Commit `73a8324`):
- Suite aus geleertem `target/`: `hagrid` **660** Tests/0/0/0 (127 Report-Dateien), `external/freight` 272/0/0 (9 skip, 92 Report-Dateien); 657 vor dem Umbau (`2dd4618`) − 1 alter Marker-Test `markerInSubfolderMeansHagrid` + 1 neuer `markerInSubfolderMeansHagridSimulation` + 1 `oldLayoutIsNotDetected` − 1 alter `scriptForResolvesRepoLevelAnalysis` + 3 (`scriptForAbsoluteRoot`, `scriptForRelativeRootFromRepo`, `scriptForDotRootFromModule`) = **660**.
- P1 (`PrepareLausitzDrtInputs`, drt_baseline f120, `-HashOnly`): **6** vergleichbare Hash-Zeilen, nicht 7 — die siebte (`lmd_carriers_routed.xml`) schreibt erst der P2-Jar-Lauf (Spec §6.3 korrigiert); davon 5 byte-identisch, `drt_inputs.properties` in allen 14 Nicht-`#`-Zeilen identisch, Unterschied nur im Zeitstempel-Kommentar.
- Smoke (`run_r3smoke.bat`, drt_baseline f80, maxIter=1, freight=false): exit 0, 14 min 15 s; `ITERS/it.0`, `run_metadata.json`, `kpis_long.csv` (124 Zeilen), `kpi_dashboard.html` (~890 kB) vorhanden; KPI-Trigger löst `build_kpis.py` zwei Ebenen über dem Modul auf.
- Migration (Task 2 Step 8, echte Daten): 130 Dateien (113 migriert + 17 getracktes Skelett), Bytes vorher = nachher, fünf Stichproben `EQUAL`, `result=OK`.
- Pfadlängen (Dev, Task 0): heute 261 Zeichen, nach dem Umbau 272; `LongPathsEnabled=0`. Bei der 273-Zeichen-Probe: Java schreibt und liest 273 Zeichen; PowerShell-Ergebnis unbewiesen (kein Fehler, aber leerer rückgelesener Inhalt); Python scheitert (`FileNotFoundError`).
- Residuum: der Carriers-Writer (`…lmd_carriers_routed.xml`) hat keinen Nach-Umzug-Hash (P2 nicht gelaufen), nur den Golden-Test der Suite; sein Codepfad enthält kein geändertes Pfadliteral.

Ausroll-Regel je Maschine: `git pull` → `migrate-input-layout.ps1` (No-op) → `migrate-module-layout.ps1` (Protokoll: fünf `EQUAL`, `result=OK`) → `mvn -q clean install` → P1-Probe; Rückweg `git checkout <alt>` → `migrate-module-layout.ps1 -Reverse` → `mvn -q clean install`. Nur zwischen Läufen.

### 2.77 Zwei Planungsregime: Lausitz plant die LMD auf Freifluss, Hannover einmal in der Schleife auf Stau

`trägt` · 2026-09-30 · am Code geprüft, an `160v2` belegt. Die Methodennotiz, die D2 im
[Marriage-Plan](superpowers/plans/2026-07-02-lmd-drt-marriage.md) verlangt hatte (§1.1).
**Betrifft jeden Vergleich von LMD-Zahlen zwischen den beiden Studien.**

Die Startlösung entsteht in beiden Studien gleich: offline auf Freifluss.
`NetworkBasedTransportCosts` ohne `setTravelTime` rechnet mit `min(vmax, freespeed)` (Fork,
`NetworkBasedTransportCosts.java:325-331`), die gesetzte 1800-s-Zeitscheibe bleibt damit wirkungslos.
Danach trennen sich die Wege:

| | Lausitz (Baseline, 1d) | Hannover (Sweep) |
|---|---|---|
| Startplan | Preprocessing, `configureAlgorithm` | Step A, `jsprit=1`, `configureAlgorithm` |
| Umplanung im Lauf | keine, nur `KeepSelected` | jeder Carrier **genau einmal**, ab Iteration 25, ≤ 16 je Iteration |
| Reisezeiten der gefahrenen Touren | Freifluss | von MATSim gemessen, 30-min-Scheiben |
| jsprit-Setup der gefahrenen Touren | `configureAlgorithm` (REGRET seit 2026-08-11) | jsprit-Defaults (REGRET, Default-Ruins) + eigene Aktivitätskosten für Verspätung, Warte- und Servicezeit |

Die Hannover-Umplanung sitzt in `CarrierVehicleReRouter` (`STARTOPTIMIZATION = 25`,
`MAXREPLANNINGSIZE = 16`, der Zweig für eine zweite Umplanung ist auskommentiert) und ist in diesen
Punkten seit 2025-09-18 (`cf1ed4a`) unverändert, gilt also für alle Sweep-Läufe.

**Die Stau-Zeiten sind eine Momentaufnahme, kein laufendes Signal.** `ZoneBasedTransportCosts`
legt Zeit und Distanz je (von, nach, Zeitscheibe, Fahrzeugtyp) in einem statischen
`sharedCostCache` ab, den nichts leert. Jeder Wert stammt aus der Iteration, in der er zuerst
angefragt wurde. Bei 229 Carriern und 16 je Iteration ist die Umplanung frühestens in Iteration 39
durch, danach ändert keine Iteration mehr eine Planzeit. Paare in verschiedenen Zonen ab 1500 m
Luftlinie teilen sich außerdem einen Zonenwert (`zoneThreshold=1500`).

**Beleg an `160v2`** (lokaler Lauf, `output_carriers` gegen die Step-A-Dateien):

| | Step A | Endstand it. 150 |
|---|---|---|
| Carrier mit Schleifen-Umplanung (`jspritIterations` ≥ 100) | 0 von 229 (Step A läuft mit `jsprit=1`) | **229 von 229** (169× 1000, 60× früher abgebrochen) |
| Pläne je Carrier | 1 | 5, alle mit der Tourenzahl des gewählten |
| Touren gesamt | 863 | **882** |

**Folge 1 — §2.34 erreicht die Hannover-Endtouren nicht.** jsprit-core 1.8 setzt
`REGRET_INSERTION` als Default (`Jsprit.java:238`), und `CarrierVehicleReRouter` überschreibt ihn
nicht. Die ~21 % zu vielen Touren aus §2.34 gelten für Lausitz, nicht für den Sweep (Nachtrag dort).
Der gleichlautende Vorbehalt im README der EWGT26-Auswertung (`0326_EWGT26/Analysis_v2_v3_v4`) ist
damit hinfällig, dort aber noch nicht geändert.

**Folge 2 — LMD-Zahlen der beiden Studien stammen aus verschiedenen Regimen.** Touren, km und
Tourdauern sind zwischen Lausitz und Hannover nur mit dieser Einschränkung nebeneinander zu stellen:
Freifluss, einmal, HAGRID-Setup gegen Stau-Momentaufnahme, in der Schleife, jsprit-Defaults.

**Folge 3 — wo der Freifluss in Lausitz schon gebissen hat:** §2.58. Die 1d-Disposition lag
912–3.243 s unter der gerouteten Tourdauer, Freifluss auf dem Autonetz war eine von drei Ursachen.
Für die Baseline ist die Soll-Ist-Differenz der Tourdauer nicht beziffert.

Nebenbei zu §3.8: die 1000 Hannover-Iterationen laufen im Thread-Pool von `CarrierVehicleReRouter`
(alle Kerne), nicht im Step-A-`Router`. „Hannover parallelisiert, Lausitz nicht" bleibt richtig.

Perspektive, Lausitz auf das Hannover-Schema umzustellen: BACKLOG, Punkt Case-Study-Area.

### 2.78 Was jsprit im Hannover-Sweep optimiert: Fix + Distanz, harte Zeitfenster, U-Turn nur in der Startlösung

`trägt` · 2026-10-23 · am Sweep-Commit `019fd5f` und an den jsprit-1.8-Quellen geprüft. Anlass:
CVRPTW-Formulierung im EWGT26-Paper (Abschnitt 2.2). Gilt für die gefahrenen Touren (§2.77).

| Baustein | Code | Folge für eine Modellformulierung |
|---|---|---|
| Zielfunktion | jsprit-Default: Fixkosten je Route (`Jsprit.java:768`) + Transport- + Aktivitätskosten; `ct_cep_*`: 189,15 €/Tag fix, 3,864e-4 €/m, `costsPerSecond=0` | Fix + Distanz; Fahrzeit hat Gewicht 0 |
| Zeitfenster | `VehicleDependentTimeWindowConstraints` ist hart; Hannover einheitlich 8–20 Uhr | a_i ≤ w_ik ≤ b_i hart; die Verspätungskosten (5/s) in den Aktivitätskosten des Re-Routers greifen im Plan nie |
| Warten | `costsPerSecondWaiting=10` geht in die Aktivitätskosten | Häufigkeit nicht ausgezählt |
| U-Turn | `UTurnSoftConstraint` (eine Kante zwischen Stopps auf gegenläufigen Links, Strafe 1,0) nur in `configureAlgorithm` = Step A mit `jsprit=1`; `CarrierVehicleReRouter` plant ohne sie und ohne Startlösung neu | wirkt nicht auf die gefahrenen Touren; U-Turns und Verspätung bestraft nur das MATSim-Scoring der Ausführung (`uTurnCount`, `costTimeWindowPenalty`) |
| Flotte | `FleetSize.INFINITE` | 𝒦 groß genug, Leerroute (0, n+1) |

⚠️ **Nachtrag 2026-11-03 (Code, `85a009d`):** Die Strafe wirkt jetzt auch im Re-Router, also auf
die gefahrenen Touren. Weg: `HAGRIDSimulationModule` → `ReplanningStrategies` →
`CarrierVehicleReRouter.buildConstraintManager` → `UTurnSoftConstraint`, gleiche Regel wie Step A
(Netz ≠ null und Strafe > 0), Default weiter 1,0. Step A schreibt seinen Wert als Carrier-Attribut
`uTurnPenaltyStepA`; der Sim-Lauf warnt bei Abweichung vom Runner-Schlüssel `uTurnPenalty`.
**Hannover-Läufe ab diesem Stand nicht mit v2–v4 mischen.**

| Ort | Was als U-Turn zählt |
|---|---|
| jsprit (Step A, Re-Router) | zwei aufeinanderfolgende Stopps auf gegenläufigen Kanten |
| MATSim-Scoring (`uTurnCount`) | jede Kehrtwende in der Linkfolge der gefahrenen Route |

jsprit sieht also nur einen Teil dessen, was das Scoring bestraft (User 2026-11-03: reicht, Ziel
ist weniger Wendemanöver, kein Verbot). Nicht umgesetzt: Die Linkfolge liegt in
`ZoneBasedTransportCosts.computeAndCacheTransportData` ohnehin vor, ein U-Turn-Zähler im
Cache-Eintrag wäre fast kostenlos; über der Euklid-Schwelle ist der Cache aber je Zonenpaar
geschlüsselt, die Zahl wäre dort nur näherungsweise. Strafhöhe 1,0 ≙ ~2,6 km Umweg, nie kalibriert.

### 2.79 Kapazität/Arbeitszeit-Schnittpunkt (~170): robust bis zur 7,0-h-Planungsgrenze, darüber nicht

`trägt` · 2026-10-27 · v2–v4 (114 Läufe), Anteile inklusiv, Logistik-Fits wie
`build_paper_analysis.py`. Kontrolle 7,0 h / 90 % reproduziert `kpi_v2_v3_v4.csv` (|Δ| < 1e-4 pp)
und die Fit-Parameter exakt. Reproduktion: `analysis/hannover/sweep/transition_robustness.py`.

| Schwellen | Schnitt Fit | Schnitt Rohdaten | v2/v3/v4 einzeln | Zeitanteil-Decke L |
|---|---|---|---|---|
| 6,5 h / 85 % | 168,3 | 171,5 | 167,9–168,7 | 74 % |
| **7,0 h / 90 %** (Paper) | **170,1** | 172,8 | 169,6–170,7 | 70 % |
| 7,5 h / 95 % | 179,7 | 181,8 | 179,3–180,3 | 35 % |
| 8,0 h / 100 % (≥ cap) | 216,7 | 194,3 | 216,5–216,8 | 9 % |

Bei 6,5–7,0 h × 85–95 % liegt der Schnitt zwischen 158 und 175, also in der berichteten Zone
144–200. Die beiden Schwellen ziehen gegenläufig, unterhalb von 7,0 h etwa gleich stark, darüber
dominiert die Zeitschwelle. **Grund für den Bruch über 7,0 h:** Step A und Umplanung planen hart mit
7,0 h (`HAGRIDRouterUtils.MAXROUTEDURATION`, `CarrierVehicleReRouter.MAXROUTEDURATIONHOUR`,
Sweep-Commit `019fd5f`). Realisiert enden 62 % der
Touren bei c ≥ 250 zwischen 7,0 und 8,0 h. Eine Schwelle darüber misst Stau-Überzug, nicht die
Bindung. Bei 8,0 h ist der Zeitanteil nicht monoton (max. 12 % bei c=250, 6 % bei c=400), der
Logistik-Fit trägt dort nicht. 100 % nur als `≥ cap`, mit `>` ist der Kapazitätsanteil null.
Paper-Satz „threshold defined at 10 % below the respective maximum“ stimmt nur für die Kapazität,
7,0 h ist die Planungsgrenze selbst.


### 2.80 Bekannte Befunde aus dem Backlog (2026-11-17 hierher verschoben)

`offen/Limitation` · gesammelt beim Aufräumen des BACKLOG; die Arbeitspunkte selbst stehen dort
weiter, hier nur die Messwerte, die nirgends sonst standen.

- **Rebalancing holt freie Fahrzeuge nicht in den Kern** (Baseline `b120rgs` s1337). Wartezeit mit
  Start im Kern Hoyerswerda 13,2 min, im Umland 10,1 min, in Baseline, 1c f140 und 1d f130 gleich.
  8–18 Uhr stehen leere Fahrzeuge 225 Fz-h im Umland, 1 Fz-h im Kern (53 % der Einstiege), davon
  ~79 Fz-h am Startlink Spreetal. Die Flotte startet zu je 17 an den 7 Depots (nur hoy_sued und
  hoy_nord liegen im Kern), `idleVehiclesReturnToDepots=false`, Rebalancing `minCostFlow`
  (2-km-Zellen, `EstimatedDemand`, α=1, β=0, `PreviousIterationDemand`, Takt 1800 s,
  `minServiceTime` 3600 s). Karten und Punkttabellen:
  `Dokumente\Research\Paper\0726_CityLogistics27\Auswertung\isomaps\`.
- **ArbZG-Zulässigkeit der DRT-Schichten.** Fahrzeuge sind im Mittel 16,1 h aktiv (max 20,7 h), also
  über dem 10-h-Maximum, mindestens zwei Fahrer je Fahrzeug und Tag. C bepreist Stunden, nicht
  Schichten: freier Wechsel ohne Mindestschicht und ohne bezahlte Übergabe
  (`cost_drivers_per_vehicle_min` weist das aus). LMD ist unkritisch (Touren 6,0 h ⌀, 7,06 h max).
  `max_daily_working_hours_legal` steht deshalb auf `REVIEW`.
- **Hannover-Sweep: Tourenzahl im Plan ≠ Tourenzahl auf dem Board.** Der gewählte Plan in
  `output_carriers` hat bei 290v2 679 Touren / 97.557 Pakete, das Board 661 / 97.423; bei 160v2 749
  gegen 738. Ist das systematisch, liegt die Fahrzeug-KPI des Sweeps 1,5–2,6 % zu niedrig.
  Ursache nicht geklärt. Plan-Extrakt: `analysis/capacity-explorer/spike/plans.py` (ungetrackt).
- **DRT-Tests prüfen auf einem anderen Netz als die Läufe.** `DrtNetworkPreparer` wird in Produktion
  nicht aufgerufen, vier Testklassen bauen damit ihr Netz (`DrtBaselineIntegrationTest`,
  `SharedUseDispatchTest`, `SharedUseRebalTest`, `DrtNetworkPreparerTest`). Produktiv läuft
  `PrepareNetwork.prepareDrtNetwork` (`LausitzDrtPreprocessor`) mit anderer Semantik.
- **1d: nach einer Splice-Ablehnung kein Ausweichfahrzeug** (externes Review 2026-10-02, Punkt 9).
  `ModularTourDispatcher` versucht je Takt nur das euklidisch nächste freie Fahrzeug; lehnt der
  Splicer ab, wartet die Tour auf den nächsten Takt. Über 33 lokale 1d-Läufe:
  `tours_rejected_at_splice` = 0 außer `d1d_f120_d30_s3337` (1) und `poc1d` (5). Ein Fix ändert die
  Dispatch-Dynamik; die vorhandenen 1d-Läufe wären danach nicht mehr vergleichbar.
- **1d-Testcode: drei bewusst aufgeschobene Schwächen.** Fixture-Duplikation über fünf
  Modular-Testdateien, Namensdrift `link()` / `fixtureLink()`, und
  `ModularKpiHandler.logConservationViolationIfAny` mit 13 positionalen `long`-Parametern. Der
  dritte Punkt ist der heikelste: Eine Vertauschung korrumpiert den Stolperdraht, der (Design D7)
  die einzige Absicherung der Fracht-Buchhaltung ist.
- **LMD-Jitter: `ct_cep_size_s` bekommt per Durchfall die 15-Min-Sigma des „m“-Zweigs**
  (`LmdCarrierBuilder.jitterSigmaMinutes`). Ändert Abfahrtszeiten und damit Touren, deshalb nicht
  mit der Doku mitgezogen. Der Van-Mix ist außerdem seed-instabil bei konstanter Tourenzahl (§2.1).
- **Kleine Faktor-Lücken (Emissionen):** `_l`-Van nie als HDT „Rigid ≤7,5 t“ gegengerechnet;
  Midi-Bus als Alternativsubstitution für die DRT-Flotte nicht gerechnet.

⚠️ **Nachtrag v2 (2026-11-24, Lausitz-v2-Update, Branch `lausitz-v2`):**
- **Rebalancing:** In der Zeile oben steht „α=1, β=0“, als wären die Koeffizienten wirkungslos
  (so sagte es der Code-Kommentar). **Das ist falsch** (Codex 18.11., am MATSim-2025.0-JAR geprüft):
  `MinCostFlowRebalancingStrategy` rechnet `floor(α · Ziel + β)` auch auf den ersetzten
  Zielrechner, für die Tagesziele wie für die abendlichen Depotziele; der Default ist `NaN`.
  α = 1, β = 0 lassen die Ziele unverändert und bleiben gesetzt. Kommentar korrigiert
  (`DrtConfigComposer.java:124-133`). Die Diagnose „Kern leer“ gilt bei v1-Nachfrage; bei
  v2-Nachfrage ist sie weg, übrig bleibt Spreetal (§2.87).
- **Testnetz:** behoben (A3, `e6803f8`): Die vier Testklassen bauen ihr Netz jetzt über den
  Produktionspfad `PrepareNetwork.prepareDrtNetwork`.
- **1d ohne Ausweichfahrzeug:** in v2 hinter dem Schalter `modularDispatch=v2` behoben (§2.90). Die
  Zahl `tours_rejected_at_splice` oben zählt nur die letzte Iteration; je Iteration waren es
  0,5–2,5 (Audit MOD-01).
- **LMD-Jitter:** `s` = 15 min ist in v2 explizit zugeordnet (B11), ohne Verhaltensänderung
  (Carrier-Datei bytegleich).
- **1d-Testcode:** behoben (Code-Hygiene H4, `7cc623b`): Die Erhaltungsprüfung nimmt jetzt einen `record`
  (`ModularKpiHandler.ConservationCounters`, Aufbau nur über benannte Setter) und nennt im Fehlerlog
  jeden Zähler mit Wert; gemeinsame 1d-Fixtures in `ModularTestFixtures`, `fixtureLink()` einheitlich.
- **ArbZG-Parameter:** `max_daily_working_hours_legal` in `cost_parameters.csv` steht auf `SET` (User-Entscheidung 2026-11-25, Code-Hygiene H5, `6d542d1`; die übrigen H5-Commits `e70d821`, `6f76e5d` betreffen nur Startskripte und ihre Prüfung): Konvention festgeschrieben (Stunden bepreist, mind. zwei Fahrer je Fahrzeug, freier Wechsel ohne Mindestschicht und ohne bezahlte Übergabe), kein Schichtmodell; Wert 10 h und alle KPI unverändert, die KPI-Schicht verzweigt nicht auf `status`.
- **Hauptlog-Ort (Code-Hygiene H1, `2af6833`):** Das Hauptlog folgt jetzt `-Dhagrid.log.dir` bzw.
  `HAGRID_OUTPUT_ROOT`; scheitert das Anlegen des Ordners, steht das mit Pfad und Ursache auf stderr.
  Mit nur `HAGRID_OUTPUT_ROOT` (ohne `-Dhagrid.log.dir`) landet es unter `<root>/logs`; alle
  Startskripte setzen das `-D`-Flag. **Das Hauptlog `hagrid-output\logs\run_hagrid.log` wird über
  Läufe hinweg fortgeschrieben, nicht je Lauf neu angelegt** (HS-Smokes: 70 MB); Zeilen eines Laufs
  über die Run-Id herausfiltern, die Datei bei Bedarf von Hand rotieren. Die Logs im Laufordner
  (`logfile.log`, `logfileWarningsErrors.log`) sind davon unberührt.

## 3 · Zurückgezogene Befunde

Chronologisch nach Zurückziehung. Format: **was geglaubt wurde → was gemessen wurde → was bleibt.**

### 3.2 „Der +22-%-Ankerabstand ist ein Transferfehler, Ursache = EFH-Term"

`zurückgezogen` · 2026-07-27 (B7 → B8)

**Geglaubt:** die räumliche Verteilung der Lausitz-Nachfrage ist belegt, nur das *Niveau* liegt
~22 % über dem einzigen externen Anker (BIEK-Kompendium 2021: Sachsen 43 vs. Niedersachsen 47
Sdg./Einw./Jahr). Ursache isoliert auf den EFH-Term (28,3 % statt 14,8 % Anteil am Total) —
**nicht** Demografie (−2…−3 %), **nicht** Einkommen (VGR 2023: verfügbares Einkommen je
Einwohner Bautzen/Region Hannover = 0,990), **nicht** das Dichte-Regime. Antwort darauf war ein
extern erzwungenes Zwei-Run-Band auf ×0,819.
**Gemessen (B7):** der EFH-Term ist gegen Zensus-2022-Gebäudedaten **falsch**.
`PANDA/data_loader.py:615` schickt jedes `building=yes` ohne `building:levels` per
`fillna(2) <= 2` in die EFH-Klasse (und es kann nie MFH werden). Dieser Fallback trägt in
Hannover 73,6 %, in der Lausitz **92,5 %** der EFH-Fläche, weil dort 91,8 % statt 57,8 % der
Wohngebäude untypisiert sind. Folge: **44,8 %** der Lausitzer OSM-„Wohn"-Geschossfläche liegen in
Zellen mit **null** gemeldeten Wohnungen (Hannover 28,3 %) — Scheunen und Nebengebäude,
abgerechnet mit dem größten B2C-Koeffizienten.
**Gemessen (B8):** es war **auch ein Modellfehler**, nicht nur ein Transferfehler — und der
Fehler saß in der **Fläche selbst**, nicht im Split (§1.3).
**Es bleibt:** der Ankerabstand fällt von +22,2 % auf **+0,9 %**. Das Band ist damit keine
Korrektur einer bekannten Verzerrung mehr, sondern Restunsicherheit um ein verankertes
Zentralniveau → symmetrisch, drei Arme (§1.3). Schöner Konsistenzbefund: das neue Central (6.024)
liegt fast auf dem alten, extern erzwungenen Low-Arm (5.946 gemessen) — was vorher eine
Setzung war, kommt jetzt aus den Daten.
Reproduktion: `python -u studies/run_efh_validation.py`, Details `PANDA/docs/transferability.md`
→ B7/B8.

**Nachtrag 2026-07-29 (B10): auch die *Richtung* der Strukturaussage war falsch, nicht nur ihre
Größe.** Die Termzerlegung oben stammt aus dem OSM-Prädiktor. Auf Zensus-Flächen hat die Lausitz
pro Kopf **weniger** EFH- (0,79× statt 2,16×) und **mehr** MFH-Fläche (1,12× statt 0,70×) als die
Region Hannover, und der EFH-Term trägt dort **31,4 %** gegen **37,1 %** in Hannover — er
über-trägt also nicht mehr, sondern unter-trägt. Für Hoyerswerda (Plattenbaustadt; EFH-Anteil der
Wohnfläche 0,41 statt OSM-seitig 0,82) ist das die plausible Beschreibung. Damit entfällt auch das
Erklärbild „in Hannover heißt EFH-lastig *wohlhabender Vorort*, in Hoyerswerda *Dorf*" — es
beschrieb einen Datenfehler, keine Siedlungsstruktur.

### 3.7 „Das Wohnstruktur-Signal ist über Carrier-Grenzen übertragbar (+21 % Skill auf Hermes)"

`zurückgezogen` · 2026-07-29 (B10)

**Geglaubt** (2026-07-24, OSM-Prädiktor): der auf den LSP gefittete B2C-Teil (Einwohner + EFH/MFH)
sagt die räumliche Verteilung eines **nie gefitteten** zweiten Carriers (Hermes, ~rein B2C)
**+21 % besser** vorher als eine reine Bevölkerungsbasis (P(Skill > 0) ≈ 0,83). Gelesen als Beleg,
dass das Siedlungsstruktur-Signal echt und übertragbar ist und kein LSP-Artefakt.

**Gemessen** (2026-07-29, Zensus-Prädiktor): Skill **−3,5**, 95-%-KI **[−62 ; +33]**,
P(Skill > 0) = **41 %**. Kein messbarer Vorteil mehr — und zwar in *keine* Richtung, das KI
umschließt die Null breit. Plausibler Mechanismus: die Zensus-Netto-Wohnfläche korreliert
deutlich stärker mit der Einwohnerzahl als die alte OSM-Bruttofläche, deren
`building=yes`-Fallback gerade *nicht* bevölkerungsproportional war — es bleibt weniger Signal,
das **zusätzlich** zur Bevölkerung etwas erklärt.

**Es bleibt:** (a) die Decke-Kennzahl ist prädiktorunabhängig und unverändert — die
Pro-Kopf-Muster der beiden Carrier stimmen nur moderat überein (r ≈ 0,31, KI 0,16–0,60), ein
großer Teil des LSP-Residuums ist also echt carrier-spezifisch. (b) Der B2B-Teil überträgt
korrekt **nicht** auf einen reinen B2C-Carrier (−36 % statt vorher −6 %) — der B2C/B2B-Split
trifft eine echte strukturelle Unterscheidung. (c) Die Übertragbarkeit **über den Raum** ist
unberührt und sogar besser belegt (§2.9: Skill-KI ohne Null). Was fehlt, ist der Beleg über
**Carrier**-Grenzen. Für diese Studie ist das kein tragender Baustein — sie überträgt räumlich,
nicht carrierweise —, aber der Satz darf so nicht mehr im Text stehen.

### 3.8 „`jspritIter=1000` kostet ~4 h pro Carrier, also ~20 h je Arm"

`zurückgezogen` · 2026-07-30 (User-Einwand aus der Hannover-Empirie)

**Geglaubt** (§2.2, 2026-07-28): ein Iterations-Hochlauf auf 1000 jsprit-Iterationen kostet ~4 h
pro Carrier und damit ~20 h je Szenario-Arm — deshalb verworfen zugunsten der Multi-Run-Mittelung.
Grundlage: eine nach **2 von 7 Carriern in 5,8 h abgebrochene** Messung, linear hochgerechnet.

**Gemessen** (2026-07-30, vollständige Phasenzerlegung aus dem `base10c`-Log, Tabelle in §2.2):
die jsprit-Phase über **alle 7** Lausitz-Carrier dauert bei `jspritIter=100` **64 min**, @1000
also **höchstens 10,7 h** (obere Schranke — die Iterationsgeduld skaliert mitsamt der
Iterationszahl, s. §2.2) — jedenfalls nicht 20 h. Die alte Zahl entstand durch lineare
Extrapolation vom **größten** Carrier auf alle sieben, bei einem Größenfaktor von 11 zwischen
Nr. 1 (824 Jobs) und Nr. 7 (143 Jobs). Rekonstruktion: Carrier 1 ×10 = 3,7 h (= die „4 h pro
Carrier"), Carrier 1+2 ×10 = 5,6 h (= die abgebrochene 5,8-h-Messung).

**Auslöser der Prüfung:** die Hannover-Sensitivitätsläufe fahren `jsprit=1000` bei **201**
Carriern in ~7 h pro Lauf — mit der alten Zahl unvereinbar. **Zwei Faktoren lösen das auf:**
1. **Hannover parallelisiert, Lausitz nicht.** Der Legacy-`Router` löst Carrier auf Worker-Threads
   (`ThreadingType`, `forkJoinPool.submit(...parallelStream...)`, `Executors.newFixedThreadPool` —
   `Router.java:420,517`); `LausitzFreightPreprocessor.routeWithDurationCap:313` ist eine
   sequenzielle `for`-Schleife auf dem Main-Thread. Das ist vermutlich der größere der beiden
   Faktoren — und es heißt zugleich, dass der parallele Carrier-Pfad **produktiv erprobt** ist
   (201 Carrier, gleiche `NetworkBasedTransportCosts`-Klasse) → BACKLOG-Punkt.
2. **Jobs pro Carrier statt Carrier-Anzahl.** Laufzeit ∝ `jobs^1,4` (§2.2) ⇒ Aufteilen ist billig,
   Poolen teuer. Hannover verteilt ~97.500 Pakete auf 201 kleine Probleme, Lausitz poolt weniger
   Pakete auf 7 regionsweite (2.975 Jobs, davon 824 in einem einzigen). **Dieselbe strukturelle
   Ursache** wie bei der LMD-Abfahrts-Gruppierung (BACKLOG-DONE 2026-07-30) — dort 7 regionsweite
   vs. 187 kleine Carrier.

**Es bleibt:** §2.2 selbst — `jspritIter=100` genügt für km-KPIs nicht (der Rauschboden §2.1 ist
gemessen und davon unberührt). Zurückgezogen ist allein die **Kostenzahl**.

**Annotation 2026-07-30 (Abwägung erledigt, anderes Ergebnis als erwartet):** die Abwägung
Hochlauf ↔ Multi-Run musste gar nicht über Kosten entschieden werden. Die Sonde zeigt, dass 1000
Iterationen die km-Streuung **nicht kollabieren** (7,61 % gegen 6,5 % bei 100, §2.2) — der
Iterations-Hochlauf ist also nicht „zu teuer", sondern **wirkungslos**. Das ersetzt die
zurückgezogene Begründung durch eine stärkere und billiger zu verteidigende. Nebenbei war auch mein
Ersatzwert (≤10,7 h je Arm) zu optimistisch: gemessen ~5,0 h für den größten Carrier **allein**.
**Lehre, zweifach bestätigt:** Extrapolation über ungleichgroße Einheiten nie linear; eine
abgebrochene Messung nie als Kostenzahl zitieren ohne den Abbruch mitzuführen; und wenn eine
Entscheidung an einer Zahl hängt, die nie gemessen wurde, ist die Messung billiger als die
Debatte.
