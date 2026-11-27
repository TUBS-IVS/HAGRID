# HAGRID Methods-Log — Entscheidungen, Limitations, zurückgezogene Befunde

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

### 1.1 Szenario-Architektur

- **1c ist echtes Co-Riding, umgesetzt als Option A** — `trägt` · 2026-07-20
  Pax + Paket *gleichzeitig* an Bord (2D-Kapazität, Spec §4.2/§6.1), nicht Exklusiv-Phase.
  Umsetzung: Dummy-Parcel-Agenten + natives `DvrpLoad`; die Trennung Fracht/Pax passiert nur auf
  **Event-/KPI-Ebene**. Begründung: eine *native* Trennung separater Fracht- von
  Passagieragenten *bei gleichzeitigem* Co-Riding existiert in MATSim nicht (→ §4.3, Option C).
  Konsequenz für KPIs: siehe §2.4.

- **1c-Kapazitäts-Plumbing = native Core-API, kein Fork** — `trägt` · verifiziert 2026-07-24
  `org.matsim.contrib.dvrp.load` in `dvrp:2025.0` (schon auf dem Classpath): `DvrpLoad`/
  `DvrpLoadType`, `IntegersLoad`/`IntegersLoadType` (mehrdimensional → Sitze + Paket-Slots),
  `DvrpLoadFrom{Fleet,Vehicle}`, `DvrpLoadModule`, `DvrpLoadParams`; Request→Load nativ über
  `dvrp.passenger.DvrpLoadFromTrip`. **`PersonsLoadType`/`GoodsLoadType` existieren nicht** —
  die zwei Dimensionen definiert man selbst über `IntegersLoadType`. Verifiziert gegen lokales
  `.m2` `dvrp-2025.0.jar` + GitHub-Tag `2025.0`. (Ersetzt eine frühere Fehlannahme, → §4.3.)

- **1d Kapsel-Tausch = nativer `DefaultDrtCapacityChangeTask`** — `trägt` · 2026-07-27
  Keine neue Dependency. `drt-extensions/services` = Ein-Stopp-Vorlage zum Abschreiben,
  `reconfiguration` = nur `onPrepareSim` — beide ungeeignet für den laufenden Tausch.
  → [1d-Spike](superpowers/notes/2026-07-27-modular-capsule-swap-dvrp-spike.md)

- **Konzeptparameter leben in `HAGRIDSimulationConfig` + Szenario-Konstanten, nicht in einem
  zentralen Config-Objekt** — `trägt` · 2026-07-30 (Design D8, zweimal angewandt)
  `IntegratedScenarioConfig` war als Parameter-Objekt der integrierten Szenarien entworfen
  (Foundations-Plan 2026-06-18, Task 4), hat aber **nie einen Run erreicht**: 1c führte
  `chiThreshold`, 1d `idleThreshold`/`maxTourDurationSeconds` bewusst über
  `HAGRIDSimulationConfig` (+ CLI) und legte die festen Werte nach `Modular` — explizit, um
  doppeltes Config-Plumbing zu vermeiden (D8). Damit standen sieben Parameter zweimal im Code, eine
  gepflegte und eine ungepflegte Quelle; `depotCount=3` war schon sachlich überholt (`DepotNetwork`
  nimmt die Depot-Liste, ein Zählparameter existiert nicht), `b2cLockerShare=0.7` parametrisierte
  ein Phase-2-Feature mit struktureller 0 (§2.10). **Konsequenz 2026-07-30:** Duplikate entfernt,
  Klasse auf den Autonomie-Kern (Design-Spec §4.4) eingedampft und im Javadoc als unverdrahtet
  deklariert. **Kein Zahleneffekt** — die Klasse war produktionstot, keine berichtete Zahl hat je
  aus ihr gelesen. Neue Konzeptparameter gehen künftig denselben Weg.

- **Der Autonomie-Switch ist kein Config-Task** — `trägt` · 2026-07-30 (Befund; Umsetzung vertagt)
  Die vier gekoppelten §4.4-Effekte der Design-Spec landen an **vier verschiedenen Stellen**:
  Speed-Cap = Fahrzeug-`maximumVelocity`; **Autobahn-Ausschluss = mode-restringiertes Netz +
  `MultimodalNetworkCleaner`**, nicht der Speed-Cap (die Spec ist explizit: ein gedeckeltes
  Fahrzeug würde auf dem Autobahn-Link nur kriechen, der Router könnte ihn weiter wählen — dazu die
  Konnektivitätsprüfung, dass Zone und alle Depots ohne Autobahn erreichbar bleiben);
  Roboter-Dwell wirkt in der jsprit-Tourplanung **und** der DRT-Stop-Dauer; die Labour-Abschaltung
  sitzt vollständig in `analysis/lausitz/kpi/economics.py` und fällt damit mit dem Neubau der
  Kostenfunktion zusammen (§2.6). Für die Zahlen: bis der Switch gebaut ist, sind **alle** Läufe
  konventionell — `RunMetadataWriter` schreibt `operation_mode="conventional"` hart, und das ist
  korrekt, kein stiller Fallback. Ein Autonomie-Ergebnis ist bislang **nicht** berichtet worden.
  **Nachtrag 2026-09-28 (am Code geprüft):** der Neubau ist für Lausitz erfolgt (§2.6), die
  Labour-Abschaltung wurde dabei nicht mitgebaut. `economics.py` und `cost_model.py` kennen keinen
  Autonomie-Pfad. Die Parameter stehen nur in `cost_parameters.csv` unter dem Arm
  `autonomy_sensitivity`, den kein Arm-Filter der Headline greift; `autonomy_supervision_ratio`
  ist dort noch `TODO`.

- **χ-Gate ist Detour-only** — `trägt` · 2026-07-27 (Review-Fund F1, kritisch)
  `ChiGateInsertionCostCalculator` zieht die **stoppeigene Dwell-Zeit** vor dem χ-Vergleich ab;
  χ<0 bleibt hart geschlossen. Vorher maß das Gate `totalTimeLoss` *inklusive* der Dwell-Zeit des
  eingefügten Pakets — ein Umweg-Gate, das strukturell mit der **Paketgröße** statt dem Umweg
  korrelierte. Pilotbeweis `suhead600`: δ=0,40, zugestellte Segmente ⌀1,42 vs. verworfene ⌀8,0
  Pakete/Segment. Caveat zur Kennzahl selbst: §2.3.
  **Präzisierung 2026-08-13:** der Abzug lief bis dahin auf der *Summe* beider Insertion-Beine und
  war damit selbst fehlerhaft — die Entscheidung „Detour-only statt Dwell-inklusive" trägt, ihre
  Umsetzung war es nicht → §2.35.

- **Die Lausitz-LMD plant einmal offline auf Freifluss und bleibt eingefroren** — `trägt` ·
  2026-07-02 (D2, [Marriage-Plan](superpowers/plans/2026-07-02-lmd-drt-marriage.md)), Notiz
  nachgetragen 2026-09-30
  jsprit löst jeden Carrier einmal im Preprocessing; im Lauf wählt eine einzige
  `KeepSelected`-Strategie diesen Plan in allen Iterationen wieder
  (`FreightRunComposer.keepSelectedStrategyManager`). Geplant wird auf Freifluss, gefahren im
  Mischverkehr, die Soll-Ist-Differenz der Tourdauer ist also ein Befund und kein Fehler. Hannover
  plant anders (einmal in der Schleife auf Stau) → Gegenüberstellung und Folgen in §2.77.

### 1.2 Parametrisierung

- **Sitz-Basis: Baseline 10 Sitze, Shared-Use 8 Sitze + 20 Paket-Slots** — `trägt` · 2026-07-20 (M1)
  Erzwingt eine Re-Baseline der married-Runs (alte Läufe fahren cap=8). Der
  `DrtInputsFingerprint`-Guard blockiert seitdem stille Kapazitäts-Drift.

- **1d-Konzeptparameter** — `trägt` · 2026-07-27, C4 revidiert 2026-07-28
  Pax-Sperre ab Dispatch (strikt) · Pax-Kapsel 10 Sitze (= M1-Basis) · 7 Depot-Gruppen, nur
  Fahrzeugtyp getauscht · Tour-Cap **3,5 h** als Konzeptparameter + **7,0-h-Kontrollarm**
  (Reversibilitäts-Argument) · Idle-Threshold voll gesweept, Cap 2 Punkte · **Tagesfenster
  07:30–21:00, keine Dispatch-Waves** (Begründung: Pakete kommen nachts im Depot an,
  Tageszustellung zählt, Uhrzeit nicht) · Provider-Interleave mit akzeptiertem 07:16-Surge.
  → [1d-Design](superpowers/specs/2026-07-27-1d-modular-capsule-swap-design.md)

- **Zeitfenster je Sendungstyp: B2B 07:30–17:00, B2C 07:30–20:00** — `trägt` · 2026-07-20 (M5)
  → revidiert 2026-07-29: 21:00-Vereinheitlichung, s. u.

- **Einheitliches Lieferfenster 07:30–21:00 für ALLE DREI Arme** — User-Entscheidung · 2026-07-29,
  auf die Baseline erweitert 2026-07-30 · umgesetzt 2026-07-30
  1d fuhr 07:30–21:00 schon (C4). 1c und die **Baseline** sind nachgezogen; eine einzige Konstante
  (`hagrid.lausitz.DeliveryDay`, vor dem Repo-Umbau `hagrid.integrated.DeliveryDay`) ist jetzt die Quelle für alle drei, weil pro-Szenario-Konstanten
  genau das Auseinanderdriften einladen, das hier aufgefallen ist.
  **Vorher standen drei verschiedene Fenster im Code:**

  | Arm | vorher | jetzt |
  |---|---|---|
  | Baseline (`LmdCarrierBuilder`) | 08:00–20:00 | 07:30–21:00 |
  | 1c Shared-Use (`SharedUse`) | B2B 07:30–**17:00** / B2C 07:30–**20:00** | 07:30–21:00, ohne Typ-Split |
  | 1d Modular (`Modular`) | 07:30–21:00 | unverändert |

  **Warum die Baseline mit muss (Befund 2026-07-30):** die integrierten Szenarien werden *gegen*
  die Baseline gemessen. Ein engeres Baseline-Fenster ist kein neutraler Unterschied — weniger
  Zustellzeit heißt systematisch niedrigere Zustellquote, also wäre ein Teil des
  „Integrationsvorteils" ein Fenster-Artefakt gewesen. Die Entscheidung vom 29.07. nannte nur 1c
  und 1d; die Baseline war eine Lücke, nicht eine bewusste Ausnahme.
  **Annotation 2026-07-31:** die hier prognostizierte Quoten-Verzerrung ist **nicht eingetreten** —
  gemessen ist der Fenster-Effekt auf die Baseline-Zustellquote ≈ 0, das alte Fenster hat jsprit
  nie gebunden (§3.10). Die Entscheidung trägt weiter, aber als Design-Hygiene (ein Versprechen,
  eine Konstante), nicht als Fehlerkorrektur.
  **Limitation, die ins Methods-Kapitel gehört:** 21:00 gilt auch für **B2B**, und ein
  Geschäftsempfänger ist um 21:00 nicht da. Bewusster Tausch — Vergleichbarkeit über die Arme
  schlägt Realismus je Sendungstyp, und 1d hatte diese Eigenschaft konstruktiv schon (sein
  Tagesfenster unterscheidet B2B/B2C nicht). Das Fenster begrenzt den *Servicebeginn*; Stopp und
  Rückfahrt liegen danach, die letzte Zustellung fällt also etwas vor 21:00.
  **Konsequenz für bestehende Läufe:** `chid600`/`chid600i` (1c, alte M5-Fenster), `base10c`
  (Baseline, 08:00–20:00) sowie **alle älteren Baseline-Läufe** sind für Headline-Vergleiche
  **neu zu fahren**. Die 1d-Läufe (`ctrl1d`, `m1d050`) sind nicht betroffen — sie fuhren 21:00
  bereits.
  **Nicht angetastet:** das Hannover-Fenster (`HagridConfig.Routing.deliveryWindowStartHour/EndHour`
  = 8/20). Es ist eine separate Studie; eine Angleichung hätte alle 51 Läufe der
  Kapazitäts-Sensitivität unvergleichbar gemacht.

- **1d Idle-Threshold: operativer Bereich [0,1–0,3], kein Tier-2-Kostengate** — gemessen · 2026-07-31
  θ-Sweep komplett (iter150, fleet120, ein Seed, gepaart auf einer jsprit-Realisierung — §2.17;
  Referenzwerte 6020 Pakete / 127 Touren in jedem Punkt identisch): θ=0,1 → 5894 Pakete (97,9 %),
  363 Fracht-Veh-h, Pax 7488 Rides (−16,6 %) · 0,15 → 4038 (67,1 %), 262 h, 8160 (−9,1 %) ·
  0,2 → 2261 (37,6 %), 153 h, 8545 (−4,8 %) · 0,3 → 551 (9,2 %), 42 h, 8964 (im Band) ·
  0,4 → 9 (0,15 %), 1,3 h · 0,5 → 1 Tour · 1,0 (Kontrolle) → 0. Wartezeit (~704–710 s) und
  Rejections (<0,5 %) sind über die gesamte Kurve **θ-invariant**: der Integrationspreis läuft
  vollständig über Mode-Choice-Nachfrageverlust (§2.25), ~proportional zu den
  Fracht-Fahrzeugstunden. Dispatch fällt quasi-exponentiell; im Intervall [0,1–0,2] ist der
  Trade-off lokal nahezu linear (0,15 liegt auf der Sehne: 67,1 % vs. 67,75 % interpoliert) —
  θ dosiert dort praktisch stufenlos zwischen Paketleistung und Pax-Nachfrage.
  **Konsequenzen:** θ≥0,4 ist de facto pax-only (zweiter Kontrollarm); ein prädiktives
  Tier-2-Kostengate ist für die Headline **nicht nötig** (θ_hist bleibt Backlog-Option);
  Verspätungen 0 und Erhaltungsidentitäten geschlossen in allen Punkten; einziger Sonderwert:
  2 `tours_rejected_at_splice` bei θ=0,15 (alle anderen Punkte 0).
  Läufe: `m1d010/015/020/030/040` + `ctrl1d`/`m1d050` (Sim-PC). Einzelseed-Vorbehalt für
  absolute km-/Stunden-Niveaus bleibt (§2.1/§2.17); Cross-Machine-Demand-Vorbehalt → §2.30.

  **Annotation 2026-08-27 — die Kurvenform überlebt die Depotumstellung nicht.** Gemessen wurde
  sie auf der providergebundenen Depotlage bei Flotte 120 und 127 Touren. Auf der bezirksscharfen
  Stufe (§2.41) bei Flotte 135 und 46 Touren stellt θ=0,15 **alle** 6.052 Pakete zu (46/46 Touren
  disponiert, 0 abgelaufen, 0 am Splicer abgelehnt) statt 67,1 % — die **Paketachse dieser Kurve
  ist damit gegenstandslos**, das Gate bindet dort nicht mehr über Zustellverluste, sondern nur
  noch über die Dispatch-*Geschwindigkeit* (§2.47-Nachbar: 15 der 46 Touren gehen um 07:16 raus,
  die übrigen 31 tröpfeln bis 11:45). Was bleibt, ist [0,1–0,3] als **Suchraum**; wo darin das
  Optimum liegt, ist auf der neuen Stufe **nicht gemessen** — θ=0,15 wurde unbesehen aus der alten
  Kampagne übernommen. Sweep 0,10/0,20 bei f135/iter250 läuft seit 2026-08-27. Die Pax-Prozente
  oben sind zusätzlich gegen den zurückgezogenen Bezugswert `basew21` = 8.973 normiert (§2.48).

- **Joint-Cost-Allokation: marginale Attribution** — `trägt` · 2026-07-20 (M11)
  Paketkosten = akzeptierter `totalTimeLoss` × Fahrzeug-Zeitrate + Zustell-km × km-Rate
  (nutzt die χ-Messung wieder); Pax tragen die Basis-Flottenkosten. Regel ist *vor* den Runs
  fixiert, um Ad-hoc-Wahl zu vermeiden. Gilt unter dem Vorbehalt aus §2.6.
  **Eingeschränkt 2026-09-30 (User):** M11 ist in 1c nur noch eine Seite einer Sensitivität
  (gegen die Massenzurechnung §2.26), in 1d wird physisch getrennt → §1.6.

- **not-at-home beidseitig 100 % konsistent** — `trägt` · 2026-07-20 (M10)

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

### 1.4 Emissionen

- **EMEP/EEA direkt, OHNE MATSim-Emissions-Contrib** — `trägt` · 2026-07-28
  Kontext: das Emissions-Paper ist sekundär (~6 Seiten) und braucht **keine Emissionskarten** →
  die beiden Contrib-Vorteile (link-aufgelöste Karten, HBEFA-Kaltstart-Maschinerie) entfallen;
  beides kann die Python-Pipeline ohnehin selbst. Aufwand ~1–3 Tage statt 1–2 Wochen
  Contrib-Verdrahtung.
  **Methodischer Bonus:** der direkte Weg wendet die COPERT-Kurven auf **Trip-Mittelwerte** an
  (deren Intention), statt sie in HBEFA-Verkehrssituationen zu pressen — die Mapping-Naht
  verschwindet komplett aus den Limitations.
  → [Plan](superpowers/plans/2026-07-28-emissions-emep-eea-tier3.md)

- **Tier 3, voller Schadstoffsatz** — `trägt` · 2026-07-28
  e(v)-Kurven auf Trip-Ø-Geschwindigkeit aus Events (Guidebook-Empfehlung bei vorhandenen vkm +
  Ø-Speed). Kern-KPI **CO₂e**, dazu NOx/PM/CO/VOC/SPN23 (nur CO₂ wirkte methodisch dünn).
  **Faktorquelle:** Appendix 4 zum Guidebook-Kapitel 1.A.3.b.i–iv, Version Okt 2025.
  **Zitat-Caveat (2026-07-28):** der offizielle Werkstitel ist „EMEP/EEA air pollutant emission
  inventory guidebook **2023**"; 2025 ist ein *Update* davon. Die interne Kurzform „Guidebook 2025"
  ist als Provenance eindeutig, in der **Paper-Referenz** muss „Guidebook 2023, Update 2025" stehen.
  Rohdateien + Prüfsummen liegen lokal in `hagrid-input/emissions/` (untracked, `SOURCES.md`).
  Eigenschaften der Quelle: **CO₂ ist keine Tabellenzeile** — kraftstoffbasiert aus der EC-Kurve
  (MJ/km → FC → CO₂, Diesel ~3,17 kg/kg; der Energie-KPI fällt gratis ab). BEV-Zeilen (nur EC)
  existieren für beide Kategorien.

- **Klassenmapping: beide Flotten = N1-III Diesel Euro 7, DPF+SCR** — **überholt durch den
  nächsten Punkt** · 2026-07-28, ersetzt 2026-07-31
  Der LMD-Teil („alle drei Van-Typen ebenfalls N1-III") ist zurückgezogen, siehe unten. Der
  DRT-Teil **trägt weiter** und ist unten nur mit Zahlen unterlegt: „Urban Buses Midi ≤15 t"
  bleibt verworfen (repräsentiert 9–12-t-Midibusse, Kurven enden bei 80 km/h).

- **Klassenmapping Rev. B: alle Fahrzeuge LCV (N1) Euro 7 DPF+SCR, differenziert nach Segment**
  — `trägt` · 2026-07-31
  Kategorie, Kraftstoff, Norm und Nachbehandlung bleiben für alle Fahrzeuge identisch; variiert
  wird ausschließlich das **Segment**, also die methodeneigene Massenklasse:
  `ct_cep_size_s` → **N1-II** (angesetzte Bezugsmasse ~1700 kg), `_m` → **N1-III** (~2000 kg),
  `_l` → **N1-III** (~2400 kg), DRT-Fahrzeug → **N1-III**. Generierte Sweep-Typen
  `ct_cep_<cap>_<tpl>`: Kapa ≤ 120 → N1-II, sonst N1-III.
  **Warum die Änderung:** die Van-Flotte ist real gemischt und der Mix ist ein **jsprit-Ergebnis**,
  keine Konstante ([`LmdCarrierBuilder`](../parcel-demand-2-matsim-pipeline/src/main/java/hagrid/integrated/freight/LmdCarrierBuilder.java) bietet alle Typen bei
  `FleetSize.INFINITE` an). Gemessen 2026-07-31: `base10c` fährt **92,6 %** der Freight-km auf
  `size_s` (56 von 63 Fahrzeugen), `localdepots_stagger` dagegen **100 %** `size_m`. Eine
  Einheitsklasse N1-III überschätzt die Baseline-Freight-Energie um **~39 %** (Flottenintensität
  2,25 statt 3,12 MJ/km) und kann Szenarienrangfolgen kippen.
  **Segmentwirkung**, verifiziert bei 30 km/h (Tourmittel der Läufe: 36 km/h): Energie N1-II
  2,183 vs. N1-III 3,123 MJ/km (**+43 %**); NOx N1-I 0,054 vs. N1-II/III 0,090 g/km (N1-II und
  N1-III **identisch**); PM exhaust über alle drei Segmente identisch (DPF). Der einzige
  Energiebruch liegt also zwischen II und III, der einzige NOx-Bruch zwischen I und II.
  **Annahmecharakter:** die Bezugsmasse je Typ ist eine ausgewiesene Setzung. Sie ist die Größe,
  über die die **EU-Typgenehmigung** die N1-Segmente definiert (≤1305 / ≤1760 / >1760 kg); das
  Segment folgt daraus mechanisch. **Zitatkette:** diese Grenzen stehen **nicht** im
  Guidebook-Kapitel (kein Treffer für „1305", „1760", „reference mass" im PDF) — dort ist nur N1
  als Ganzes definiert („carriage of goods […] not exceeding 3.5 tonnes", Tab. 2-1). Aus der
  Verordnung zitieren, nicht aus dem Guidebook.
  Caveats: §2.7.

- **Keine Zuladungsskalierung — methodenkonform, nicht Auslassung** — `trägt` · 2026-07-31
  Geprüft und **verworfen**. Das Guidebook beschränkt die Lastkorrektur explizit auf schwere
  Nutzfahrzeuge, Kap. 1.A.3.b.i–iv S. 62 f., Abschnitt „Emission corrections": *„road gradient
  and vehicle load. Corrections need to be made to **heavy-duty vehicle** emissions […] Also, by
  default, a factor of 50 % is considered for a load of heavy-duty vehicles."* Für LCV ist
  Zuladung **kein Methodenparameter** — 0 von 1087 LCV-Zeilen im Appendix-4-Sheet tragen einen
  Wert in `Load` oder `Road Slope` — und ein Referenz-Ladezustand ist für LCV nicht dokumentiert.
  Ein Lastmultiplikator hätte damit **keinen definierten Nullpunkt**. EMEP legt den Masseeffekt
  bei leichten Fahrzeugen ins **Segment**; die Differenzierung oben ist die methodenkonforme
  Abbildung genau dieses Effekts.
  **Bound des nicht modellierten Lasteffekts** (aus der HDV-Parametrisierung, Rigid ≤7,5 t,
  30 km/h, 0 % Steigung: 4,387 leer → 4,666 bei Default-Last 50 % → 4,954 MJ/km voll):
  **≤13 %** für einen 7,5-Tonner, **~5 %** für unsere Vans (~575 kg Zuladung auf ~2100 kg
  Leergewicht), im Tourmittel ~2,5 % weil die Ladung leerläuft. Das liegt **unter dem
  jsprit-Rauschboden von 6,5 %** (§2.1) und weit unter dem Segmenteffekt von 43 %.
  **Ausdrücklich unzulässig:** Mischung von EMEP-Niveaus mit den STREAM-Lastverhältnissen aus
  [`hagrid_output_analysis/config.py`](../parcel-demand-2-matsim-pipeline/src/hagrid_output_analysis/config.py) (dort van >2t urban 276→302 g/km = +9,4 %). Keine
  gemeinsame Referenzbasis, keine haltbare Invarianzannahme über zwei Methoden. Wer Zuladung im
  Ergebnis haben will, muss die **gesamte** Rechnung auf STREAM umstellen — dann fallen
  Geschwindigkeitskurve, BEV-Arm und der SPN23/CH4/N2O-Vektor weg.
  **Konsistenzcheck** (legitim, weil er nichts berechnet): die beiden unabhängigen Quellen sagen
  dasselbe — Lasteffekt +9,4 % (STREAM) vs. +12,9 % (EMEP-HDV), Klassensprung +40 % (STREAM van
  <2t→>2t) vs. +43 % (EMEP N1-II→N1-III).

- **Kategoriensubstitution M2 → N1-III für die DRT-Flotte** — `trägt` · 2026-07-31
  Das DRT-Fahrzeug hat `capacity="10"` und ist damit nach der Guidebook-eigenen Definition **M2**
  („more than eight seats in addition to the driver's seat […] not exceeding 5 tonnes", Tab. 2-1),
  nicht N1. Die Substitution ist eine benannte Annahme, gestützt auf die Einordnung bei 30 km/h:
  PC Large-SUV-Executive Euro 7 Diesel **2,545** / LCV N1-III **3,123** / Buses Urban Midi ≤15 t
  Euro VI bei Default-Last 50 % **~9,1** MJ/km. Der Bus liegt Faktor ~3 zu hoch, der Pkw zu
  niedrig; ein 10-sitziger Sprinter Tourer *ist* mechanisch ein N1-III-Sprinter mit Sitzen.
  Im Paper mit diesen drei Zahlen ausschreiben.

- **Emissionszurechnung Freight ↔ Pax bei gemeinsam genutzten Fahrzeugen** — `trägt` · 2026-07-31
  **1d (modular):** Regimesplit, vollständig durch die Tasksequenz bestimmt. km innerhalb der
  `MODULAR_FREIGHT_DRIVE`-Fenster → Fracht, übrige km → Pax; Anfahrt zum Depot → Fracht, Fahrt
  vom Depot zum nächsten Fahrgast → Pax. Erschöpfend und ohne Rest: jeder km landet auf genau
  einer Seite. Retooling selbst ist ein STOP (`drt_retooling_hours_total` = „events(STOP inside a
  freight window)"), erzeugt also keine km. **Voraussetzung:** `drt_vehicle_km` trägt bisher
  keinen Freight/Pax-Kanal (§2.14, „not corrected") — der Distanzsplit entsteht erst im
  Emissions-Extractor (Plan Task 5b).
  **1c (Co-Riding), User-Entscheidung 2026-07-31:** **zweistufig — allokationsfreie Systemsumme
  als Boden, plus massenbasierte Aufteilung je Link für spezifische Intensitäten.**
  (a) *Boden:* `total_*` wird immer berichtet, dazu die beiden Extremzurechnungen als Bandbreite.
  (b) *Aufteilung:* die Emissionen eines Links werden nach der **Masse an Bord** aufgeteilt —
  Paketmasse gegen Fahrgastmasse. Für CO₂e je Paket bzw. je Fahrgast durch die jeweils bediente
  Menge teilen. Konvention: Verteilung über **kg·km** (Masse × Linklänge), analog zur
  tkm-Allokation in EN 16258 / GLEC Framework, die im Projekt für die WTT-Kette ohnehin zitiert
  wird. Leerfahrten (nichts an Bord) haben keine kg·km-Basis und werden proportional zu den
  kg·km-Anteilen des Fahrzeugtages verteilt — ebenfalls GLEC-Konvention.
  *Warum nicht marginal:* eine marginale Zurechnung („Umwege durch Parcel-Insertion → Parcel")
  bräuchte Java-Eingriff und 1c-Rerun (§2.24, Option M) und würde sich am Ende nicht zum Ganzen
  summieren. Die Massenbasis ist direkt gemessen, summiert konstruktionsgemäß auf und ist
  rauschunempfindlich — im Gegensatz zu den verworfenen Differenzverfahren (§3.9).
  *Preis, ausdrücklich mitzuführen:* die Aufteilung hängt an zwei Konstanten, von denen eine nicht
  im Modell steht — siehe §2.26.
  **Pax-Zuladung ist irrelevant:** `mean_pax_aboard_pax` = 1,60 → ~128 kg auf ~2100 kg = +6 %
  Masse → **~1,2 %** Energie. Unter dem Rauschboden.

- **EV-Reichweite als Schwellen-Sweep, nicht als Pass/Fail-Gate** — `trägt` · 2026-07-31
  Gemessen über alle 12 Läufe mit Freight-Touren: längste Tour überhaupt **183,3 km**, `base10c`
  max 158,8 / p95 139,3 km. Bei **250 km ist die Überschreitung in jedem einzelnen Lauf 0 %** —
  ein Einzelgate bei 250 km hätte ein Nullresultat produziert, das nach Prüfung aussieht.
  Trennschärfe liegt allein bei ~150 km (dort 0–13,4 % je Lauf; Maximum `married120` /
  `localdepots_stagger_c100`). Berichtet wird die Kurve über 150/200/250 km. **Befund:**
  Freight-Elektrifizierung ist in der Lausitz nicht reichweitenbegrenzt — als falsifizierbare
  Aussage, nicht als leeres Häkchen.
  _Annotation 2026-11-17: Die Schwellen 150/200/250 km sind überholt. Seit 2026-09-03 läuft der
  Sweep über 245,5/301,7/396,4 km aus belegten Fahrzeugen (§2.56); an allen drei liegt die
  Überschreitung der Frachttouren bei 0 %. Der Befund bleibt, die „Trennschärfe bei ~150 km“
  beschreibt die alten Schwellen._

- **Systemgrenze: Well-to-Wheel quantitativ** — `trägt` · 2026-07-28
  Appendix 4 ist strikt TTW + Abrieb, **keine Vorkette/LCA**. WTT über EC-Kurve × externe
  Faktoren (JEC WTW v5 bzw. DIN EN 16258/GLEC für Diesel, UBA-Strommix für BEV; Pipeline-Hook
  `WTT_CO2E_G_PER_MJ` existiert). Fahrzeug-/Batterie-Lebenszyklus (Cradle-to-Grave) nur
  **qualitativ** im PB-Kontext (Novel Entities) — volle LCA sprengt 6 Seiten (§4.4).
  _Annotation 2026-11-17: „nur qualitativ“ gilt nicht mehr. Der KPI-Bau schreibt seit 2026-09-16
  einen Cradle-to-Grave-Aufschlag je km als eigene Zeilen `*_co2e_ctg` (`extract_emissions.ctg_rows`,
  Raten `ctg_g_per_km_*` mit Herleitung in `analysis/lausitz/kpi/data/emep_supplement.csv`). Er
  steht neben `*_co2e_wtw` und ist dort nie eingerechnet. Ein eigener Methods-Log-Eintrag zu
  Herleitung und Belastbarkeit der Raten fehlt noch._

- **EV = Faktorsatz-Switch im Postprocessing, kein Sim-Rerun** — `trägt` · 2026-07-28
  Auspuff→0, BEV-EC-Kurve × Netzintensität statt Diesel-Pfad, Non-Exhaust-Korrektur,
  Idle/Kaltstart→0. EV wird mitimplementiert, aber **sekundär** priorisiert. Vorbehalt: das
  EV-Reichweiten-Gate kann diese Entscheidung kippen (BACKLOG, `[H]`).

- **`hagrid_output_analysis/emissions.py` wird NICHT angefasst** — `trägt` · 2026-07-28
  Constraint: das Modul wurde vom Kollegen in einem Paper verwendet, Abstimmung frühestens
  ~2026-08-11. Stattdessen **Kopie** der tragenden Logik (Drive/Idle/Engine-on) als neues Modul
  unter `analysis/kpi/`, nur im Lausitz-Szenario getriggert — strukturelle Trennung statt
  Namenskonvention; Faktorschicht beim Kopieren direkt durch EMEP/EEA ersetzt.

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

### 1.6 Kostenmodell: direkte Betriebskosten C (nur Lausitz)

Herleitung und Begründung des Kostenmodells, bis 2026-09-30 nur im Kopf von
[cost_parameters.csv](../analysis/lausitz/kpi/cost_parameters.csv) dokumentiert. Werte, Quelle und
Datum je Parameter bleiben dort (einzige Quelle der Wahrheit). Die Sätze leitet
[cost_model.py](../analysis/lausitz/kpi/cost_model.py) ab, die Auswertung je Lauf macht
[economics.py](../analysis/lausitz/kpi/economics.py). Stand, Grenzen und Defekte stehen in §2.6,
Hannover rechnet weiter mit dem Platzhalter. **Alle Werte sind `vorläufig`**, bis die
Parameterdatei (v0.7-draft, „do not cite") zum Zitieren freigegeben ist. `cost_model.selftest()`
reproduziert die sechs abgeleiteten Sätze (geprüft 2026-09-30).

Rebalancing und Heimfahrt sind bezahlte Fahrzeit (v2, Entscheidung 18.11.): `RELOCATE`-Tasks zählen in `drive_s` und verlängern die Tourspanne (Buckets `REBALANCE`/`HOMING`, getrennt nach Startzeit gegen `homing_start_s`); bei Simulationsende offene Tasks werden dort geschlossen, nicht verworfen.

- **Die Kennzahl heißt „direkte Betriebskosten", nicht „Systemkosten"** — `trägt` · 2026-08-14
  C = Σ_Typen c_veh · N_veh + c_time · VHT + c_maint · VKT + E_MJ / 35,65 MJ/l · p_Diesel,
  ausgewertet auf Flotten-Aggregaten je Arm. Vier Kanäle: Fahrerstunden, Fahrzeugkapital,
  Ersatzteile, Energie. **Nicht** enthalten: Leitstelle, Buchungsplattform, Werkstattpersonal,
  Depot, Verwaltung. „Systemkosten" würde eine Vollständigkeit behaupten, die das Modell nicht hat
  (zwei gegenteilige CSV-Notizen am 2026-09-30 korrigiert). Dieselbe
  Struktur (Strecke + Fahrerzeit + Fixsatz) bauen Meinhardt et al. 2022 (Tab. 2) und, in drei von
  vier Termen, Hatzenbühler et al. 2022 (Tab. 4). Bei Hatzenbühler ist α3 = 6,9 €/h eher ein
  Zeitwert der Fahrgäste als ein Lohn, die Übereinstimmung gilt dann nur für die Betreiberterme.
  Gemessene Zusammensetzung in den drei Paperläufen (lokal gebaut 2026-09-29):

  | Kanal | Baseline `b120rgs` | 1c `d1c_f140_c900_i250_s1337` | 1d `d1d_f130_d30_bud` |
  |---|---|---|---|
  | Personal | 82,2 % | 83,2 % | 82,2 % |
  | Energie | 7,5 % | 7,1 % | 7,6 % |
  | Verschleiß | 6,6 % | 6,3 % | 6,7 % |
  | Kapital | 3,8 % | 3,5 % | 3,5 % |
  | **C** | 88.942 € | 91.802 € | 84.475 € |

  **C ist damit fast nur der Personalkanal**, und der hängt an der VHT-Basis (unten). Die früheren
  „88 %" in den CSV-Notizen waren ein Schätzwert (korrigiert 2026-09-30).

- **Overhead = 0 ist Algebra, keine Fairnessannahme** — `trägt` · 2026-08-14
  Für einen armunabhängigen Faktor f gilt C_Arm = (1 + f) · D_Arm. f kürzt sich exakt in jedem
  Verhältnis zwischen Armen und in der Break-even-Schranke C(1d) = C(Baseline); ein gesetztes f
  wäre Scheingenauigkeit. Geprüft gegen die drei plausiblen Skalierungen:

  | Overhead skaliert mit | Wirkung des Weglassens |
  |---|---|
  | direkten Kosten (Verwaltungsaufschlag) | kürzt sich exakt |
  | Flottengröße (Depot, Flottenverwaltung) | benachteiligt die integrierten Arme, sie fahren weniger Fahrzeuge (130/140 gegen 120 + 41) |
  | Nachfrage (Disposition je Fahrt/Paket) | kürzt sich bei den Paketen exakt (6.052 in allen Armen), bei den Fahrgastfahrten nur näherungsweise (endogen, Iso-Service §2.65/§2.68) |

  Dazu kommt eine gleichgerichtete Asymmetrie: die Baseline betreibt zwei Betriebe, 1c/1d einen.
  Die eingesparte Verwaltung sieht das Modell nicht. Jeder Fall ist neutral oder konservativ für die
  Integrationshypothese. **Nicht neutral** ist die Null nur in einer Autonomie-Zerlegung:
  Teleoperation und Fernaufsicht sind Overhead, eine hier gerechnete Autonomie-Ersparnis wäre
  überschätzt (Autonomie liegt außerhalb des Scopes, §4.4). **Folge für die Kreuzproben:** jede
  empirische Vergleichszahl (Sprinti, Currie/Fournier, Brotcorne) enthält Overhead. Sie sind
  Obergrenzen, nie Kalibrierziel.

- **Personal: Arbeitgeber-Vollkosten je produktiver Stunde** — `trägt` · 2026-08-13
  Dieselbe Formel für beide Arme, Eingaben aus Tarifquellen:

  | | LMD | DRT |
  |---|---|---|
  | Quelle | DHL-Stellenanzeige Cottbus | TV-N Sachsen EG 5 Stufe 2 |
  | Tarifstundenlohn × Wochenstunden | 17,20 €/h × 38,5 h | 21,11 €/h × 38 h |
  | Sonderzahlungen | 13. Monatsgehalt + 332 € Urlaubsgeld | 1.150 €/a |
  | Brutto / Arbeitgeberkosten (+21 % Nebenkosten) | 37.636 / 45.539 €/a | 42.863 / 51.865 €/a |
  | produktive Stunden (204 Tage) | 1.571 h | 1.550 h |
  | **c_time** | **28,99 €/h** | **33,45 €/h** |

  Produktive Tage = 52 × 5 − 30 Urlaub − 11 Feiertage (Sachsen mit Buß- und Bettag, bewusst nicht
  um Wochenend-Feiertage gekürzt) − 15 Krankheit = 204. Geteilt wird durch die produktive, nicht
  die vertragliche Stunde, sonst wäre Personal um rund ein Fünftel unterschätzt. **Das Verhältnis
  1,154 zwischen DRT- und LMD-Satz treibt die 1c/1d-Ökonomie, nicht die Simulation:** in 1c/1d fährt
  die Fracht zum DRT-Lohn ([economics.py:151-153](../analysis/lausitz/kpi/economics.py#L151-L153)).
  Das Verhältnis gehört mit einer Sensitivität ins Paper. Bias: der DHL-Tarif liegt vermutlich über
  dem Branchenniveau (Subunternehmer ohne veröffentlichte Sätze). Das verteuert die Baseline und
  begünstigt damit die Integrationshypothese. Einordnung: Meinhardt et al. (17,64 €/h) nennen einen
  Tabellenlohn ohne Nebenkosten, fast genau den DHL-Tarif (Faktor 1,64 zu unserem Satz). Brotcorne
  et al. (56.000 €/a) ergeben über unsere produktiven Stunden 35,7 €/h, unsere Sätze sind also nicht
  überhöht.

- **VHT = durH: bezahlt wird die Schicht, nicht die Fahrt** — `trägt` · 2026-08-13, DRT-Basis 2026-08-28
  LMD: Tourdauer inkl. Standzeit (`freight_tour_hours`). DRT kennt keine Tour, das Analogon ist
  `drt_tour_hours_total`: je Fahrzeug die Spanne von der ersten bis zur letzten Aufgabe
  (= `active_h`). Wie falsch die Fahrzeit als Basis wäre, zeigt Brotcorne: derselbe Fahrer kostet
  über reine Fahrstunden 78,4 €/h statt 35,7 €/h. Die DRT-Basis ist eine **Setzung mit
  Vorzeichenwirkung**, gemessen 2026-08-28 an 1d f135 gegen die Baseline
  ([economics.py:12-30](../analysis/lausitz/kpi/economics.py#L12-L30)): `shift_h` (24 h bezahlt)
  1d +4.307 €, `active_h` −180 €, `occupied_h` −7.949 €. Unterstellt ist freier Fahrerwechsel ohne
  Mindestschicht. In den drei Paperläufen sind die DRT-Fahrzeuge im Mittel 16,0–16,3 h aktiv, über
  dem ArbZG-Maximum von 10 h, also mindestens zwei Fahrer je Fahrzeug
  (`cost_drivers_per_vehicle_min` = 2). `costActivity` steckt in c_time · VHT und kommt nie
  zusätzlich hinzu. `costTimeWindowPenalty` (5 €/s) ist ein Scoring-Hebel, kein Preis, und bleibt
  draußen.

- **Fahrzeugkapital je Betriebstag: zwei Methoden, von der Laufleistung erzwungen** — `trägt` · 2026-08-14
  LMD-Vans: Leasingrate (leasingmarkt.de, 36 Monate, netto) 220 / 265 / 320 €/Monat für
  size_s/m/l, plus 1.800 €/a pauschal für Versicherung, Kfz-Steuer und HU, verteilt auf 300
  Betriebstage (Mo–Sa) → 14,80 / 16,60 / 18,80 €/d. DRT-Fahrzeug: 50.000 € netto, linear über
  5 Jahre auf 35 % Restwert (Methode nach Kim et al., nicht deren Werte), plus dieselbe Pauschale,
  verteilt auf 365 Tage → 22,74 €/d. Zwei Methoden, weil Leasingangebote die Laufleistung bei
  10.000–15.000 km/a deckeln. Das passt für den Van (~13.700 km/a), nicht für das DRT-Fahrzeug
  (~100.000 km/a). Getrennte Betriebstage, weil dieselben Jahreskosten über mehr Tage einen
  kleineren Tagessatz ergeben; ein gemeinsamer Wert hätte c_veh zwischen den Armen verzerrt.
  **Ehrlich zur Konstruktion:** die 1.800 € sind als Hoerl et al. (370 €/Monat) minus Leasingrate
  (220 €/Monat) definiert. Dass size_s Hoerls 14,80 €/d exakt trifft, ist eine **Identität, keine
  Validierung**. Die Quellen teilen sich die Arbeit: der Leasingmarkt liefert die Relation der drei
  Größen (1 : 1,20 : 1,45), Hoerl das Niveau. Die Obergrenze des Bandes setzt Brotcorne et al. mit
  22,41 €/d.
  **1d** hat keinen Marktpreis, deshalb ein Band statt einer Zahl: `modular_premium_factor`
  1,00 / 1,10 / 1,15 / 1,20, nur auf den Fixkosten. 1,00 ist der berichtete Punkt, der Rest läuft
  als `cost_total_premium_*` mit. Der Faktor deckt Driveboard, Hebemechanik und zwei Kapseln (je eine
  für Pax und Fracht). Beide Literaturquellen landen bei ≤ 1,00 (Meinhardt: Aufpreis durch
  Energieeinsparung ausgeglichen; Hatzenbühler: η = 0,6, aber für Platooning, als Zahl nicht
  übertragbar). Das Band liegt also auf der pessimistischen Seite.

- **Strecke = nur Verschleiß, Energie kommt aus dem Emissionskanal** — `trägt` · 2026-08-13
  c_maint = 0,11 €/km (ICCT/RAP, Preise 2021) für alle Fahrzeugtypen, Band 0,075 (Brotcorne) bis
  0,11. Kraftstoff läuft über die ENERGY_MJ-Zeilen des Emissionsextraktors: je Fahrzeug nach
  N1-Segment und Geschwindigkeit gewichtet, umgerechnet mit 35,65 MJ/l (COPERT) und 1,5546 €/l netto
  (1,85 € brutto ohne 19 % Vorsteuer). Das Band 1,18–1,85 €/l steht als `cost_total_diesel_low/high`
  im Output. Kosten und CO₂ stehen damit auf **einer** Verbrauchsannahme. Die `c_dist_*`-Zeilen im
  CSV enthalten Verschleiß **und** Kraftstoff und sind nur Vergleichswerte zu den Legacy-Sätzen; in
  C würden sie den Kraftstoff doppelt zählen. Gegenprobe: Hoerls 14,40 €/100 km geteilt durch ICCTs
  9,5 l/100 km ergibt 1,52 €/l, also dieselbe Verbrauchsannahme zu einem späteren Preisstand.
  **C rechnet nur Diesel.** Ein Strompreis ist nicht parametriert, den BEV-Arm gibt es nur auf der
  Emissionsseite.

- **Bewusste Nullen, und was an ihnen hängt** — `trägt` · 2026-08-14
  Kein eigener Swap- oder Stationsterm: die 420 s Umrüsten (`Modular.RETOOLING_S`) blockieren das
  Fahrzeug und landen in VHT, Leerfahrten in VKT; ein Handling-Satz zählte doppelt
  (`c_swap_event` = 0, der Fahrer tauscht selbst wie beim Aufsatteln). Die Hebemechanik ist
  Fahrzeugkapital (`c_station_day` = 0), die Kapseln stecken im Modularsatz (`c_capsule_day` = 0),
  Stellfläche und Vorkommissionierung fallen in beiden Armen an. 1c lädt im Regelbetrieb
  (`c_handling_parcel` = 0). **Preis der Swap-Null:** der ganze Tauschaufwand hängt jetzt an den
  420 s, einer eigenen Annahme ohne unabhängige Quelle. Die Umrüstzeit-Sensitivität wird dadurch
  wichtiger, nicht unwichtiger. Die Infrastrukturfrage bleibt als Menge offen: `peak_concurrent_swaps`
  je Depot (§2.19, §2.45).
  Zuschläge: Überstunden 0, weil der TV-N über Freizeitausgleich abgilt und der
  Jahres-Vollkostensatz das schon enthält (0,30 nur als Sensitivität). Abendzuschlag 20 % ab 21:00,
  die Bemessungsbasis ist vermutlich null, weil das Zustellfenster um 21:00 endet; zu berichten als
  gemessene Null mit Positivkontrolle. Sonn-/Feiertagszuschlag 25 % nur für Jahreswerte, der
  Simulationstag ist ein Dienstag. Überstunden-Sensitivität und Abendzuschlag sind nicht
  instrumentiert und stehen als `cost_*_instrumented = 0` im Output.

- **Preisstand 2026, bewusst nicht deflationiert** — `trägt` · 2026-08-14
  Vier Quellen, vier Preisstände: ICCT 2021, Hoerl 2025, Brotcorne unbekannt, Currie/Fournier
  vermutlich 2017. Tragfähig, weil Personal auf Tarifen von 2026 steht. Betroffen ist praktisch nur
  c_maint (+ca. 0,02 €/km deflationiert). Das sind **ca. 1,2 % von C**, gemessen an der Baseline
  `b120rgs` (53.000 km × 0,02 €), nicht 0,35 % wie früher in der CSV-Notiz (korrigiert
  2026-09-30). Die Entscheidung trägt trotzdem, weil die km zwischen den Armen kaum abweichen.

- **Kreuzproben ordnen ein, sie kalibrieren nicht** — `trägt` · 2026-08-14
  Die stärkste ist Sprinti Hannover: 15.000 € je Fahrzeug und Monat, alles inklusive, also
  493 €/Fzg-Tag, gleiches Land, gleicher Modus, 86 % Sprinter-Klasse. Zwei Unbekannte
  (Fahrzeugstunden, Overhead) in einer Gleichung: Sprinti bestätigt eine Region und bestimmt nichts.
  Implizit sind es 41–54 €/Fzg-h, zwischen unserem Wert (C / VHT in 1c und 1d: 40–41 €/Fzg-h) und
  Currie/Fournier (54,7 €/Fzg-h bei 10 Jahren Betriebsdauer; R² 0,37, nur als Band). **Nur je
  Stunde vergleichen, nicht je Fahrzeugtag:** Sprinti trägt höchstens ~12 h je Fahrzeug und Tag,
  unsere Fahrzeuge sind 16 h aktiv. Allein unser Personal je DRT-Fahrzeugtag (~535–545 €) liegt
  damit über Sprintis Vollkosten. Gegen die Legacy-Sätze aus `lmd-vehicle-types.xml`: 189,15 € je
  Tour gegen ~221 € neu für eine 7-h-Tour (Legacy ca. 15 % zu niedrig, hebt die Baseline an),
  0,357 €/km gegen ~0,21 €/km neu (Legacy ca. 70 % zu hoch, gegenläufig).

- **Kostenaufteilung in den Ein-Flotten-Armen: 1c als Sensitivität, 1d physisch** — `trägt` ·
  2026-09-30 (User-Entscheidung; bis dahin `offen`, weil §1.2 M11 festlegte und `economics.py` auf
  die Massenzurechnung §2.26 verwies)
  **1c:** Pakete und Fahrgäste teilen dieselbe Fahrt, physisch trennen lässt sich nichts. Die Regel
  ist deshalb eine Sensitivität: M11 (§1.2, marginale Attribution, die Fracht zahlt den akzeptierten
  `totalTimeLoss` × Zeitsatz + Zustell-km × km-Satz, Pax den Rest samt Fixblock; Präzedenz
  Meinhardt et al. 2022) gegen die Massenzurechnung aus §2.26. Berichtet wird die Spanne, kein
  Punkt. Der „km-Satz" in M11 stammt aus der Zeit vor `fuel_cost_basis = energy_mj`: in C ist er
  nur Verschleiß, der Energieanteil der Zustell-km muss über ENERGY_MJ kommen.
  **1d:** die Fracht fährt in eigenen Kapsel-Exkursionen, die Zuordnung ist physisch. Stunden
  (`freight_vehicle_hours`) und Energie (`freight_modular_energy_final`) gibt die Pipeline schon je
  Exkursion aus, eine km-Summe der Exkursionen für den Verschleißterm noch nicht. Bei der Umsetzung
  festzulegen: die Konventionen aus §2.12 (km) und §2.13 (unvollständige Exkursionen), wohin
  Umrüstzeit und Anfahrt zum Hof gehen und wie das gemeinsame Driveboard-Kapital geteilt wird.
  Bis zur Umsetzung gibt `economics.py` für beide Arme kein €/Fahrt und kein €/Paket aus
  (`cost_per_unit_separable`; der Verweis auf §2.26 in
  [economics.py:205-214](../analysis/lausitz/kpi/economics.py#L205-L214) und
  [258-261](../analysis/lausitz/kpi/economics.py#L258-L261) gilt dann nur noch für 1c). Der
  Headline-Vergleich braucht keine Aufteilung, verglichen wird `cost_total` bei gleichem Service.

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

### 2.3 χ ist eine untere Schranke, nicht der Umweg

`trägt` · 2026-07-27 · **Paper-Caveat.** Bei Teil-Piggyback misst χ den *verworfenen* Umweg nur
nach unten. Zusätzlich: **n=1 Seed pro χ-Punkt** in den bisherigen 1c-Läufen.
Wie *aktiv* das Gate ist, ist gemessen; ob es **bindet**, ist es nicht → §2.31.
⚠️ Bis 2026-08-13 war die Untererfassung **kein Messcaveat, sondern ein Rechenfehler** im Gate
(Abzug auf der Summe statt je Bein): bis zur vollen Eigenstandzeit realer Umweg las sich als 0,
und das betraf die Zulassungsentscheidung → §2.35.

### 2.4 Pax-KPIs unter Co-Riding: was unkorrigierbar bleibt

`trägt` · 2026-07-27 · Konsequenz aus §1.1 (Option A).
Nach dem Fix laufen die Headline-Pax-KPIs auf pax-only-Größen. **Vehicle-seitig unkorrigierbar**
bleiben: `pooling_rate`, `sharing_factor`, `drt_passenger_km`, `drt_dp_over_dt`,
`mean_pax_aboard`, `drt_empty_ratio` — diese stehen als `meta/parcel_contaminated_kpis` in der
CSV, statt sich als Passagierzahl auszugeben.
⚠️ **Für die Zahleninterpretation:** alle Pax-KPIs aus Shared-Use-Runs **vor** dem 2026-07-27-Fix
sind paketkontaminiert (die Korrektur existierte, war aber toter Code). Nachweis:
[BACKLOG-DONE.md](BACKLOG-DONE.md) → Fallback-Audit.
Positiv-Nachweis der Sauberkeit der Mischung: der `noParcels`-Probelauf ist bei Iteration 0
**bit-identisch** zum χ→0-Shared-Use-Lauf, Abweichung ab Iteration 1 < 0,7 %.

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

### 2.7 Emissions-Caveats

- **Euro-7-Faktoren sind projiziert** — im Paper als solche kennzeichnen.
- **LCV-Kurven haben kein N2O/NH3** → Tier-2-Pauschalergänzung aus dem Hauptkapitel;
  CO₂e-Beitrag beim Diesel-LCV ~1–2 %, vertretbar.
- **`_l`-Van (230, 6 m, keine Masse in der XML) bleibt Grauzone** zum leichten Lkw → optional
  einmal als HDT „Rigid ≤7,5 t" gegenrechnen, damit die Bandbreite ausgewiesen statt versteckt ist.
  **Korrektur 2026-07-31:** falls das kommt, ist die Vergleichszeile `Load = 0.5` — das ist der
  Guidebook-**Default** für HDV —, also 4,666 MJ/km bei 30 km/h / 0 % Steigung, **nicht** 4,387
  (das wäre Load = 0). Und die Richtung ist nicht die erwartete: HDT bei Nulllast liegt mit 4,387
  *über* N1-III (3,123), die Variante verschiebt also das Niveau deutlich, statt nur eine
  Obergrenze zu setzen. Zusätzlich bringt die HDT-Kategorie `Load`- **und** `Road Slope`-Strata
  mit, die der Extractor nicht kennt.
- **Der Fahrzeugmix ist endogen und muss mitberichtet werden** — 2026-07-31.
  jsprit wählt bei `FleetSize.INFINITE` frei aus den angebotenen Van-Typen; der Mix schwankt
  zwischen Läufen von 0 % bis 93 % km-Anteil `size_s`. Mit der Segmentdifferenzierung (§1.4) hängt
  CO₂ damit an einer kostengetriebenen Optimierungsentscheidung. **Nebenwirkung, die offen stehen
  muss:** die Kosten von `ct_cep_size_s` sind selbst linear interpoliert
  (`lmd-vehicle-types.xml`, Kommentar im File) — sie beeinflussen die Fahrzeugwahl und damit
  indirekt das Emissionsergebnis. Deshalb emittiert der Extractor `segment_km_share_*`: ohne diese
  Zeilen ist ein CO₂-Delta nicht in Mixverschiebung und Fahrleistungsänderung zerlegbar.
- **~~Non-Exhaust-Abrieb ist nicht segmentdifferenziert~~ — RETRAHIERT am selben Tag (2026-07-31),
  Details in §2.27.** Die Behauptung stand hier, *bevor* Kap. 1.A.3.b.vi–vii überhaupt vorlag
  (`hagrid-input/emissions/SOURCES.md` wies es selbst als Lücke aus). Nach dem Nachladen: die Quelle
  löst LCV **sehr wohl** nach N1-Segment auf. Die „bewusste Asymmetrie" war keine
  Methodenentscheidung, sondern eine Annahme über eine ungelesene Quelle.
- **Stop&Go wird in EMEP/EEA systematisch niedriger bewertet als in HBEFA** (Literaturbefund) —
  für Szenarien*vergleiche* unkritisch (konsistent), für absolute NOx/PM-Aussagen Faktorquelle
  ausweisen.
- **Idle-/Kaltstart-Parameter sind bislang unbelegte Setzungen** (±15 %-Spannen synthetisch via
  `_build_minmax`) → belegen, sonst Scope auf CO₂e + Energie begrenzen.
  **Nachtrag 2026-09-28 (am Code geprüft): gilt nur für das eingefrorene Kollegenmodul, nicht für
  den Lausitz-Kanal.** Die unbelegten Idle-/Kaltstart-Sätze stehen in
  `hagrid/simulation/src/hagrid_output_analysis/config.py` (ab Z. 236), und die ±15 %-Spannen
  von `_build_minmax` betreffen dort CH4 und N2O (Z. 206-207), nicht Idle/Kaltstart. Der
  Lausitz-Kanal (`analysis/lausitz/kpi/emissions_emep.py`) rechnet den Kaltstart nach EMEP/EEA
  Gl. (10) mit EPA-Abkühlschwelle (§2.29). Idle ist dort gar nicht modelliert
  (Motor-aus-Annahme an Stopps, als Limitation im `vehicle_emissions`-Docstring). Eine
  synthetische Spanne gibt es dort nicht.

### 2.8 Räumliche Platzierung unterhalb ~300 m

`trägt` · 2026-07-27, entschärft 2026-07-28 · Nachfrage kommt seit B8 aus dem Zensus, die
Verteilung *innerhalb* der Zelle weiter aus OSM. **281 Zellen haben kein gewichtetes
OSM-Gebäude** — OSM kartiert die ländliche Lausitz unvollständig, was genau der Grund für B8
war. Diese Nachfrage ist echt, hat aber kein Gebäude zum Anhängen.

**Korrektur der Größenangabe:** die zuerst notierten „630 von 6.024 Paketen (10,5 %)" verglichen
LSP-Skala gegen All-Carrier-Skala. Korrekt sind **630 von 2.652 (23,8 %)** auf LSP-Skala bzw.
**1.666 von 6.013 (27,7 %)** auf der exportierten All-Carrier-Skala — also gut ein Viertel der
Nachfrage, nicht ein Zehntel.

**Behoben (2026-07-28, `PANDA/distribution.py`):** statt die ganze Zelle auf das eine dem
Zentroid nächste Segment zu werfen, wird die Residualnachfrage **längengewichtet über die Straßen
*innerhalb* der Zelle** verteilt (eine längere Straße in einer 100-m-Zelle erschließt mehr
Grundstücke). Gestuft, lokal zuerst: Straßen in der Zelle → Straßen innerhalb einer halben
Zellbreite → einzelner Nearest-Snap. Auf der Lausitz greift Stufe 1 bei **217 Zellen / 558
Paketen**, Stufe 2 bei **34 / 42**, Stufe 3 bei **30 / 31** (echte Off-Network-Zellen; fünf
liegen >500 m von jedem Auto-Link). Wirkung bei unverändertem Niveau: Zustellpunkte 1.053 →
**1.131**, Maximum je Punkt 83 → **81**, **12,6 % der Pakete anders platziert**. Der Faktor
zwischen 27,7 % betroffener und 12,6 % verschobener Nachfrage ist erklärbar: das
Zentroid-nächste Segment lag oft schon in der Zelle.

**Was bleibt:** die Zuordnung ist ein Straßennetz-Proxy, keine Adresse. Unterhalb der
dokumentierten ≳300-m-Verlässlichkeit bleibt die Platzierung unbelegt, und besser wird sie nur
mit Zustellpunkt-/Adressdaten — die nicht offen und damit nicht übertragbar sind (§4). Für den
Szenarienvergleich ist das der einzige Nachfragefehler-Kanal, der sich *nicht* herauskürzt, weil
die Konzepte unterschiedlich auf Raum reagieren (χ-Gate bei Shared-Use).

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

### 2.10 `share_channel_locker` ist keine Variable

`trägt` · 2026-07-27 · `ParcelAgentGenerator.java:67` (bei Aufnahme `:59` notiert) hartcodiert
`new DeliveryChannelResolver(List.of(), 500.0)` → der Locker-Kanal ist strukturell 0. Locker
selbst ist bewusst Phase 2 (§4.5); relevant hier, weil das Javadoc etwas anderes behauptet
(BACKLOG-Punkt) und weil kein Ergebnis als „mit Locker-Anteil" gelesen werden darf.
**Annotation 2026-07-28:** das irreführende Javadoc ist korrigiert
(`integrated/shareduse/DeliveryChannelResolver.java:10-20` — nicht `integrated/freight/`, wie im
BACKLOG stand); es benennt jetzt die strukturelle 0 und dass die Aktivierung eine Codeänderung am
Aufrufer braucht, nicht bloß eine Standortdatei.
**Annotation 2026-07-30:** die zweite Stelle, die einen Locker-Anteil suggerierte, ist ebenfalls
weg — `IntegratedScenarioConfig.b2cLockerShare = 0.7` (unverdrahtet, s. §1.1) ist entfernt. Der
Befund selbst trägt unverändert.

### 2.11 1d Modular: Rebalancing-Konfiguration in den Validierungstests ist fixture-getuned

`trägt` · 2026-07-28 · **Paper-Caveat.**
Sowohl der Splicer-/Return-to-Depot-Koexistenzbeweis (`ModularEndToEndTest`) als auch der
θ=1,0-Kontrollarm (`ModularControlArmTest`, zweites Testpaar) laufen mit einer
**fixture-getunten** Rebalancing-Konfiguration — 300-m-Zonenzellen und Rückkehr-Start 10:00 —,
nicht der Produktionskonfiguration (2000 m Zellgröße, Rückkehr-Start **22:30**,
`serviceEnd − returnWindow = 86400 − 5400 = 81000 s`, `hagrid/core/simulation/SimulationRunnerUtils.java:566-575`).
Grund: das kleine
Test-Gitter deckt nur ~900 × 900 m ab; bei 2000 m Zellgröße ist das eine einzige Zone, und der
Min-Cost-Flow-Rebalancer kann dann grundsätzlich nichts mehr verlagern — die Koexistenz-Assertion
wäre vakuos. **Konsequenz für die Zahleninterpretation:** Koexistenz von Splicer und
Return-to-Depot-Rebalancing sowie die Trägheit des Kontrollarms sind für *eine funktionierende*
Rebalancing-Konfiguration gezeigt, nicht für die Produktionskonfiguration.

### 2.12 1d Modular: km-Konvention weicht von der üblichen Fracht-Konvention ab

`trägt` · 2026-07-28 · **Paper-Caveat.**
`deadhead_km_planned` zählt **nur** die An- und die Rückfahrt zum/vom Depot; **jede**
Zwischen-Stopp-Etappe, **einschließlich Depot→erster Stopp**, zählt als `service_km_planned`. Das
weicht von der üblichen Fracht-Konvention ab, in der Depot→erster-Stopp oft als Deadhead gilt.
Beides sind **geplante** Kilometer aus der Dispatch-Zeit-Routung, keine aus Events
rekonstruierten gefahrenen Kilometer.

### 2.13 1d Modular: `freight_vehicle_hours` schließt unvollständige Exkursionen aus

`trägt` · 2026-07-28 · **Paper-Caveat.**
Eine Exkursion, die nie abgeschlossen wurde, hat keinen Abschluss-Zeitstempel und geht daher nicht
in die Kennzahl ein. Das verzerrt die Kennzahl systematisch nach unten — genau dann, wenn die
Flotte am stärksten gesättigt ist, d. h. in genau den Armen, in denen Fracht den Passagierbetrieb
am stärksten stört.

**Anschluss-Caveat (2026-07-29):** `deadhead_km_planned`/`service_km_planned` summieren über
**alle DISPATCHTEN** Touren, `freight_vehicle_hours` nur über die **dispatchten UND
abgeschlossenen**. Die drei Kennzahlen laufen also über *verschiedene Tourenmengen*: eine
dispatchte, aber unvollständige Exkursion liefert ihre Kilometer und keine ihrer Stunden. Jedes
km-je-Fracht-Stunde-Verhältnis aus diesen Zahlen ist damit **überhöht**, und zwar umso stärker,
je gesättigter der Arm.

**Anschluss-Caveat 2 (Paper-Readiness-Review 2026-07-29):** drei Verschärfungen.
(a) `retooling_hours` (= `swaps_completed` × 420 s) ist eine **dritte** Tourenmenge: eine
gestrandete Exkursion liefert ihren einzelnen Hin-Swap. Verhältnisse wie
`retooling_hours / freight_vehicle_hours` („Rüstanteil der entzogenen Fahrzeugzeit") sind damit
nach demselben Mechanismus überhöht wie die km-Verhältnisse oben.
(b) Der Event-Kreuzcheck ist **im relevanten Fall nicht unabhängig**: das eventbasierte
`drt_freight_hours_total` zählt zwar die offene Fracht-Spanne einer gestrandeten Exkursion mit
(Fenster bleibt bis Sim-Ende offen), aber der **letzte, bei Mobsim-Ende noch laufende Task
emittiert nie `dvrpTaskEnded`** und seine Dauer fällt komplett heraus
(`drt_service_time.py:272-281`, Mechanik in `VrpAgentLogic` verifiziert). Beide „Fracht-Stunden"
sind bei gestrandeten Exkursionen also nach unten verzerrt — nur unterschiedlich stark; ihre
stille Divergenz in gesättigten Armen ist zu erwarten und sollte publiziert statt als
Unabhängigkeitsbeweis gelesen werden (betrifft auch R5).
(c) Der Ausschluss ist **nicht alternativlos**: `dispatchedAt` ist bekannt und ein gestrandetes
Fahrzeug kehrt nie zurück, also ist `freight_vehicle_hours_clamped` =
Σ min(completedAt, Tagesende) − dispatchedAt aus demselben Ereignisstrom konstruierbar. „Kein
Abschluss-Zeitstempel" begründet den Bias nicht, sie dokumentiert nur die gewählte Definition.
**Annotation 2026-07-29:** der geklammerte Schätzer (`freight_vehicle_hours_clamped`) ist weiterhin
**nicht gebaut** — bewusst nicht Teil dieser Welle.

### 2.14 1d Modular: fahrzeugseitige System-KPIs sind frachtkontaminiert (D7 war zu weit gefasst)

`trägt` · 2026-07-29 · **Paper-Caveat, wichtigster 1d-Eintrag für die Zahleninterpretation.**

**Korrektur einer bisherigen Zusage.** Design-Entscheidung D7 hielt fest, für die Fahrzeug-KPIs
von Modular sei *keine* `pax_only.py`-Korrektur nötig. Das gilt nur für die **Anfragen-Seite**:
Pakete werden in 1d nie DVRP-Passagiere, `drt_customer_stats` ist also unverfälschte Pax-Wahrheit.
Für die **Fahrzeug-Seite** ist die Zusage **falsch**, und zwar strukturell: 1c wurde von Paket-
*Agenten* kontaminiert, die am `parcel_`-Präfix erkennbar und damit filterbar sind; 1d wird von
Fracht-*Tasks* auf denselben Passagierfahrzeugen kontaminiert — dafür gibt es keinen Filter.

**Was vor dem Fix falsch war.** `drt_service_time.py` verbuchte `dvrpTaskStarted`-Dauern über den
Task-Typ-**Namen** in genau drei Töpfe (STAY/DRIVE/STOP). `MODULAR_FREIGHT_DRIVE` und
`MODULAR_FREIGHT_STOP` landeten in Schlüsseln, die nie gelesen wurden, und tauchten über
`waiting_s = tour_s − drive_s − stop_s` als **Flotten-Leerlauf** wieder auf; der Kapsel-Tausch
heißt als Task-Typ wörtlich `"STOP"` (er erbt `DefaultDrtCapacityChangeTask`, Design C6) und
zählte damit als **Passagier-Standzeit**. Größenordnung bei 120 Fahrzeugen und ~60 Exkursionen à
3,5 h: rund **195 Fahrzeugstunden Frachtarbeit als Leerlauf** plus rund **14 h Rüstzeit als
Passagierdienst**.

**Was jetzt korrigiert ist** (Trennung über das `modularTour`-Ereignisfenster
DISPATCHED…COMPLETED je Fahrzeug — innerhalb einer Exkursion gibt es wegen der strikten
Pax-Sperre D2 keine Passagierstopps): `drt_drive_hours_total`, `drt_service_hours_total` und
`drt_wait_hours_total` sind wieder reine Pax- bzw. Leerlaufgrößen. Neu ausgewiesen:
`drt_freight_drive_hours_total`, `drt_freight_dwell_hours_total`, `drt_retooling_hours_total`,
`drt_freight_hours_total`.

**Was unkorrigierbar bleibt:** `drt_vehicle_km`, `drt_empty_ratio`, `drt_dp_over_dt`. Ihre Quelle
`drt_vehicle_stats` enthält die Exkursions-Kilometer bereits aggregiert, und es gibt keine
Task-weise Distanzaufteilung, gegen die man sie herausrechnen könnte.

**Was von Hand korrigierbar bleibt:** `drt_tour_hours_total`, `service_ratio_active`,
`fleet_utilisation_by_time`, `fleet_utilisation_by_trips`, `mean_pax_aboard`. Ihr Fenster bzw.
Nenner ist die *aktive Spanne* des Fahrzeugs, die in 1d die Exkursion einschließt; sie sind
dadurch gedrückt. `drt_freight_hours_total` ist genau der Überschuss und erlaubt die Umrechnung.

⚠️ **Für die Zahleninterpretation:** fahrzeugseitige System-KPIs aus 1d-Runs sind **nicht direkt
mit denen der Baseline vergleichbar**, solange sie nicht wie oben korrigiert werden. Beide Gruppen
stehen als `meta/modular_contaminated_kpis` in `kpis_long.csv`. Runs, die **vor** dem
2026-07-29-Fix erzeugt wurden, tragen die alten, falschen Werte.

**Ergänzung (Paper-Readiness-Review 2026-07-29): die Quarantäne endet an der Datenschicht, und
zwei Aussagen oben sind zu stark.** Der Kern-Fix trägt (Fenstergrenzen `[a,b)` gegen beide
Java-Emissionspunkte verifiziert, Baseline bitgleich), aber:

1. **„Unkorrigierbar" ist faktisch falsch — richtig ist „nicht korrigiert".** Fracht-*Drives*
   sind echte DVRP-Fahrten mit `LinkEnterEvent`s (`ModularTourScheduler.java:197,207,217`) —
   exakt die Events, aus denen MATSims `DrtVehicleDistanceStats` die kontaminierten Zahlen
   überhaupt erzeugt; das Repo rekonstruiert Link-Distanzen selbst schon zweimal
   (`geometry.reconstruct_drt_paths`, `drt-headline/build_vehicle_tours.py` — Skript geloescht
   2026-07-29, Stand in Git-Historie: Parent von b639ff30198eafa692b151705be4d073d6f98a5d). Eine
   Fenster-Korrektur der drei km-KPIs wäre baubar; entschieden ist, sie (bislang) nicht zu bauen,
   weil sie eine Selbstrechnung an die Stelle der autoritativen MATSim-CSV setzte. Vorher zu
   fixen wäre ohnehin: `geometry` misst Euklid-Knotendistanz, nicht `link.getLength()`.
   **Behoben 2026-07-29 (`48bff7c`):** der Wortlaut im Code ist korrigiert (`unkorrigierbar` →
   `nicht korrigiert`); die tatsächliche km-Korrektur bleibt weiterhin **bewusst** nicht gebaut —
   an dieser Entscheidung ändert sich nichts.

   **Annotation 2026-07-31 — die Begründung der Nicht-Korrektur ist empirisch entfallen.** Das
   Gegenargument war, eine Selbstrechnung träte an die Stelle der autoritativen MATSim-CSV. Der
   Emissions-Extractor rechnet die Fahrzeug-km nun mit `link.getLength()` (Netzwerkattribut) statt
   Euklid-Knotendistanz — und trifft `drt_vehicle_stats` in **allen fünf** fertigen 1d-Läufen auf
   **0,001 %**: Rekonstruierte Pax-km + Fracht-km aus dem Fensterschnitt = CSV-Gesamtdistanz
   (48.824 / 47.089 / 48.697 / 48.773 / 47.160 km). Selbstrechnung und autoritative CSV sind also
   **dieselbe Zahl**, sobald die Länge stimmt; es gibt keinen Autoritätsverlust mehr abzuwägen.

   Damit ist auch der oft zitierte **„~3 % zu niedrige Event-Rekonstruktion" ein Artefakt der
   Euklid-Näherung**, nicht eine Eigenschaft der Rekonstruktion (die Luftlinie zwischen den
   Linkknoten ist kürzer als der modellierte Straßenverlauf). Wer künftig Event-Distanzen
   rekonstruiert, muss das `length`-Attribut nehmen; `geometry.load_link_geometry.length_m` ist für
   Distanz-KPIs untauglich und nur für Kartenzeichnung gedacht.

   **Die Entscheidung selbst ist damit nicht getroffen** — ob die drei km-KPIs korrigiert werden,
   bleibt offen und ist eine User-Entscheidung. Nur ihre Begründung braucht eine neue, falls sie
   bestehen bleiben soll.
2. **Das „von Hand korrigierbar"-Rezept (Subtraktion) stimmt nur für `drt_tour_hours_total`.**
   `service_ratio_active`, `fleet_utilisation_by_time`, `mean_pax_aboard` brauchen eine
   **Reskalierung** × `tour_h / (tour_h − freight_h)` (funktioniert nur, weil Exkursionen
   garantiert occupancy-0 sind); `fleet_utilisation_by_trips` ist aus den veröffentlichten KPIs
   **gar nicht** rückrechenbar (Segment-Zählung; Fracht-only-Fahrzeuge erzeugen ein
   unveröffentlichtes Level-0-Segment).
   **Behoben 2026-07-29 (`48bff7c`):** das Rezept ist korrigiert, und die `*_pax`-Zusatzzeilen für
   die reskalierbaren KPIs werden jetzt mechanisch mit emittiert; `fleet_utilisation_by_trips`
   ist dabei explizit als **unkorrigierbar** umklassifiziert (nicht bloß „schwierig").
   **Annotation 2026-07-31 (`c47fc80`):** die Reskalierung ist jetzt gegen **ihre eigene
   Begründung** geprüft, nicht mehr gegen sich selbst. Die bisherigen Tests rechneten dieselbe
   Formel wie die Produktion, waren also gegen eine mutierte Formel blind. Der neue
   Äquivalenztest leitet `mean_pax_aboard_pax` sekundenweise her — `freight_s` Sekunden aus dem
   0-Pax-Eimer entfernen (das ist der D2-Lockout, auf dem der Faktor `tour_h/(tour_h − freight_h)`
   überhaupt ruht) und über den Rest neu mitteln — und trennt das Ergebnis explizit von
   unkorrigiert, invertiertem Rescale und Subtraktion. Zwei Mutationen verifiziert. Am Wert selbst
   ändert sich nichts; belastbar ist er erst jetzt.
3. **Der Marker selbst ist zerbrechlich:** `meta/modular_contaminated_kpis` wird nur auf dem
   Event-Pfad geschrieben (`extract_drt.py:149/194`). Ein `--no-events`-Build oder ein Run ohne
   aufgehobene `output_events.xml.gz` publiziert alle kontaminierten KPIs **ohne jeden Marker**
   (end-to-end reproduziert); die Comparison-Page verliert den Marker-*Payload* und chartet
   `drt_vehicle_km` zugleich als Headline-Balken; die Run-Kacheln tooltippen „autoritativ" ohne
   Banner, obwohl die `warnbanner`-Präzedenz (Shared-Use) in derselben Datei existiert.
   **Behoben 2026-07-29:** der Marker ist jetzt CSV-/szenario-gebunden statt Event-gebunden und
   übersteht `--no-events` (`48bff7c`); die Comparison-Page rendert den Marker-Payload wieder, und
   die Run-Kacheln tragen das Kontaminations-Banner (`5fee8f1`).
   **Annotation 2026-07-31 (`c47fc80`):** `meta/fleet_file_missing` saß im **selben**
   Event-Zweig und ist jetzt ebenfalls draußen — es war derselbe Defekt an einer zweiten Flag,
   und die Fixwelle hatte nur die erste erwischt. Konsequenz für einen Leser: ein
   `--no-events`-Build ohne auffindbare DVRP-Fleet-Datei sagt jetzt in `kpis_long.csv`, dass
   `drt_vehicle_capacity`, `fleet_utilisation_by_time`, `fleet_utilisation_by_trips`,
   `service_ratio_shift` und `fleet_shift_hours` **wegen fehlender Fleet-Datei** fehlen — vorher
   fehlten sie stumm und ununterscheidbar von „dieser Build hat keine Events rekonstruiert". Die
   Flag ist eine Eigenschaft jedes DRT-Laufs, nicht 1d-spezifisch; sie steht hier nur, weil sie
   im selben Zweig wohnte.
4. **Vier weitere Konsumenten sind kontaminiert und unmarkiert** — ihre CSVs haben keinen
   Provenance-Kanal: `drt_tour_duration`-Verteilung, `occ_time`/`occ_segments`,
   `occ_km`/`drt_tour_distance` (+ `veh_km` in `build_kpis`), `kpi_vehicles.csv`
   `active_h`/`ratio_active`. Visuell dazu: die Karte zeichnet Exkursionen als *leere
   Pax-Touren*.
   **Behoben 2026-07-29 (`5fee8f1`):** neue Meta-Row `modular_secondary_contaminated` plus
   Render-Badges auf dem occ-Chart, dem Tourdauer-Chart und `_vehicle_chart`, dazu eine
   Legendenzeile auf der Karte. **Nicht gebadged, bewusste Scope-Grenze (Task-4-Adjudikation):**
   der `drt_tour_distance`-Verteilungschart — steht als Plan-Level-Scope-Entscheidung offen,
   nicht als übersehener Fall.

Behebung als Paket → BACKLOG „Kontaminations-Fixwelle 2". Bis dahin gilt verschärft: **keine
fahrzeugseitige 1d-Zahl aus Dashboard oder Sekundär-CSVs ins Paper übernehmen, ohne diesen
Eintrag daneben zu legen.**

### 2.15 1d Modular: schwächeres Zeitversprechen — Touren-Geometrie ist nicht vergleichbar

`trägt` · 2026-07-29 · **Paper-Caveat.** Konsequenz aus C4 (§1.2), hier als Limitation geführt,
weil sie im Plan stand und in den Limitations fehlte.
1d macht ein **schwächeres Zeitversprechen** als die LMD-Baseline — Zustellung am selben Tag
zwischen 07:30 und 21:00 statt innerhalb einer Welle —, und das ist eine bewusst gesetzte
**Konzepteigenschaft** (Nutzerentscheidung 2026-07-28), kein Nebeneffekt der Umsetzung. Weil
jsprit für 1d dadurch ein anderes Fahrzeugfenster bekommt (dazu die 216er-Kapsel und der
3,5-h-Cap), schneidet es die 1d-Touren **strukturell anders** als die Baseline-Touren. Der
Vergleich 1d ↔ LMD-Baseline läuft deshalb über **δ/Pakete und operative KPIs**, **nicht** über
Tourenzahl, Tourlänge oder km je Paket.

> **§2.16–§2.23: Befunde des Paper-Readiness-Reviews vom 2026-07-29** (drei unabhängige
> Reviewer-Läufe: Java-Tiefenreview, Methodik-Review, Python-KPI-Review; Volltexte unter
> `.superpowers/sdd/2026-07-27-1d-modular-capsule-swap/paper-review/` — **untracked**, bei
> `git clean -fdx` weg). Alle tragenden Behauptungen wurden vor Eintrag hier gegen den Code
> nachgeprüft. Zugehörige Arbeitspunkte → BACKLOG `[H]` 1d.

### 2.16 1d Modular: δ ist links-zensiert — jsprit-Unassigned sind unsichtbar

`trägt` (Struktur verifiziert; Größe NEEDS-RUN) · 2026-07-29 · **Wichtigster offener Punkt vor
dem θ-Sweep; von zwei Reviewern unabhängig gefunden.**
`parcels_planned` = Summe über jsprits **zugewiesene** Touren. Jobs, die jsprits beste Lösung
unter 3,5-h-Cap und Tagesfenster nicht einplanen konnte, landen als Carrier-Attribut in der
Preprocessing-Datei (`LausitzFreightPreprocessor.recordUnassignedJobs:296/311-315`) und
verschwinden dann aus jeder Rechnung: keine der fünf Conservation-Identities beginnt vor der
Zuweisung, `extract_modular.py` liest das Attribut nicht, und der einzige Publisher von
`parcels_unassigned` (`extract_freight.py`) ist auf das CarrierModule-TSV gegattert, das 1d
designgemäß nie erzeugt (`build_kpis.py:47/78-79`). **δ = parcels_planned − parcels_served ist
damit eine Untergrenze der Nichtzustellung auf zensierter Nachfragebasis.** Verschärfung: der
**Tour-Cap ist Sweep-Parameter** und verändert selbst, was jsprit verwirft
(`MaxRouteDurationConstraint`, Priority.CRITICAL) — die Cap-Arme 12600 vs. 25200 s teilen also
nicht garantiert denselben Nenner, und nichts in irgendeiner CSV würde das anzeigen. Der einzige
gemessene Wert „Unassigned = 0" (§1.3) stammt vom **7,5-h**-Cap der Van-Typen, nicht vom
3,5-h-Cap. Gegenmittel (BACKLOG): `parcels_unassigned_jsprit` publizieren + Identity 0
(`parcels_demand == parcels_planned + parcels_unassigned_jsprit`), oder bei der Konversion laut
scheitern, wenn die gerouteten Carrier Unassigned tragen.

**Behoben 2026-07-29** (Commits `9e4d9da`/`20bdd4e`): `parcels_demand` + `parcels_unassigned_jsprit`
+ `parcels_missed_overlay` stehen jetzt in `modular_tour_stats.csv`, Identity 0 ist geprüft — in
Java als WARN (nie Abbruch, User-Entscheidung) und identisch in Python. Java-Identity-0
(Toursummen-Basis, Konversionszeit) und Python-Identity-0 (PLANNED-Event-Basis, Extraktionszeit)
können in der Randkonfiguration QSim-Ende vor ~07:16 (Tour nie aktiviert) auseinanderfallen — dann
warnt Java, Python sieht eine kleinere parcels_planned-Basis; im Produktionssetup (QSim bis 36:00)
unerreichbar.

### 2.17 1d Modular: was ein Einzellauf trägt — gepaarte vs. ungepaarte Vergleiche

`trägt` · 2026-07-29. Jede 1d-Frachtgeometrie-Kennzahl (`deadhead_km_planned`,
`service_km_planned`, Tourenzahl → `swaps_completed`, `retooling_hours`,
`freight_vehicle_hours`) erbt den §2.1-Rauschboden aus **einem** jsprit-Solve (Seed 4711 — laut
§2.1 „beliebig, nicht gut", distanzpessimistisch); der 1d-Validierungsplan enthält **null
Replikation**, MATSim-seitig ebenso. Konsequenz, präzise:
- **Übersteht einen Einzelseed-Einwand:** der θ-Sweep *innerhalb eines Caps* — identischer
  jsprit-Plan, identischer MATSim-Seed, nur θ variiert → monotone θ-Antworten (δ vs. θ,
  Pax-Wartezeit vs. θ) sind als **gepaarte** Vergleiche einer Realisierung berichtbar.
- **Übersteht nicht:** absolute km-/Stunden-Niveaus; der **Cap-Vergleich** 12600 ↔ 25200 (zwei
  unabhängige jsprit-Solves; §2.1 zeigt ±30 % km je Carrier allein zwischen Seeds — auch die
  D5-„cap-invariante Stunden"-Überschlagsrechnung ist keine Messung); jede Behauptung, ein θ-
  oder Cap-Effekt auf km-KPIs übersteige das Rauschen.
Die Berichtsregel §1.5 (≥10 Runs, Mittelwert + Min/Max) gilt explizit auch für 1d; im Methods-
Kapitel ist zu deklarieren, welche Vergleiche gepaart und welche ungepaart sind → BACKLOG
Multi-Run-Aggregation.

### 2.18 1d Modular: der Expiry-Pre-Check ist eine Heuristik, keine Schranke

`trägt` (Mechanismus; Richtung/Häufigkeit NEEDS-RUN) · 2026-07-29.
Der Javadoc-Anspruch in `ModularTourDispatcher.java:48-53`, die Splicer-Vervollständigung sei
gegenüber dem Expiry-Pre-Check „always larger", ist ein **Overclaim**: garantiert fehlt dem
Pre-Check nur die Anfahrt; ansonsten sind jsprits Car-Netz-Zeit (Van-Speed, Freifluss) und die
DRT-geroutete Zeit (ab Iteration > 0 beobachtete Reisezeiten, anderes Link-Set) **nicht
geordnet** — Link-Snapping kann Etappen auch verkürzen. Nahe `latestEnd` kann darum eine noch
machbare Tour als EXPIRED verbucht werden: die Fehlattribution („Gate zu eng" vs. „Tour passte
nie"), die die SPLICE_REJECTED/EXPIRED-Trennung verhindern soll, **in Gegenrichtung** — auf dem
Sweep, der das Hauptinstrument ist. Wirkung vermutlich klein (nur das schrumpfende Fenster nahe
`latestEnd`), aber unquantifiziert. Fürs Paper: Pre-Check als Heuristik beschreiben; zur
Quantifizierung `plannedDuration` je Tour ins CSV exportieren (Scatter geplant vs. geroutet).
Rand dazu (Perf, nicht Korrektheit): eine festhängende pendende Tour wird jeden offenen Simstep
komplett neu geroutet (N+2 Router-Queries pro Angebot).

**Annotation 2026-07-29 (`2c00e8d`):** der Javadoc-Overclaim in `ModularTourDispatcher.java` ist
entschärft. **Aber** derselbe Wortlaut existiert weiterhin als **Code-Kommentar** (nicht Javadoc)
in `ModularTourDispatcher.dispatch()` (~:164-165) — das war explizit außerhalb des Datei-Scopes
dieser Task (nur `:44-59`, s. Task-6-Bericht). Als `[L]`-Backlog-Einzeiler erfasst.

**Annotation 2026-07-31 (`d386e18`):** das Kommentar-Duplikat ist weg, die Rücknahme damit
vollständig — der Kommentar trägt nur noch das KPI-Zuordnungsargument und verweist für den
Mechanismus aufs Javadoc, statt ihn zweitzuschreiben. Dass ein Overclaim eine Korrektur
überlebt, weil er an zwei Stellen stand, ist der eigentliche Befund; eine Aussage über die
Zahlen ändert sich hier nicht.
**Der Perf-Rand ist ebenfalls behoben, und zwar so, dass er kein Verdikt verschiebt:**
`ModularTourScheduler` prüft vor der Routung eine **zeitunabhängige untere Schranke** der Kette
(2 × 420 s Rüstzeit + alle Servicezeiten + Free-Flow-Fahrzeit Depot→Stops→Depot, je Tour
gecacht). Reißt schon die Schranke das Envelope, ist die Ablehnung bewiesen, und die N+2
Router-Queries entfallen. Bewusst **keine** Wiederverwendung eines früheren Neins: das würde
Monotonie in der Abfahrtszeit unterstellen, die gebinnte DVRP-Fahrzeiten nicht garantieren
(Nicht-FIFO an Bin-Grenzen), und könnte einen machbaren Splice verschlucken — also genau die
Fehlattribution vergrößern, um die es in diesem Abschnitt geht. Die Schranke braucht nur
„eine Linkfahrzeit liegt nie unter `length/freespeed`". `tours_rejected_at_splice`,
`tours_expired_pending` und jede daraus abgeleitete Zahl bleiben unverändert; ein
differentieller Test über den Machbarkeits-Übergang und die beiden 1d-End-to-End-Tests halten
das fest.

### 2.19 1d Modular: Kapsel- und Swap-Infrastruktur ist unbeschränkt modelliert

`trägt` · 2026-07-29 · **Paper-Caveat, Limitation-Absatz nötig.**
Das Modell nimmt unausgesprochen an: (a) unbegrenzter Kapselvorrat an allen 7 Depots, (b) jede
Kapsel ab 07:30 fertig kommissioniert, (c) **unbegrenzt parallele Swap-Plätze** — beim bewusst
akzeptierten 07:16-Surge können ~(1−θ)·Flotte Fahrzeuge nahezu gleichzeitig an 7 Depots
eintreffen und alle in exakt 420 s wechseln, ohne Warteschlange —, (d) abgestellte Pax-Kapseln
binden nichts. Für ein Kapselwechsel-Paper ist die Swap-Infrastruktur der Konzeptkern; die
DLR-/U-Shift-Community fragt als Erstes nach Kapselzahl und Swap-Bays, und das Modell kann es
nicht beantworten, weil die Ressource nicht existiert. Billiges Gegenmittel aus vorhandenen
Events: **Peak gleichzeitiger Swaps je Depot** (SWAP_DONE-Zeitstempel, 15-min-Bins) ausweisen —
macht aus der unsichtbaren Annahme eine bezifferte Infrastrukturanforderung.

### 2.20 1d Modular: die Tourplanung optimiert Baseline-Van-Ökonomie, nicht die 1d-Kosten

`trägt` · 2026-07-29. jsprit partitioniert die 1d-Touren unter **geklonter Van-Ökonomie**
(inkl. Fixkosten, `FleetSize.INFINITE` → Fixkosten ≈ Pro-Tour-Kosten), während 1d pro Exkursion
real 2 × 420 s Rüstzeit plus An-/Rückfahrt-Deadhead von der Position des Idle-Fahrzeugs zahlt —
beides kennt die Zielfunktion nicht. Tourenzahl und -schnitt (→ Swaps, Rüstzeit, Deadhead) sind
also unter dem *falschen* Kostenmodell optimal; die berichteten Modularitätskosten sind eine
**Obergrenze unter dieser Tour-Partition**. Die Richtung ist konservativ gegen 1d — als Argument
nutzbar, aber nur, wenn es im Methods-Kapitel steht. (Die Klonung selbst bleibt als
Vergleichbarkeitsentscheidung gegenüber der LMD-Baseline richtig; Ausblick = Ein-Pool-
Sensitivität, BACKLOG.)

### 2.21 Szenarienvergleich 1c/1d/Baseline: drei Lieferversprechen, Netto vs. Brutto, Sitzplatz-Confound

> **Nachtrag 2026-09-10 (§2.66):** diese Entscheidung stellte nur `delivery_rate` auf brutto um und liess `parcels_handled`, `parcels_per_vehicle_km` und den Kostennenner bewusst netto. Dieser Rest ist inzwischen ebenfalls gestrichen — die Zahlen unten, die auf 5.665 Paketen stehen, sind entsprechend zu lesen.

`trägt` · 2026-07-29 · erweitert §2.15 um die Punkte, die dort fehlen.
1. **Drei Versprechen:** die LMD-Baseline plant 08:00–20:00 (`LmdCarrierBuilder:43-45`),
   Shared-Use nach M5 B2B 07:30–17:00 / B2C 07:30–20:00 (§1.2), 1d einheitlich **07:30–21:00
   auch für B2B** (`Modular.java:21-22`). δ ist über Szenarien also **nicht dieselbe Größe**:
   1d darf ein B2B-Paket um 20:30 als „served" zählen, das unter M5 gar nicht zulässig wäre.
   Eine versprechens-robuste Zerlegung (z. B. „B2B bis 17:00 zugestellt") ist derzeit
   **strukturell unmöglich**, weil `ModularFreightTour.Stop` keinen Sendungstyp trägt und die
   CSV ihn folglich nicht ausweist. Entweder Fenster an M5 angleichen (eine Zeile am
   `runModular`-Aufruf, C4 neu argumentieren) oder Versprechens-Tabelle ins Methods-Kapitel und
   Querschnittsclaims auf versprechens-robuste KPIs beschränken.
   **Annotation 2026-07-29:** durch die 21:00-Entscheidung (§1.2) ersetzt sich die
   Versprechens-Asymmetrie 1c↔1d — sobald 1c auf 21:00 umgebaut ist (BACKLOG `[H]`), fahren
   beide dasselbe Fenster. Die Baseline (08:00–20:00) bleibt davon unberührt verschieden → der
   Baseline-Vergleichs-Caveat oben **bleibt** in voller Stärke stehen. Der B2B/B2C-je-Stop-Export
   als versprechens-robuste Zerlegung ist damit **obsolet** (bewusst nicht gebaut).
2. **Netto vs. Brutto:** die Baseline-`delivery_rate` rechnet Not-at-home-Misses heraus
   (`extract_freight.py:126`); 1d würfelt **dasselbe Overlay** (`runModular:202-205`,
   deterministischer Seed), aber `parcels_served` zählt Zustell*versuche* brutto — kein 1d-KPI
   verrechnet die Misses (`extract_modular.py` kennt sie nicht). Jede Tabelle
   Baseline-Zustellquote neben 1d-served/planned vergleicht netto gegen brutto. Solange zudem
   §2.5 (−14 %-Quotenrätsel) offen ist: **keine absoluten Zustellquoten berichten, nur Deltas.**
   **Annotation 2026-07-29 (`9e4d9da`):** `parcels_missed_overlay` wird jetzt exportiert — eine
   Netto-Rechnung für 1d ist damit möglich. Die §2.5-Quarantäne für *absolute* Zustellquoten
   bleibt unverändert bestehen.
   **Annotation 2026-07-31 (chid600w21/basew21 gemessen):** der 1c-Kanal hat **nirgends** ein
   Overlay — weder Java-seitig (`LmdCarrierBuilder` ist der einzige Implementierungsort,
   `shareduse/**` referenziert es nicht) noch in `extract_shareduse.py`. Das ist M10-konform
   („raw 100 % in beiden Armen", 1c-Plan M10), aber die **KPI-Schicht mischt die Konventionen**:
   `delivery_rate` der Baseline ist *netto* (Overlay als Miss verbucht, basew21 93,61 %),
   `delivery_rate_total` von 1c ist *brutto/operativ* (chid600w21 93,72 %). Der
   Beinahe-Gleichstand ist eine **Mechanismus-Koinzidenz** (Overlay ~6,4 % vs. χ-Gating ~6,3 % —
   alle 218 verfallenen chid600w21-Segmente waren χ-geblockt), keine Parität. M10-konform
   gelesen: Baseline operativ ≈ 100 % (`unassignedParcels=0`), 1c 93,7 % → die Integration
   kostet ~6,3 pp Zustellquote. Für jede Vergleichstabelle gilt: je Arm dieselbe Konvention
   (brutto/operativ überall, Overlay als separate Zeile) → BACKLOG `[M]`. §2.5-Quarantäne
   (nur Deltas berichten) unverändert.
   **✅ ENTSCHIEDEN + UMGESETZT 2026-08-10 (User): das Overlay ist kosmetisch, die Baseline ist
   operativ 100 %.** Begründung des Users: im POC wird weder der Rücktransport noch die
   Ersatzzustellung an der Packstation simuliert, also ist ein Not-at-home-Miss kein
   Zustellausfall des *Konzepts*, sondern eine nicht modellierte Folgeprozess-Annahme. Solange
   `parcels_unassigned = 0` ist — bei `FleetSize.INFINITE` legt jsprit immer ein Fahrzeug nach,
   ein Ausfall entstünde nur bei echter Einzel-Infeasibility — ist die Baseline definitionsgemäß
   bei 100 %. Umsetzung: **ein** KPI-Name `delivery_rate` in allen drei Armen, kpi_group
   `freight`, Basis „zugestellt / Nachfrage, Overlay NICHT abgezogen"
   (`extract_freight.py`, `extract_modular.py` — der Arm hatte vorher **gar keine** Quote, nur
   `delta_share_*` —, `extract_shareduse.py` als Alias auf `delivery_rate_total`). Der Netto-Wert
   bleibt als `delivery_rate_net_overlay` erhalten, `parcels_handled` und
   `parcels_per_vehicle_km` bleiben bewusst netto, weil `parcels_handled` der Nenner von
   `economics.freight_cost_per_parcel` ist und die €-Kennzahl sich nicht still mitverschieben
   soll (die Kostenfunktion wird separat überarbeitet → BACKLOG `[H]`; nach der Umstellung
   fällt sie von 2,06 auf ~1,92 €/Paket). _Nachtrag 2026-09-28:_ `freight_cost_per_parcel` gibt
   es nur noch im Hannover-Platzhalter. Lausitz führt stattdessen `cost_per_parcel` aus C, und
   zwar nur dort, wo die Van-Flotte getrennt ist. Der Nenner ist ebenfalls `parcels_handled`
   (§2.6).
   **Mit-behobener Geschwisterdefekt:** `extract_freight_provider.py` rechnete `delivery_rate`
   ebenfalls netto — eine Provider-Tabelle auf anderer Basis als ihre eigene Headline. Lehre
   (vgl. [[feedback-test-discrimination]]): wer eine Quote auf falscher Basis findet, sucht im
   selben Zweig nach der zweiten.
   **Was sich dadurch an den Zahlen ändert — das Vorzeichen der Kernaussage.** Wie bisher
   exportiert las die Reihe *Baseline 93,6 % (netto) · 1c 93,7 % · 1d 97,9 %*, also
   „integriert ≥ Baseline". Auf einer Konvention lautet sie **Baseline ~100 % · 1d 97,9 % ·
   1c 93,7 %**, also 1d −2,1 pp und 1c −6,3 pp gegen die Baseline. Für 1d ist zusätzlich
   nachgerechnet, dass `parcels_served` wirklich brutto ist: auf `m1d010` beträgt die Fehlmenge
   126 Pakete, das ausgewiesene Overlay 393 — es kann darin also nicht enthalten sein.
   Der Limitations-Satz fürs Paper: *Rücktransport und Ersatzzustellung sind nicht modelliert;
   die Baseline-Quote ist eine Aussage über jsprit-Machbarkeit, nicht über Empfängerverhalten.*
   §2.5-Quarantäne (nur Deltas berichten) unverändert.
3. **1c↔1d-Confound:** 1c fährt 8 Sitze + 20 Paketslots (M1), 1d 10 Sitze (D3) — beides einzeln
   richtig entschieden, zusammen heißt es: jeder **direkte** 1c↔1d-Pax-Vergleich vermengt
   Mechanismus- und Kapazitätseffekt (20 % Sitzdifferenz). Vergleichsdesign sternförmig über die
   gemeinsame 10-Sitzer-Baseline; direkte 1c↔1d-Zahlen nur baseline-normalisiert.
   Klein dazu: `occ_*`/`fleet_utilisation_*` beschreiben auf 1d eine **andere
   Fahrzeugpopulation** (Fracht-only-Fahrzeuge erhalten ein Level-0-Segment), und die
   „Freight-Stopps je Stunde"-Zeitreihe ist auf 1d **strukturell leer** (D7: Modular-Stopps
   emittieren keine `actstart`-Events) — ein 1d-Arm liest sich dort fälschlich als „keine
   Frachtaktivität".

### 2.22 1d Modular: Konstrukt-Label und die D8-Begründung

`trägt` · 2026-07-29.
1. **Getestet wird eine Kapselwechsel-Dispatchpolitik, nicht das U-Shift-Fahrzeug.** Alle
   U-Shift-spezifischen Eigenschaften sind (jeweils dokumentiert und einzeln vertretbar)
   neutralisiert: 10 Sitze statt 8 (D3), Speed/Kosten vom Spender-Van, Fahrerökonomie
   unverändert, Autonomie ausgeklammert (§4.4), 420 s Rüstzeit **eigene Annahme ohne
   unabhängige Quelle**, 216 aus Paper 1 übernommen. In Summe: Framing „U-Shift-inspiriertes
   modulares Kapselkonzept", nicht „U-Shift-Bewertung"; Rüstzeit-Sensitivität 2–15 min (Spec
   §11) einplanen oder prominent als Future Work; 216er-Quelle sauber zitieren.
2. **Die D8-„nie bindend"-Arithmetik ist defekt.** „216 × 2 min = 7,2 h > jeder Cap"
   (`Modular.java:12-14`) ignoriert den **15-min-Deckel pro Stopp**
   (`LmdCarrierBuilder:176-178,212`): ein Stopp mit 81 Paketen (§2.8-Maximum) kostet 15 min,
   nicht 162 min — drei solcher Stopps wären 243 > 216 Pakete in 45 min Dwell. Ob Kapazität je
   bindet, hängt an der Nachfragekonzentration (NEEDS-RUN; `max_parcels_per_tour` ausweisen).
   Falls sie bindet, wirkt es konservativ gegen 1d (mehr, kürzere Touren → mehr Swaps/Deadhead).
   D8 umformulieren: „bindet selten; wo doch, konservativ" — nicht „nie", solange die eigene
   Dwell-Regel die Rechnung widerlegt.
   **Annotation 2026-07-29 (`9e4d9da`):** `max_parcels_per_tour` wird jetzt je Run exportiert —
   der D8-Beleg liegt damit pro Lauf vor, statt NEEDS-RUN zu bleiben. Design-Spec-D8 ist
   entsprechend umformuliert (→ [Design](superpowers/specs/2026-07-27-1d-modular-capsule-swap-design.md)
   §10 D8).
   **Annotation 2026-10-02 (externes Review, Inkonsistenz 1): „bindet selten" hält nicht.**
   Gemessen über die 33 lokalen 1d-Läufe: `max_parcels_per_tour` = 216, also Kapsel exakt voll, in
   `d1d_dep1`, `d1d_nopart`, `d1d_nopart_s2`; 214–215 in 18 weiteren, darunter allen
   `d1d_f130_d30_*`-Seeds, den Budget-Armen und der `d1d_dep7_*`-Reihe außer `dur20`. Darunter
   liegen `d1d_dep3` (210), die Läufe mit `dur20` bzw. `d25`–`d45` im Tag (83–195) und die frühen
   Läufe `f1xxt0xx`, `ctrl1d`, `m1d050`, `poc1d` (99–120). Dass bei 214 die
   Kapazität begrenzt und nicht die Zeit, ist naheliegend, aber nicht direkt gemessen: dazu müsste
   man die Dauer der vollen Touren gegen den Cap legen. Die Richtung aus Punkt 2 bleibt
   (wo die Kapazität bindet, wirkt sie konservativ gegen 1d). Der Kommentar `Modular.java:12`
   behauptete noch „DOCUMENTED NEVER-BINDING" und ist korrigiert.

### 2.23 1d Modular: Definitionskonventionen fürs Methods-Kapitel

`trägt` · 2026-07-29. Nichts hiervon ist falsch — aber nichts davon ist selbstverständlich, und
jede dieser Konventionen ändert, wie eine Zahl zu lesen ist:
- **θ (Idle-Gate):** momentaner, flottenweiter Idle-Anteil, jeden Simstep **vor** dem
  Delegate-Optimizer geprüft; strikt `>` (darum ist θ=1,0 der Nie-Arm). **Nenner = alle
  registrierten Fahrzeuge** (`ModularTourDispatcher.java:139`) — auch solche, die nie idle sein
  können; heute vakuos (Fenster 0–86400), bei realen Schichtfenstern schlösse das Gate
  systematisch zu früh.
- **Fahrzeugwahl:** euklidisch nächstes Idle-Fahrzeug zum Depot, **ein** Kandidat pro Tick, kein
  Fallback auf den zweitnächsten; ein euklidnah-aber-netzfernes Fahrzeug kann eine Tour
  theoretisch bis zum Expiry aushungern (fürs Hoyerswerda-Netz unbelegt).
- **„late":** STOP_SERVED wird am **Dwell-Ende** bewertet (`ModularKpiHandler:242`) — Dwell
  20:59–21:03 zählt alle Pakete des Stopps als late. `tours_completed_late` misst die
  **Fahrzeugrückkehr** (Swap-Back-Ende), nicht die Zustellung → `parcels_served_late` ist die
  Versprechens-KPI, `tours_completed_late` Betriebsdiagnostik. Der Dispatch-Envelope verlangt
  Rückkehr + Swap-Back ≤ 21:00 — strenger als das Lieferversprechen, Richtung konservativ.
- **Look-ahead:** flach 420 + 420 s statt des im Parent-Spec angedachten gerouteten
  Anfahrt-Schätzers — faktisch Konkretisierung **C10** (unter C4 folgenlos, weil alle Touren ab
  ~07:16 pending sind); im Design-Spec nachtragen.

**Annotation 2026-07-29:** C10 ist im Design-Spec nachgetragen
(→ [Design](superpowers/specs/2026-07-27-1d-modular-capsule-swap-design.md) §10); die
„late"-Konvention (STOP_SERVED am Dwell-Ende, `tours_completed_late` vs. `parcels_served_late`)
steht jetzt auch im `ModularKpiHandler`-Javadoc (`2c00e8d`); die `open_freight_windows`-Diagnostik
für offen gebliebene Fracht-Fenster existiert (`5a8d88f`, Meta-Row in `extract_drt._modular_rows`).

### 2.24 1c Co-Riding: marginale Emissionszurechnung ist nicht ohne Rerun erreichbar

`trägt` · 2026-07-31. Die naheliegende Zurechnung für 1c — „die von der Parcel-Insertion
verursachten Umwege gehören der Fracht, der Rest den Fahrgästen" — setzt Kenntnis der geplanten
Tour **vor** der Insertion voraus. Diese Größe **wird in 1c berechnet**, ist aber nicht
abrufbar. Drei Befunde:

1. **Die Größe existiert und ist genau die richtige.**
   [`ChiGateInsertionCostCalculator.calculate()`](../parcel-demand-2-matsim-pipeline/src/main/java/hagrid/integrated/shareduse/ChiGateInsertionCostCalculator.java)
   bildet `detourOnly = max(0, detourTimeInfo.getTotalTimeLoss() − ownDwellSeconds(request))` —
   also den marginalen, um die Eigenbedienzeit bereinigten Umweg der Parcel-Insertion. Das ist
   das χ-Gate-Kriterium selbst.
   ⚠️ **Formel überholt 2026-08-13:** genau diese Summenform war fehlerhaft (ein mitgenommenes
   Bein bezahlte echten Umweg auf dem anderen); jetzt je Bein gegen dessen eigene, auf den
   Fahrplanboden gehobene Standzeit → §2.35. Die *Aussage* dieses Punktes bleibt: die Größe
   existiert im Gate und ist die richtige — sie ist es jetzt sogar genauer.
2. **Nur die *blockierten* Insertions werden protokolliert.** `ChiGateStats` führt
   `blockedAttempts` und `blockedSegments`; für eine **angenommene** Insertion wird `detourOnly`
   berechnet, gegen χ geprüft und dann verworfen. Genau die Fälle, die man für die Zurechnung
   bräuchte, hinterlassen keine Spur.
3. **Die Distanz existiert, ist aber nicht durchgereicht** (korrigiert 2026-07-31 gegen
   `drt/dvrp-2025.0-PR3552-sources.jar`). `OneToManyPathSearch.PathData` hält den vollständigen
   Link-Pfad (`ImmutableList.copyOf(path.links)`, ggf. lazy über `pathSupplier`) — die marginale
   **Distanz** wäre also durch Summieren von `link.getLength()` verfügbar, **ohne neues Routing**.
   Sie kommt nur nicht am Gate an: `InsertionCostCalculator.calculate(DrtRequest, Insertion,
   DetourTimeInfo)` bekommt lediglich die Waypoint-Links und die Zeitverluste; die `PathData`
   liegen eine Ebene höher in `InsertionWithDetourData.InsertionDetourData` und werden nicht
   weitergegeben. **Wichtig:** die Zeit lässt sich *nicht* per km ÷ v in Distanz zurückrechnen —
   die Reisezeiten kommen aus dem Dijkstra-Baum mit link-individuellen `TravelTime`-Werten, eine
   aggregierte Durchschnittsgeschwindigkeit würde das verschmieren. Der Weg ist die Link-Summe,
   nicht die Division.
4. **`calculate()` läuft für jede evaluierte Kandidaten-Insertion**, nicht nur für die gewählte;
   ein naives Logging erzeugt Dutzende Werte pro Request ohne Kennzeichnung des Gewinners. Man
   müsste am Commit-Punkt der Insertion ansetzen, nicht am Bewertungspunkt.

**Aufwand also: Java-Eingriff in den DRT-Insertion-Pfad (PathData bis zum Gate durchreichen bzw.
am Commit-Punkt hooken) + kompletter 1c-Rerun.** Und selbst dann
bleibt ein methodisches Problem, das kein Logging löst: **marginale Kosten sind
reihenfolgeabhängig und summieren sich nicht zum Ganzen.** Der Grenzumweg von Paket B hängt davon
ab, dass Paket A schon eingeplant ist; Σ marginal(Fracht) + Σ marginal(Pax) ≠ Gesamt-km. Der
Rest ist der Verbundvorteil des gemeinsamen Routings — also genau die Größe, die das Paper
messen will. Sie per Konstruktion einer Seite zuzuschlagen wäre zirkulär.

**Vorbemerkung zum Bedarf:** die Kernaussage des Papers braucht **gar keine Zurechnung**.
„Integration spart X % CO₂e" ist ein Systemvergleich — 1c-Gesamt gegen (Baseline-Pax-DRT +
Baseline-LMD-Fracht). Eine Aufteilung braucht man erst für *spezifische* Intensitäten (kg CO₂e je
Paket bzw. je Fahrgast). Die folgenden Optionen sind nach Aufwand geordnet:

**D — Allokationsfrei plus Intervall (Untergrenze, immer verfügbar, kein Rerun).**
`total_*` berichten, dazu die beiden Extremzurechnungen (Verbund-km vollständig Pax bzw.
vollständig Fracht) als Bandbreite. Null Annahmen, dafür weit. Zusätzlich als belegte Schranke:
χ ist der policy-seitige Deckel des Umwegs pro Insertion, also frachtverursachter Zeitumweg
≤ (angenommene Parcel-Segmente) × χ. **NEEDS-CHECK:** ob die Zahl angenommener Segmente in den
`SharedUseKpiHandler`-KPIs steht.

**A — Verbunddifferenz gegen einen Pax-only-Zwillingslauf — VERWORFEN, siehe §3.9.**
Nicht aus Kostengründen (das Kontrafaktum hängt nicht am Frachtparameter, `ctrl1d` bzw. der
χ<0-Pfad decken je einen ganzen Sweep ab, Zusatzkosten null), sondern weil die Differenz im
Rauschen verschwindet und das falsche Vorzeichen trägt.

**B — Shapley-Aufteilung mit zwei Spielern — VERWORFEN, siehe §3.9.**
Setzt feste Spieler voraus. Die Pax-Seite ist bei 150 Iterationen mit Modenwahl endogen und
schrumpft zwischen `v(pax)` und `v(beide)` um 15 % — dann ist „Pax" nicht derselbe Spieler und
die Formel rechnet, ohne etwas zu bedeuten.

**C — Physikalische Anteilszurechnung (kein Rerun, aber willkürliche Basis).**
Emissionen je Link nach Masse bzw. Belegungsslots an Bord aufteilen. Summiert konstruktionsgemäß
auf, braucht kein Kontrafaktum, und ist **direkt gemessen** — also rauschunempfindlich. Preis: das
Ergebnis hängt von der gewählten Basis ab (Masse? Slots? Sitze?). Als Aufteilung brauchbar, wenn
die Basis offen deklariert wird; als alleinstehende Kernzahl schwach.

**M — Marginale Insertion mit Java-Hook (teuer, aber methodisch solide).**
Wie oben beschrieben: `PathData` bis zum Gate durchreichen bzw. am Commit-Punkt hooken, Link-Längen
summieren, 1c-Rerun. Relativ zu A/B ist diese Variante **besser gestellt, nicht schlechter**: sie
misst pro Insertion *innerhalb eines Laufs*, bildet also keine Differenz zweier Läufe und erbt
keinen Replanning-Drift. Es bleibt der nicht-summierende Verbundrest.

**Entschieden (User, 2026-07-31): D als Boden + C mit Masse als Basis.** Spezifische Intensitäten
(CO₂e je Paket / je Fahrgast) sind als potenziell wertvoll eingestuft, also wird C implementiert,
nicht nur vorgehalten. M bleibt vorgehalten für den Fall, dass eine echte Marginalaussage verlangt
wird. A und B nicht verwenden (§3.9). Leitsatz: **direkt gemessene Größen schlagen Differenzen
zweier Läufe.** Caveats der Massenbasis: §2.26.

Verwandt: §2.3 („χ ist eine untere Schranke, nicht der Umweg"), §2.4 (was bei Pax-KPIs unter
Co-Riding unkorrigierbar bleibt), §2.17 (gepaarte vs. ungepaarte Vergleiche), §2.25
(Pax-Verdrängung), §3.9 (Verwerfung von A/B).

### 2.25 1d Modular: die Fracht verdrängt Pax-Bedienung, sie addiert nicht nur Fahrleistung

`trägt` · 2026-07-31. Gemessen an `drt_vehicle_stats_drt.csv`, Iteration 150, alle Läufe 120
Fahrzeuge:

| Run | Pakete zugestellt | DRT-Gesamtdistanz | bediente Pax-Distanz | Leerfahrtquote | d_p/d_t | l_det |
|---|---|---|---|---|---|---|
| `ctrl1d` | 0 | 48.824 km | 99.353 km | 0,12 | 2,03 | 0,71 |
| `m1d010` | 5.894 | 47.089 km | **84.065 km (−15,4 %)** | **0,22** | 1,79 | 0,80 |
| `m1d020` | 2.261 | 48.697 km | 93.496 km (−5,9 %) | 0,16 | 1,92 | 0,75 |
| `m1d030` | 551 | 48.773 km | 97.786 km (−1,6 %) | 0,14 | 2,00 | 0,72 |
| `m1d050` | 1 | 47.160 km | 97.949 km (−1,4 %) | 0,11 | 2,08 | 0,69 |

**Der Befund:** bei vollem Frachtbetrieb (`m1d010`, 98 % Zustellquote) bedient dieselbe Flotte
**15,4 % weniger Pax-Distanz**, die Leerfahrtquote steigt von 0,12 auf 0,22, und die
Pax-Distanz je Fahrzeug-km (`d_p/d_t`) fällt von 2,03 auf 1,79. Die Fracht hat Pax also teilweise
**verdrängt**, statt Fahrleistung zu addieren. Der Effekt ist monoton in der Frachtmenge
(−1,4 / −1,6 / −5,9 / −15,4 %) und liegt bei `m1d010` und `m1d020` klar außerhalb des Rauschbands,
das `m1d050` mit einem einzigen zugestellten Paket auf ~±1,5 % abgrenzt.

**Warum das entsteht:** über 150 Iterationen mit Modenwahl ist die Pax-Nachfrage endogen. Sind die
Fahrzeuge in Frachtfenstern gebunden, verschlechtert sich das Pax-Angebot, Agenten wandern ab — der
Endzustand ist ein anderes Gleichgewicht, nicht dieselbe Pax-Nachfrage mit Fracht obendrauf.

**Annotation 2026-07-31 — der Regimesplit macht die Verdrängung erst sichtbar, und sie ist viermal
so groß wie die Gesamtdistanz suggeriert.** Mit dem implementierten Fensterschnitt (Plan Task 5b/6)
lässt sich die DRT-Gesamtdistanz jetzt in **Fracht-km und Pax-bedienende km** zerlegen:

| Run | Gesamt (`drt_vehicle_stats`) | Fracht (Fensterschnitt) | **Pax-bedienende Fzg-km** | Gesamt vs. ctrl1d | **Pax-km vs. ctrl1d** |
|---|---|---|---|---|---|
| `ctrl1d` | 48.824 | 0 | 48.824 | — | — |
| `m1d010` | 47.089 | 5.616,5 | **41.473** | −3,6 % | **−15,1 %** |
| `m1d020` | 48.697 | 2.517,7 | 46.179 | −0,3 % | −5,4 % |
| `m1d030` | 48.773 | 704,9 | 48.068 | −0,1 % | −1,6 % |
| `m1d050` | 47.160 | 13,5 | 47.146 | −3,4 % | −3,4 % |

**Die naive Lesart der Fahrzeug-km unterschätzt die Verdrängung um mehr als das Vierfache**
(−3,6 % gegen −15,1 %), weil die Gesamtdistanz die Fracht-km *enthält*: der Pax-Rückgang wird vom
Fracht-Zuschlag kaschiert. Das ist genau der Kanal, den §2.14 als „not corrected" führt — er ist
mit dem Fensterschnitt geschlossen. Bemerkenswert: die Verdrängung auf der **Fahrzeug**-km-Seite
(−15,1 %) und auf der **bedienten Pax-Distanz** (−15,4 %, Tabelle oben) stimmen fast überein, die
Flotte fährt also nicht ineffizienter für weniger Leistung, sondern schlicht weniger Pax-Betrieb.

**Einschränkung, die die Zerlegung ebenfalls sichtbar macht:** die Monotonie gilt nur oberhalb des
Rauschbands. `m1d050` liegt mit **einem** zugestellten Paket bei −3,4 %, also *tiefer* als `m1d030`
mit 22 Touren (−1,6 %). Unterhalb von `m1d020` ist das Signal von der Replanning-Streuung
(~±1,5–3 %) nicht zu trennen; belastbar sind `m1d010` und `m1d020`.

**Konsequenzen:**
1. **Eigener Kostenposten der Integration**, der berichtet werden muss, unabhängig von jeder
   Emissionszurechnung. „Integration spart CO₂" wäre unvollständig, wenn dabei 15 % weniger
   Fahrgäste bedient werden — das ist keine Emissionsersparnis, sondern teils ein Leistungsabbau.
2. **Die DRT-Gesamtdistanz ist als Vergleichsgröße zwischen den Läufen unbrauchbar** (§3.9): sie
   sinkt mit steigender Frachtmenge, weil der Pax-Rückgang den Fracht-Zuschlag überkompensiert —
   und sie *verschleiert* zusätzlich die Verdrängung, s. Annotation oben. Zu berichten ist die
   zerlegte Größe, nicht die Summe.
3. **Der Vergleich 1d ↔ Baseline braucht eine Leistungsnormierung.** Ungleiche bediente
   Pax-Distanz *und* ungleiche Zustellquote gleichzeitig — verwandt mit dem Netto-vs-Brutto- und
   Sitzplatz-Confound in §2.21, aber ein zusätzlicher Kanal.
4. **NEEDS-CHECK:** wie viel des Pax-Rückgangs ist Abwanderung (Modenwahl) und wie viel
   Ablehnung (`rejections`)? `drt_customer_stats` je Lauf gegenrechnen — die Unterscheidung
   ändert die Interpretation erheblich.

### 2.26 Massenbasierte Emissionszurechnung: was daran Modelldaten sind und was Setzung

`trägt` · 2026-07-31, zur Entscheidung in §1.4 (Option C). Zwei Befunde, die beim Verifizieren der
Datenlage aufgefallen sind und die Aussagekraft der Aufteilung begrenzen:

**1. Die Paketmasse steht NICHT im Lausitz-Modell.**
Es gibt einen Pfad dafür — `enrich_vehicle_spatial()` in
[`hagrid_output_analysis/analysis.py:412-418`](../parcel-demand-2-matsim-pipeline/src/hagrid_output_analysis/analysis.py#L412-L418)
liest ein `weights`-Attribut je Carrier-Service und leitet daraus `total_weight`,
`avg_weight_per_parcel`, `emissions_per_kg` ab. Dieses Attribut wird von den Lausitz-Carriern aber
**nicht geschrieben**: in `..._lmd_carriers_routed.xml` gibt es **0 Treffer** für `name="weights"`.
Verfügbar ist nur `capacityDemand`, also die Paket-**Anzahl** (Verteilung im geprüften Lauf:
2070 × 1, 489 × 2, 209 × 3, 119 × 4, 71 × 5 …). Der `weights`-Pfad ist Hannover-Erbe
(Notebook-Port), nicht Lausitz-Funktionalität.

**Konsequenz:** die Paketmasse ist `Anzahl × Mittelmasse aus Literatur`. Damit hängt die Aufteilung
an **zwei Konstanten**:
  Paket-Anteil = (n_Pakete · kg_Paket) / (n_Pakete · kg_Paket + n_Pax · kg_Pax)

**Paketmasse = 1,65 kg, festgezurrte Annahme (User-Entscheidung 2026-07-31).** Ein einziger Wert,
absichtlich gerundet — die Rundung signalisiert Annahme, nicht Messung. Drei Quellen stützen
dieselbe Größenordnung:

| Quelle | Kontext | Aussage |
|---|---|---|
| **Amaral et al. (2026):** *Empirical analysis of e-commerce delivery operations: from parcels to tours.* Transportation Research Part E, Tab. 1 | Brasilien, E-Commerce | Mittel **1,6478 kg** (Haushalte 1,5922 / Gewerbe 1,8160); Median 0,6950; Std.abw. 3,0797 |
| **Rajendran & Harper (2021):** *Simulation-based algorithm for determining best package delivery alternatives under three criteria: Time, cost and sustainability.* Transportation Research Interdisciplinary Perspectives (TRIP) | USA, Paketzustellung | 1–350 lbs = 0,454–158,757 kg; >50 % unter 5 lbs (2,268 kg); **kein Mittelwert angegeben** |
| **Mohri, Nassir, Lavieri & Thompson (2024):** *Modeling package delivery acceptance in Crowdshipping systems by Public Transportation Passengers: A latent class approach.* Travel Behaviour and Society **35**, 100716 | Crowdshipping/ÖPNV | Paketmassen **0,5–5 kg** |

Amaral liefert den einzigen gemessenen Mittelwert und damit den Punktwert; die beiden anderen
bestätigen die Größenordnung. **Kein Kanal-Split** (B2C/B2B): der Kontrast beträgt 3,2 Pp am
Aufteilungsanteil und liegt damit innerhalb der Unsicherheit der Annahme selbst — differenzieren
wäre Scheingenauigkeit. Eine Konstante, `kg_per_parcel = 1.65`.

**Zurückgezogen: mein Oberbracket von ~5,4 kg.** Es entstand als Rajendrans Median-*Obergrenze*
(2,268) × Amarals Schiefeverhältnis (2,37), also als Schranke auf eine Schranke. Mohri et al.s Spanne
0,5–5 kg **schließt es aus** — ein Mittel von 5,4 kg läge über dem berichteten Maximum. Damit fällt
auch die daraus gezogene Warnung („29 Pp Spanne über Kontexte"): das plausible Band auf den
Mittelwert ist **1,3–2,5 kg**, am Aufteilungsanteil ~16 Pp bei 50 Paketen. Material, aber kein
Regimewechsel.

**Mittelwert, nicht Median — das bleibt die eigentliche Falle.** Gebraucht wird die Gesamtmasse an
Bord, und `Σ Gewichte = n × Mittelwert`; der Mittelwert ist dafür der unverzerrte Schätzer. Die
Verteilung ist stark rechtsschief (Amaral: Median 0,6950 = 42 % des Mittels), die Schiefe schlägt
aber nur auf die Varianz der Schätzung durch, nicht auf den Erwartungswert. Wer hier
„robustheitshalber" zum Median greift, unterschätzt die Paketmasse um 58 %. Ebenso: **Q1/Q3 aus
Amarals Tab. 1 sind kein Sensitivitätsband für den Mittelwert** — das ist die Streuung einzelner
Sendungen.

**Transfer-Vorbehalt, im Paper zu benennen:** keine der drei Quellen ist deutsch (Amaral
Brasilien/BRL, Rajendran USA). Als deklarierter Transfer führen, nicht als deutsche Kennzahl. Eine
deutsche KEP-Referenz würde den Punkt erledigen.

**Empfindlichkeit** (bei 1,6 Fahrgästen an Bord = 128 kg, gemessen als `mean_pax_aboard_pax`):

| Pakete an Bord | 1,30 kg | **1,65 kg** | 2,50 kg |
|---|---|---|---|
| 10 | 9,2 % | **11,4 %** | 16,3 % |
| 20 | 16,9 % | **20,5 %** | 28,1 % |
| 50 | 33,7 % | **39,2 %** | 49,4 % |
| 99 (`max_parcels_per_tour`) | 50,1 % | **56,1 %** | 65,9 % |

Der Frachtanteil wird primär von der **Beladung** getrieben (10 → 99 Pakete: ~45 Pp) und sekundär
von der Massenannahme (~16 Pp im Band). Bei der Annahme kippt die Mehrheit jenseits von ~78 Paketen
zur Fracht. **Berichtsregel:** `alloc_share_parcels_mass` immer neben den spezifischen Intensitäten
ausweisen — nie eine kg-CO₂e-je-Paket-Zahl ohne den Anteil, aus dem sie kommt.

**`kg_per_passenger` = 80 kg ist eine Setzung**, keine Quelle (gängige Straßenverkehrskonvention,
ohne Gepäck). Da nur das **Verhältnis** kg_Paket/kg_Pax die Aufteilung bestimmt, wiegt sie genauso
schwer wie die belegte Paketmasse — beide zusammen ausweisen.

**Alle Aufteilungskonstanten sind reine Post-Processing-Größen.** `kg_per_parcel`,
`kg_per_passenger` und `slots_per_seat_equiv` gehen weder in die Simulation noch in den
Emissionsfaktor (EMEP hat für LCV keine Lastdimension, §1.4) noch in die Fahrleistung ein. Eine
Änderung — etwa `kg_per_passenger` von 80 auf 85 — ist ein Edit in `emep_supplement.csv` plus
`build_kpis.py`-Neulauf auf vorhandenem Output, Minuten statt Stunden, **kein Sim-Rerun**. `total_*`
bleibt unverändert; es bewegen sich nur die Anteile und die spezifischen Intensitäten. Die
Sensitivitätsanalyse ist damit billig — es gibt keinen Grund, sie nicht als Band zu berichten.

**GEMESSEN 2026-07-31 — die Basiswahl dominiert alles andere um Größenordnungen.** Erste
Realdatenrechnung am 1c-Lauf `chid600w21` (Code-Validierung; die Zahlen selbst sind paperseitig
ungültig, da vor der Lieferfenster-Vereinheitlichung). Zurechnung exakt aufgehend, Residuum
+0,000 kg von 12.726,7 kg CO₂e-WTW:

| Basis | Frachtanteil | CO₂e je Paket | CO₂e je Pax-Fahrt |
|---|---|---|---|
| **Masse** (kg·km) | **0,90 %** | **0,0202 kg** | 1,722 kg |
| **Slots** (Kapazität) | **23,64 %** | **0,5305 kg** | 1,327 kg |

**Faktor 26 auf der Zahl, die wir berichten wollen.** Das ist keine Rundungsfrage, sondern der
dominierende Unsicherheitsbeitrag — verglichen mit den ~16 Pp Band auf `kg_per_parcel` (oben) ist er
um mehr als eine Größenordnung größer. Ursache ist strukturell und folgt direkt aus den Konstanten:
**ein Paket ist massenseitig 1/48,5 eines Fahrgasts (1,65 vs. 80 kg), kapazitätsseitig aber 1/2,5**
(1 Paketslot vs. 2,5 Slots/Sitz) — Faktor **19,4** in der Gewichtung je Einheit. Der *realisierte*
Anteil hängt zusätzlich vom Beladungsmix des Laufs ab, Richtung und Größenordnung nicht.

**Plausibilitätssignal, das gegen die Massenbasis spricht:** 0,0202 kg = **20 g CO₂e je Paket** liegt
weit unter allem, was Last-Mile-Literatur berichtet (Größenordnung 100–1000 g); die Slot-Basis mit
**531 g** liegt darin. Der Grund ist inhaltlich: bei einem *Personen*fahrzeug ist die Masse eines
Fahrgasts (80 kg) ein schlechter Proxy für seinen Anteil an der Fahrleistung — das Fahrzeug fährt
seiner **Kapazitätsbindung** wegen, nicht seines Gewichts wegen. Die kg·km-Konvention aus EN 16258 /
GLEC ist für **Güterfahrzeuge** entwickelt, wo alle Nutzlast Fracht ist; in einem Mischfahrzeug
verliert ihre Begründung an Kraft.

**Interner Benchmark — und eine externe Validierung der Faktorkette.** Mit denselben Faktoren
gerechnet liefert der *konventionelle* Baseline-Lauf (`bandz_central`, 5627 zugestellte Pakete,
1243,8 kg CO₂e-WTW) **221 g CO₂e/Paket** (Diesel) bzw. **77 g** in der BEV-Variante. Bienzeisler et
al. (2026) berichten für **ländliche** Kategorien **188 g** (ohne) und **239 g** (mit
Industrieeinfluss) bei einem Netzmittel von 136 g — die Lausitz ist ländlich, unsere 221 g liegen
**genau in diesem Band**. Das ist eine unabhängige externe Bestätigung der Kette
Tier-3-Kurve × N1-Segment × WTW und gehört als solche ins Paper.

Damit lässt sich die Basiswahl gegen einen *eigenen* Maßstab stellen:

| Basis | Frachtanteil | g CO₂e/Paket | vs. eigene konventionelle Baseline (221 g) |
|---|---|---|---|
| Masse | 0,90 % | 20 | **0,09×** — Integration senkt um 91 % |
| Slots | 23,64 % | 531 | **2,40×** — Integration *verdreifacht* |
| — | **9,85 %** | 221 | Parität (rechnerischer Break-even-Anteil) |

**Die beiden Basen drehen also das Vorzeichen der Kernaussage.** Damit ist die Intensität je Paket
in 1c **keine Messung, sondern eine Umformulierung der Konventionswahl** — sie darf nicht als
Ergebnis geführt werden. Der Paritätsanteil **9,85 %** ist die informativere Größe: er sagt, wo die
Break-even-Konvention liegt, ohne eine zu behaupten.

**Warum die Massenbasis instabil ist — und warum das die Szenarienvergleichbarkeit trifft**
(User-Einwand 2026-07-31, nachgerechnet): der Anteil hängt von der **Zahl der Mitfahrenden** ab, also
von einer für das Paket exogenen Größe.

| Beladung | Frachtanteil Masse | Frachtanteil Slots |
|---|---|---|
| 0 Pax / 20 Pakete | 1,000 | 1,000 |
| 2 Pax / 20 Pakete | 0,171 | 0,800 |
| 8 Pax / 20 Pakete | 0,049 | 0,500 |
| 8 Pax / 5 Pakete | 0,013 | 0,200 |

Über die Spanne 0 Pax/20 Pakete → 8 Pax/5 Pakete schwankt die Massenbasis um **Faktor 78,6**, die
Slot-Basis um **5,0** — die Masse verstärkt die Mitfahrer-Abhängigkeit also **15,7-fach**. Das ist
genau die Dimension, die zwischen unseren Szenarien **variiert** (§2.25: −15 % Pax-Bedienung bei
vollem Frachtbetrieb), womit die Massenbasis die Intensität je Paket über Szenarien hinweg
**unvergleichbar** macht. *Innerhalb* eines Laufs ist die Streuung dagegen unkritisch (je Fahrzeug
Q3/Q1: Masse 1,7 / Slots 1,6; VarKoeff 0,55 / 0,45) — alle 120 Fahrzeuge haben ähnliche Mischungen.
Das Problem ist der Szenarienvergleich, nicht die Fahrzeugheterogenität.

**Die eigentliche Auflösung: die zwei Basen beantworten zwei verschiedene Fragen.**
- **Massenbasis ≈ marginale Frage** („was kostet es, Pakete auf eine ohnehin fahrende DRT zu
  legen?"). In 1c ist die Antwort **konstruktiv nahe null**: das χ-Gate lässt eine Einfügung nur zu,
  wenn ihr Umweg die eigene Standzeit nicht übersteigt (`ChiGateInsertionCostCalculator`), Pakete
  verursachen also fast keine Zusatzstrecke. Die 20 g sind damit **keine Fehlrechnung**, sondern eine
  zufällig gute Näherung der marginalen Antwort — die Konstanten treffen sie, ohne sie herzuleiten.
- **Slot-Basis ≈ Fair-Share-Frage** („welcher Anteil der Systemlast gehört buchhalterisch zum
  Paket?"). Sie bindet den Anteil an die **Kapazitätsbindung**, also an das, was das Fahrzeug
  tatsächlich fahren lässt — und trägt keine externe Massenannahme und keinen Datentransfer.

**Keine der Basen verteilt Leerfahrten nach Verursachung.** Das ist der berechtigte Kern des
User-Einwands: in 1d ist das gelöst (Regimesplit nach Task-Fenstern, §1.4), in 1c nicht. Eine
verursachungsgerechte Zurechnung gäbe Paketen in 1c wegen des χ-Gates ≈0 — sie fiele also mit der
marginalen Antwort zusammen, nicht mit der Fair-Share-Antwort.

**Empfehlung fürs Paper (Entscheidung offen, User):**
1. `total_*` allokationsfrei führen — unverändert der Boden.
2. **Keine** einzelne Zahl „g CO₂e je Paket" für 1c. Stattdessen die **Bandbreite mit beiden
   benannten Basen** plus den Paritätsanteil 9,85 %.
3. Die marginale Aussage **qualitativ** und mit dem χ-Gate begründen statt sie zu bepreisen: „im
   Shared-Use-Regime fahren Pakete konstruktionsbedingt nahezu umwegfrei mit".
4. Falls innerhalb der Bandbreite geführt werden muss, **Slot-Basis zuerst** — szenariodefiniert,
   annahmenfrei, 15,7-fach stabiler gegen die Größe, die zwischen den Szenarien variiert; Masse als
   Sensitivität daneben.

Umgesetzt ist beides, beide Anteile werden immer als Paar emittiert
(`alloc_share_parcels_mass` / `_slots`).

**Kontamination quantifiziert (dieselbe Messung):** von 258.780 Link-Einträgen tragen **20,4 %
Pakete** an Bord, **9,9 % beides gleichzeitig** (Pax *und* Paket — genau das Pooling, um das es in
1c geht). Der gemischte `occ`-Zähler betrifft also ein Fünftel der Fahrleistung, nicht einen
Randfall. Siehe §2.28 zur Frage, ob die bestehenden 1c-KPIs das ausweisen.

**Alternative Basis als Pflicht-Begleitung:** **Kapazitätsanteile** statt Masse. In 1c hat das
Fahrzeug 8 Sitze und 20 Paketslots (§2.21), die Äquivalenz ist also **szenariodefiniert** statt
gesetzt und hängt an keiner externen Massenannahme. Neben der Massenvariante berichten; beide
summieren konstruktionsgemäß auf und unterscheiden sich nur in der Gewichtung.

**2. Die Belegungsrekonstruktion vermischt in 1c Pakete und Fahrgäste.**
[`geometry.reconstruct_drt_paths`](../parcel-demand-2-matsim-pipeline/analysis/kpi/geometry.py#L53-L87)
zählt `occ` als einfachen Zähler über `PersonEntersVehicle`/`PersonLeavesVehicle` für alle
`drt_`-Fahrzeuge außer dem Fahrer. In 1c sind Pakete als **Parcel-Personen** modelliert
(`SharedUse.PARCEL_PERSON_PREFIX = "parcel_"`), erzeugen also dieselben Events. Der `occ`-Wert je
Link ist in 1c damit **Fahrgäste + Pakete gemischt**.

Das ist zweierlei: (a) ein **Vorbefund für die bestehenden 1c-Belegungs-KPIs** — alles, was auf
`occ` aufbaut (Occupancy-Karte, `occ_km`, `occ_segments`, `occ_time`), ist im 1c-Arm entsprechend
kontaminiert, analog zu §2.4 auf der Zeitseite; (b) genau der Hebel, den C braucht: die Trennung
ist trivial, weil die Person-ID sie trägt. Zwei Zähler statt einem, Fallunterscheidung auf
`person_id.startswith("parcel_")`. **Vor der Implementierung prüfen**, ob die 1c-Occupancy-KPIs
diese Kontamination schon irgendwo ausweisen — falls nicht, ist es ein eigener Befund und gehört
in die Limitations des 1c-Arms, nicht nur in die Emissionsrechnung.

### 2.27 Non-Exhaust (Abrieb): segmentauflösend, dominierend — und von der Quelle selbst als überschätzt gekennzeichnet

`trägt` · 2026-07-31 · Quelle: EMEP/EEA Guidebook 2023 – Update 2025, **Kap. 1.A.3.b.vi–vii**
„Road tyre and brake wear / Road abrasion" (38 S., nachgeladen 2026-07-31; vorher lag das Kapitel
nicht vor, s. `hagrid-input/emissions/SOURCES.md`). Implementiert in
[`emissions_emep.non_exhaust_pm10`](../parcel-demand-2-matsim-pipeline/analysis/kpi/emissions_emep.py#L89).

**Was Non-Exhaust ist:** Partikelemissionen, die nicht aus dem Auspuff stammen, sondern aus
**Abrieb** — Reifen, Bremse, Straßendecke. Reiner Feinstaub (PM10), kein CO₂; betrifft also die
Luftschadstoffseite des Papers, nicht die CO₂e-Kernaussage.

**Befund 1 — es dominiert die PM-Bilanz um Größenordnungen.** Der Auspuff-PM eines Euro-7-Diesels
mit DPF ist praktisch verschwunden (0,142 mg/km, in allen drei Segmenten identisch, weil der DPF
die Segmentwirkung wegfiltert). Der Abrieb liegt bei N1-III/30 km/h bei **59,1 mg PM10/km**, also
**Faktor ~400 darüber**. Eine PM-Aussage, die nur den Auspuff rechnet, berichtet fast Null und
verfehlt die reale Belastung vollständig. Deshalb ist Non-Exhaust kein Nebenbaustein, sondern *die*
PM-Aussage des Papers.

**Befund 2 — Elektrifizierung halbiert den Feinstaub nicht.** BEV hat null Auspuffemission, reibt
aber Reifen und Straße **stärker** ab (höhere Fahrzeugmasse), nur die Bremse deutlich schwächer
(Rekuperation). Guidebook-interne ICE→BEV-Verhältnisse des Medium-Pkw: Reifen 1,0841, Bremse
0,2113, Straße 1,1267. Netto bleiben bei N1-III **34,4 von 59,1 mg PM10/km = 58 %** übrig — die
Elektrifizierung senkt den Feinstaub also um gut 40 %, nicht auf Null. Das ist eine
berichtenswerte Gegenaussage zur „Zero-Emission"-Rhetorik und gehört ins Ergebniskapitel, nicht in
die Limitations.

**Befund 3 — die Geschwindigkeitsabhängigkeit läuft der Auspuffseite entgegen.** Abrieb ist im
langsamen Verkehr **hoch** (häufiges Bremsen und Lenken) und auf der Autobahn niedrig, umgekehrt
zur Auspuffkurve. Guidebook-eigene Korrekturen auf die **mittlere Trip-Geschwindigkeit**: Gl. (5)
Reifen 1,39 unter 40 km/h, Gl. (8) Bremse 1,67 unter 40 km/h; Straßenabrieb ist
geschwindigkeitsunabhängig (Gl. 9). Unsere Touren fahren bei ~30–36 km/h, also **in beiden
Plateaus der Höchstwerte**. Das ist kein Zufallseffekt der Parametrisierung, sondern die
Kernaussage des Kapitels für Stadt-/Zustellverkehr.

**Befund 4 — Segmentauflösung, entgegen der ursprünglichen Annahme** (§2.7 retrahiert). TSP-Basen
[g/km]:

| Abriebquelle | N1-I | N1-II | N1-III | Tabelle | PM10-Anteil |
|---|---|---|---|---|---|
| Reifen | 0,0107 | 0,0169 | 0,0169 | 3-4 (II+III gruppiert) | 0,600 (Tab. 3-5) |
| Bremse | 0,0117 | **0,0155** | **0,0211** | 3-6 (**alle drei getrennt**) | 0,980 (Tab. 3-7) |
| Straße | 0,0150 | 0,0210 | 0,0210 | 3-8 (II+III gruppiert) | 0,50 (Tab. 3-9) |

Innerhalb unserer Flotte wirkt das real: N1-II→N1-III hebt den Bremsabrieb um **36 %**. Die
Gruppierung der Quelle ist als Daten ausgeschrieben (identische Werte für ii/iii in
`emep_supplement.csv`), nicht in Code-Verzweigungen versteckt — sonst wäre nicht mehr erkennbar,
was Quellenstruktur und was unsere Interpretation ist.

**Einschränkung, die methodentreu ist und ins Methods-/Limitations-Kapitel gehört:** die Quelle
kennzeichnet ihre eigenen Reifen-PM-Werte als **überschätzt**. Wortlaut (Kap. 1.A.3.b.vi, zu
Tab. 3-4): *„Recent measurements demonstrated that the existing PM10 and PM2.5 in this table are
overestimated since the actual ratio of PM10 to total tyre wear is more recently found to be well
below 3 % (Saladin et al., 2024; Huber et al., 2024; Giechaskiel et al. 2024a). Therefore, the
large majority of tyre wear is deposited on the ground and does not become airborne. Current
evidence does not allow a revision of the values in Table 3-4."*

Konsequenz und **Entscheidung: wir rechnen trotzdem mit 0,600.** Begründung — der angesetzte
PM10/TSP-Anteil von 0,600 ist gegenüber „deutlich unter 3 %" um mehr als eine Größenordnung zu
hoch, aber die Quelle stellt den revidierten Wert **nicht bereit**; ihn selbst zu setzen hieße, das
Guidebook zu verlassen und eine Zahl aus drei Primärstudien zu synthetisieren, die wir nicht
geprüft haben. Methodentreue schlägt hier Punktgenauigkeit: wir übernehmen den dokumentierten Wert
**samt seinem dokumentierten Vorbehalt**. Für das Paper heißt das:
- Der Reifen-PM10-Beitrag (14,1 mg/km bei N1-III/30 km/h, **24 % des Abriebs**) ist eine
  **Obergrenze**, nicht eine Schätzung. Bei 3 % statt 60 % wäre er ~0,7 mg/km, der Gesamtabrieb
  fiele von 59,1 auf ~45,7 mg/km (−23 %).
- Diese Spanne ist als Sensitivität zu berichten, nicht als Fehler zu verschweigen. Sie ist
  **einseitig**: der wahre Wert liegt unter dem berichteten, nie darüber.
- Die **Richtungsaussagen bleiben davon unberührt**, weil der Vorbehalt Diesel und BEV gleich
  trifft: der BEV-Vorteil beim Bremsabrieb und der BEV-Nachteil beim Reifenabrieb verschieben sich
  proportional. Befund 2 (58 % bleiben) würde bei revidiertem Reifenanteil sogar *günstiger* für
  den BEV, da sein Nachteil genau am überschätzten Term hängt.

**Zweiter Quellenvorbehalt:** der Straßenabrieb trägt Qualitätscode **C–D** und wird von der Quelle
selbst als *„based on limited information and highly uncertain"* bezeichnet — mit 10,5 mg/km immerhin
**18 % des Abriebs**. Reifen- und Bremsbasen tragen Code B („non-statistically significant based on a
small set of measured re-evaluated data"). Es gibt in diesem Kapitel also **keinen** Wert mit
Qualitätscode A; das ist der Rahmen, in dem alle PM-Aussagen des Papers stehen.

**Nebenertrag für die Lastentscheidung (§1.4):** auch hier ist die Lastkorrektur **HDV-only** —
`LCF_T = 1,41 + 1,38·LF` (Gl. 4) und `LCF_B = 1 + 0,79·LF` (Gl. 7) gelten explizit nur für Trucks,
Busse und Reisebusse; für LCV existiert kein Lastparameter. Damit steht die Begründung, warum die
Zuladung nicht in den Faktor eingeht, auf **zwei unabhängigen Kapiteln** statt auf einem.

### 2.28 1c: welche Occupancy-KPIs die Paket-Kontamination ausweisen — und welche nicht

`trägt` · 2026-07-31. Vorabprüfung zu Plan Task 5c. Der Befund ist zweigeteilt, und das ist die
eigentliche Aussage: **die Personenseite ist korrigiert, die Distanz-/Belegungsseite nicht.**

**Korrigiert und dokumentiert.** `extract_shareduse.py` existiert genau deswegen: es leitet die
Pax-KPIs (Rides, Wartezeiten) direkt aus der Leg-CSV neu ab, weil die MATSim-Aggregate
`parcel_`-Personen mitzählen (Modul-Docstring Z. 2–7). Auch `distributions.py:66` schließt
Paket-Legs aus der Wartezeitverteilung aus. Der Mechanismus ist also bekannt und an den Stellen
adressiert, wo er Personen betrifft.

**Nicht korrigiert und in der Ausgabe nicht gekennzeichnet:** `occ_km`, `occ_segments`, `occ_time`
(alle `distributions.py`), `mean_pax_aboard` (`extract_drt.py:244`) und die Occupancy-Karte. Sie
entstehen aus dem gemischten Zähler und tragen **keinen Hinweis in der eigenen KPI-Zeile**. Für den
1c-Arm heißt „Ø Pax an Bord" faktisch „Ø Pax **plus Pakete** an Bord". Gemessen (§2.26):
**20,4 % aller Link-Einträge tragen Pakete, 9,9 % beides** — der Fehler ist also kein Randfall.
Das gehört in die Limitations des 1c-Arms, unabhängig von der Emissionsrechnung, und ist das
Distanz-Pendant zum Zeit-Befund in §2.4.

**Der als „vertagt" geführte 1c-KPI ist jetzt baubar.** `extract_shareduse.py` Z. 29–40 begründet
das Weglassen von `system/freight_veh_km` damit, eine korrekte Zerlegung brauche
„per-link, per-identity occupancy reconstruction … `geometry.reconstruct_drt_paths` only tracks an
occupancy COUNT per link, not rider identity". Genau das leistet
`geometry.reconstruct_drt_paths_detailed` seit Plan Task 5b. Der Blocker ist damit weg;
**gebaut ist der KPI nicht** (außerhalb des Emissions-Plans), aber die Begründung für die Vertagung
ist verfallen und sollte nicht weiter zitiert werden.

**Nebenbei erledigt: NEEDS-CHECK zur χ-Obergrenze** (§2.24, Option D). Die Frage war, ob die Zahl
der *angenommenen* Paketsegmente in den KPIs steht. Ja: `shareduse_channel_stats.csv` führt
`segments_delivered` (im geprüften Lauf 2884, bei 3104 `segments_submitted` und 3127
`segments_injected`). Die Obergrenze ist also ohne Java-Eingriff berechenbar.

### 2.29 Kaltstart: die Untergrenze war richtig — jetzt implementiert und gemessen

_(Bound gerechnet 2026-07-31, Task 9 des EMEP/EEA-Plans; Implementierung + Messung
2026-08-26, `docs/superpowers/specs/2026-08-26-coldstart-stay-analysis-design.md`,
commit `084ede3`)_

Kaltstart war im Emissionskanal nicht modelliert; der Fehlbetrag war **gerechnet, nicht
geschätzt** (Bound-Tabelle unten), und die Entscheidungsregel des Plans („≥ 5 % → implementieren")
griff für NOx auf der Frachtseite. Der Zuschlag ist jetzt implementiert und **eingerechnet**
(nicht separat ausgewiesen): je Schadstoff kommt eine `*_coldstart_share`-Zeile dazu
(kalt / (hot + kalt), Einheit `fraction`).

**Zählregel.** Konventioneller Freight: 1 Kaltstart je Tour (`TimeDistance_perVehicle.tsv` hat
keine Task-Sequenz, eine >60-min-Pause mitten in der Tour ist datenseitig unsichtbar — L2 unten).
DRT und modularer Arm: 1 Start bei Schichtbeginn plus je STAY-Block ≥ 60 min, auf den wieder
eine Fahrt folgt, zugerechnet an das Regime des **folgenden** Fahrblocks. Die 60-Minuten-Schwelle
ist belegt, nicht gesetzt: EPA (1994) definiert Kaltstart als jeden Start ≥ 1 h nach Ende der
Vorfahrt, für katalysatorbestückte Fahrzeuge (unsere Flotte: Euro 7 Diesel mit DPF+SCR), zitiert
über Reiter, M. S. & Kockelman, K. M. (2016), "The problem of cold starts: A closer look at
mobile source emissions levels", *Transportation Research Part D: Transport and Environment* 43,
123–132, doi:10.1016/j.trd.2015.12.012.

**Gemessen** (`LMD_BASELINE_13052025_bandz_central_iter0_jsprit100`, derselbe Lauf, auf dem
die Bound 2026-07-31 gerechnet wurde; `DRT_MODULAR_13052025_d1d_dep7_f130_iter150_jsprit100`):
`freight_nox_coldstart_share` **5,339 %**, `drt_nox_coldstart_share` **2,436 %**, im Mittel
**1,646** Kaltstarts je DRT-Fahrzeugtag (n=130). Der Frachtwert liegt knapp UNTER der eigenen
Bound (5,63 %, ta=10 °C): die Bound rechnete mit einer einzigen Flottenmittelgeschwindigkeit,
der produktive Pfad gewichtet je Tour und ef(v) ist nichtlinear — ein Artefakt der
Bound-Vereinfachung, kein Widerspruch. Volle Verteilung und die Erklärung der 8 Fahrzeugtage
mit `n_cold = 0`: `analysis/kpi/data/README.md`, Abschnitt „Kaltstart". Was die Regime-
Zurechnung (drt vs. freight_modular) tatsächlich absichert, sind die Key-Swap-Tests mit der
asymmetrischen drt=2/freight_modular=1-Fixture
(`test_drt_arm_wires_the_drt_cold_start_count_not_the_freight_one`,
`test_extract_wires_freight_modular_cold_starts_to_the_correct_regime`,
`tests/test_extract_emissions.py`) — NICHT die Identität `drt_* + freight_modular_* ==
total_*`, die tautologisch hält, weil `total_*` als Summe über die Arme definiert ist, egal
welchem Regime ein Start zugerechnet wird.

**Der Kopplungsgewinn ist real.** Die dokumentierte Bound von 1,41 % war explizit „je
Kaltstart", also für genau einen gerechnet; gemessen sind es 1,646 Starts im Mittel. Die alte
Caveat-Schätzung „bei 5 Starts ~7 %" war pessimistisch. Die Bound war richtig, die DRT-Seite war
untersetzt, nicht falsch.

**Historische Herleitung der Bound** (gerechnet 2026-07-31, vor der Implementierung — die
Formeln sind unverändert die produktiv verwendeten; die Tabelle unten geht von genau **einem**
Kaltstart je Entity aus, siehe oben für die gemessene Zählung). EMEP/EEA GB 2023 – Update 2025,
Kap. 1.A.3.b.i–iv Gl. (10) in der Euro-6+-Fassung mit β-Reduktionsfaktor:

```
E_COLD = β · bc · km · e_HOT · (Q − 1)
β  = 0,6474 − 0,02545·ltrip − (0,00974 − 0,000385·ltrip)·ta      (Tab. 3-39)
bc = NOx 0,1719 − 0,0055·ltrip; CO 0,2022 − 0,0064·ltrip;
     VOC 0,2398 − 0,0076·ltrip; sonst 1,0                        (Tab. 3-46)
Q  = A·v + B·ta + C, Boden 1  (Appendix 4 COLD_EMISSIONS_PARAMETERS,
     Euro 7 Diesel LCV, RANGE 1 für ta > 0; N1-II == N1-III):
     NOx 0,04806·v + 14,6608 | CO 0,16114·v + 27,3472
     VOC −0,28614·v + 18,4451 | Energie 1,34 − 0,008·ta
```

**Ein ausgewiesener Transfer, und er ist der einzige Freiheitsgrad.** β ist ein Anteil an der
*Gesamt*fahrleistung, kalibriert für `ltrip` ∈ [8, 15] km (europäischer Default 12,4 km).
Unsere Touren sind ~99 km lang — dort ist die Formel nicht auswertbar, sie wird negativ.
Übertragbar ist die **Kaltdistanz je Start**, β(ltrip)·ltrip, und die ist über das gültige Band
stabil: **3,02 / 3,50 / 3,39 km** bei ltrip 8 / 12,4 / 15 km (ta = 10 °C). Angesetzt wird
**ein** Kaltstart je Tour bzw. Fahrzeugtag, also β_eigen = Kaltdistanz / Entity-km. Die
Endzahl hängt daran nur schwach (NOx-Fracht 5,99 / 5,63 / 4,71 % über dasselbe Band) — die
Aussage ist also nicht ein Artefakt der ltrip-Wahl.

**Ergebnis auf `base10c`** (63 Touren / 6252 km Fracht; 120 Fahrzeugtage / 47 953 km DRT):

| Arm | ta = 10 °C | ta = 0 °C |
|---|---|---|
| **Fracht NOx** | **+5,63 %** | +6,62 % |
| Fracht CO | +13,94 % | +16,39 % |
| Fracht VOC | +3,61 % | +4,25 % |
| Fracht Energie/CO₂ | +0,93 % | +1,43 % |
| DRT NOx | +1,41 % | +1,66 % |
| DRT Energie/CO₂ | +0,23 % | +0,35 % |

**Was von der Bound trotzdem als Limitation stehen bleibt (L1–L4, Design-Spec §4):**

1. **L1 — Der BEV-Arm hat keinen Kaltstart, und das schmeichelt ihm.** EMEP führt für BEV keine
   Kaltstartparametrisierung, der Zuschlag ist dort also 0. Real haben BEV einen erheblichen
   Kaltverbrauch, dominiert von der Kabinenheizung. Die Näherung ist **einseitig zugunsten des
   BEV-Arms** — und zwar in genau dem Vergleich, der der Aufhänger des Papers werden soll. Nicht
   abschwächen.
2. **L2 — Konventioneller Freight sieht nur einen Start je Tour.** Eine >60-min-Pause innerhalb
   einer Tour ist in `TimeDistance_perVehicle.tsv` unsichtbar; die Frachtzahl ist damit selbst
   nach Implementierung noch eine (deutlich engere) Untergrenze.
3. **L3 — PM-Auspuff bleibt unparametrisiert.** Für Euro 7 fehlt die Kaltstartparametrisierung
   im Appendix-4-Sheet (Euro 5+ nutzt eine eigene Gleichung mit absolutem Kaltfaktor). Für die
   Bilanz irrelevant — 0,89 g Auspuff-PM gegen 316,6 g Abrieb im selben Lauf (§2.27) —, aber eine
   Lücke, keine Null.
4. **L4 — Nur RANGE 1 (ta > 0).** Bei ta = 10 °C korrekt; eine Winter-Auswertung bräuchte
   RANGE 2, deren Koeffizienten deshalb mit committet sind.

**Konsequenz:** Backlog-Punkt „Kaltstart-Zuschlag implementieren" ist umgesetzt und nach
BACKLOG-DONE verschoben (Zahlen s. oben). Der gekoppelte `[M]`-Punkt „Ladefenster-Analyse" ist
ebenfalls beantwortet — mit einem bindenden geometrischen Befund, der einen neuen Backlog-Punkt
(energetisches Lademodell) nach sich zieht statt ihn zu schließen; siehe BACKLOG-DONE und
BACKLOG. Siehe auch den ergänzten Vorbehalt am Kopf von §2.36.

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

### 2.31 1c: der χ-Zuordnungszähler saturiert — „alle verfallenen Segmente χ-geblockt" ist informationslos

`trägt` · Messung 2026-07-29, nachgetragen 2026-08-10. **Instrument-Limitation.** Die drei
`ChiGateStats`-Zähler (`chi_blocked_insertion_attempts`, `chi_blocked_segments`,
`segments_window_expired_chi_blocked`, eingebaut `a375df9`) beantworten **nicht**, ob χ die
verfallenen Segmente verursacht. Grund: `chi_blocked_segments` ist in **jeder** Iteration gleich
`segments_submitted` — das Prädikat „wurde je einmal χ-geblockt" ist über einen Simulationstag mit
tausenden Dispatch-Runden praktisch garantiert und gilt für erfolgreich zugestellte Segmente
genauso wie für verfallene.

Belege (zwei Läufe, unabhängig vom Lieferfenster):

| Lauf | `segments_submitted` | `chi_blocked_segments` | zugestellt | `window_expired` | `..._chi_blocked` |
|---|---|---|---|---|---|
| `chid600i` (χ=600, 20:00-Fenster) | 2953 | **2953** | 2676 | 260 | 260 (100 %) |
| `chid600w21` (χ=600, 21:00-Fenster) | 3104 | **3104** | 2884 | 218 | 218 (100 %) |

`segments_window_expired_chi_blocked == segments_window_expired` ist also **keine Messung, sondern
eine Identität**, solange der Zähler saturiert. ⚠️ Die daraus in BACKLOG/BACKLOG-DONE (2026-07-31)
gezogene Folgerung „das Gate ist der bindende Mechanismus, nicht die Fahrzeugkapazität" ist durch
diesen Zähler **nicht gedeckt** und dort entsprechend annotiert. Was gilt: das Gate ist
**nachweislich aktiv** (11,7 Mio. blockierte Evaluationen bei χ=600) — aktiv ≠ bindend.

**Positiv-Befund aus derselben Messreihe:** `segments_rejected_final` ist als Gate-Signal
empirisch wertlos. Der Hard-Closed-Lauf `chiwire` (χ=−1) blockt 46 838 041 Evaluationen und
verhindert **100 %** der Zustellungen — `segments_rejected_final` steht dabei **auf 0**. Ein
χ-blockiertes Paket wird nie terminal abgelehnt (es kehrt in die `ParcelOnlyRetryQueue` zurück und
fällt hinter seinem Fenster ohne Event heraus). Wer aus `rejected_final = 0` auf ein inaktives Gate
schließt, irrt maximal — genau das war der Anlass der Instrumentierung.

**Was die Frage tatsächlich beantworten würde** (nicht gebaut, Aufwand ~1–2 h + 1 Rerun): statt
eines Zählers eine **Verteilung** — pro Segment und Dispatch-Runde der *kleinste erreichbare*
`detourOnly`-Wert über alle Kandidaten. Liegt das Minimum für die verfallenen Segmente bei
700–900 s, hätte χ=900 sie zugestellt; liegt es bei mehreren 1000 s, ist χ nicht der Engpass.
Das liefert eine erste Näherung der **ganzen δ(χ)-Kurve aus einem Lauf** und damit eine begründete
Platzierung der Sweep-Punkte statt eines geratenen Rasters. Keine exakte Kurve: höheres χ verändert
die Trajektorie (zusätzlich angenommene Pakete verschieben die Fahrzeugzustände), der Wert ist eine
Ober-/Unterschranken-Aussage pro Runde, kein Kontrafaktum. Nebenbedingung aus §2.24 Punkt 4:
`calculate()` läuft je Kandidat, nicht je gewählter Insertion — die Aggregation muss das Minimum je
Runde bilden, nicht jede Evaluation loggen.

Verwandt: §2.3 (χ als untere Schranke des Umwegs), §2.24 Punkt 2 (dieselbe Zählerlücke aus
Emissions-Perspektive: angenommene Insertions hinterlassen keine Spur), §1.5 (Determinismus —
ein Rerun derselben Konfiguration ist bit-identisch und taugt nicht als Reproduktionstest).

**✅ GEBAUT 2026-08-10 — das Instrument existiert, die Messung fehlt noch.** Umgesetzt genau wie
oben skizziert, statt eines Zählers eine Verteilung:
`ChiGateInsertionCostCalculator` meldet jetzt **jede** Paket-Evaluation an
`ChiGateStats.recordEvaluation(person, parcels, detourOnly)` — auch die geblockten, sonst hätten
die verfallenen Segmente überhaupt keinen Wert —, und `ChiGateStats` hält je Segment das
**Minimum** über alle Kandidaten (CAS-Schleife, Schreibvorgang nur bei neuem Minimum; ein
Map-Zugriff und ein Double-Vergleich je Evaluation). `SharedUseKpiHandler.writeDetourCsv`
schreibt zum Shutdown `<runId>.shareduse_detour_min.csv` mit
`segment;parcels;evaluations;min_detour_s;outcome`; das Outcome-Label entsteht in **derselben**
Schleife wie die Bucket-Zähler (`Totals.outcomeByPerson`), damit Label und Zählung nicht
auseinanderlaufen können. Zeilen sind nach Segment-ID **sortiert** — die Map darunter ist
concurrent, eine unsortierte CSV würde zwei bit-identische Läufe unterscheidbar machen und die
Determinismus-Kontrollen (§1.5) brechen. Python-Seite: `analysis/kpi/chi_detour.py` liefert
Quantile je Bucket (`delivered` inkl. `delivered_late` gegen `window_expired`), das billigste
verfallene Segment, die mittlere Segmentgröße je Bucket (F1-Gegenprobe) und zwei
100-s-Histogramme in `kpi_distributions.csv`; leere Buckets werden **weggelassen**, nicht
0-gefüllt (M4). Tests: 8 Java (`ChiGateDetourStatsTest`) + 3 (`SharedUseKpiHandlerTest`) +
13 Python, die drei tragenden Java-Verhalten mutationsgeprüft (Aufzeichnung entfernt / rohen
`totalTimeLoss` statt `detourOnly` / Minimum-Vergleich entfernt → alle gefangen).
Zwei Punkte für die Auswertung: `pending_open` gehört **nicht** in den χ-Bucket (das Fenster ist
nie zugegangen, es ist kein Beleg über die Schwelle), und der `χ<0`-Arm zeichnet ebenfalls auf —
dort boardet kein Paket, die Trajektorie ist die reine Pax-Trajektorie, also ist seine Verteilung
die **unperturbierte Referenz**. **Offen: der Rerun**, der die Datei erzeugt (bestehende
χ=600-Konfiguration, ~7 h) — Sim-PC und Dev-PC waren am 2026-08-10 belegt.

**Annotation 2026-10-02 (externes Review, Punkt 8): die Grenze `window_expired` / `pending_open`
lag am falschen Zeitpunkt.** Getrennt wurde am letzten DRT-Request- oder Dropoff-Event, das der
Handler gesehen hatte, nicht am Simulationsende. Kam das letzte solche Event vor dem
Fensterende von 21:00, die Simulation lief aber darüber hinaus, landete ein verfallenes Segment
als `pending_open` statt `window_expired`. Jetzt trennt `SharedUseKpiHandler` am QSim-Takt bei
Mobsim-Ende (`MobsimBeforeCleanupListener`; das letzte Event bleibt Untergrenze und Rückfall) und
schreibt ihn als `mobsim_end_s` in `shareduse_channel_stats.csv`. Betroffen war kein Befund: in
allen 8 lokalen 1c-Läufen (`d1c_f140_c900_i250_s1337–41`, `d1c_dep1/3/7`) sind beide Töpfe 0.
Ältere Kanal-CSVs haben keine `mobsim_end_s`-Zeile.

### 2.32 1d gegen 1c an den gemessenen Punkten: eine Achse trägt, die andere nicht

`trägt mit Einschränkung` · 2026-08-10. Gegenüberstellung der beiden bislang einzigen gültigen
Betriebspunkte (`m1d010`, θ=0,10, Sim-PC · `chid600w21`, χ=600, Dev-PC), beide gegen die
10-Sitzer-Baseline `basew21`:

> **Annotation 2026-08-27 — die Absolutzahlen dieser Tabelle sind nicht mehr anschlussfähig.**
> Alle drei Läufe stammen von vor dem 2026-08-11, vergleichen also Gleiches mit Gleichem; die
> *relativen* Aussagen unten tragen weiter. Nicht übertragbar sind die Bezugswerte: `basew21` =
> 8.973 ist als armübergreifender Anker zurückgezogen (§2.48, Ersatz 9.183), die Läufe sind bei
> 150 Iterationen unkonvergiert (§2.47), und die 1c/1d-Punkte fallen zusätzlich unter die
> Depot-Hinfälligkeit (§2.41). Diese Zahlen dürfen nicht neben Nach-REGRET-Zahlen in dieselbe
> Tabelle.

| | Pakete zugestellt (brutto) | Pax-Fahrten | Δ Pax gegen basew21 |
|---|---|---|---|
| Baseline `basew21` | ~100 % (6052, unassigned 0) | 8973 | — |
| 1d `m1d010` | **97,9 %** (5894/6020) | 7488 | **−16,6 %** |
| 1c `chid600w21` | **93,7 %** (5671/6051) | 7326 | **−18,4 %** |

**Paketachse: belastbar.** 4,2 pp Unterschied liegen außerhalb jedes hier gemessenen
Rauschbands. **Pax-Achse: nicht auflösbar.** Die 1,8 pp entsprechen 162 Fahrten, und der
Rauschboden auf diesem Kanal ist ~113 Fahrten — die Spanne der drei Läufe mit praktisch keiner
Fracht (θ=0,40/0,50/1,00: 8949 / 8914 / 9027). Die ehrliche Fassung ist deshalb: *1d stellt klar
mehr Pakete zu; dass es dabei auch weniger Pax-Fahrten kostet, ist nicht belegt.*

Drei Vorbehalte, die vor jeder Übernahme ins Paper stehen müssen: **je ein einzelner Punkt** pro
Arm (der χ-Sweep fehlt noch, δ(χ) ist nicht bekannt — 1c könnte einen Punkt haben, der der
Dominanz entgeht); der **Sitz-Confound** aus §2.21 Punkt 3 (1c fährt 8 Sitze, die −18,4 %
enthalten den Sitzverlust *und* das Mitnehmen, untrennbar ohne einen 8-Sitz-Kontrolllauf über
iter150 — `suref8` existiert nur mit `maxIter=1`); und der **Cross-Machine-Drift** aus §2.30
(1d 6020 Pakete, 1c 6051).

**Normalisierungs-Falle, beim Zeichnen aufgefallen.** Die θ-Prozentwerte in §1.2 sind gegen
**`basew21` (8973)** gerechnet, nicht gegen den Kontrollarm **`ctrl1d` (9027)** desselben Sweeps.
Beide Referenzen sind vertretbar und beantworten verschiedene Fragen — `ctrl1d` ist der
*gepaarte* Bezug (gleiche Maschine, gleiche Nachfrage, identischer Modulstack, nur θ variiert)
und damit der richtige für Aussagen *innerhalb* der θ-Kurve; `basew21` ist der *armübergreifende*
Bezug und der richtige für 1c↔1d↔Baseline. Sie unterscheiden sich um 0,6 %, was θ=0,10 zwischen
−16,6 % (basew21) und −17,0 % (ctrl1d) verschiebt. **In einer Tabelle darf nur eine von beiden
vorkommen**, und welche, muss dabeistehen.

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

### 2.35 Das χ-Gate verrechnete den Umweg auf der Summe — echter Umweg bis zur eigenen Standzeit las sich als Null

`behoben 2026-08-13` · **Defekt in der Entscheidungsgröße des 1c-Arms, nicht bloß im Instrument.**

⚠️ **Nachtrag v2 (2026-11-24):** Die Bein-Form unten ist nicht in jedem Fall richtig (Audit SU-01):
Folgt der Dropoff direkt auf den Pickup, bucht MATSim die ganze ersetzte Fahrt auf das Pickup-Bein,
und das Gate wird zu streng oder zu lasch. Die Zahl „215 von 218 verfallenen Segmenten hatten ein
Minimum unter χ“ steht auf einer Spalte, die Vorfilter-Schätzungen und Exaktwerte mischte (SU-02).
v2 rechnet die Summenform mit der tatsächlichen Haltezeitänderung (`chiGateForm=marginal`) und
zählt nur die Exaktstufe (§2.94).

Das Gate zog die Eigenstandzeit des Pakets von der **Summe** beider Beine ab und klemmte einmal:

```
alt:  detourOnly = max(0, totalTimeLoss − [depotPickup(n) + segmentDwell(n)])
neu:  detourOnly = max(0, pickupTimeLoss  − max(depotPickup(n),  60 s))
                 + max(0, dropoffTimeLoss − max(segmentDwell(n), 60 s))
```

**Warum die Summenform falsch ist.** `InsertionDetourTimeCalculator` bildet jedes Bein separat, und
jedes Bein enthält **die Standzeit seines eigenen Stops**: das Pickup-Bein die Depot-Ladezeit, das
Dropoff-Bein die Türstandzeit. Für einen **neuen** Stop ist `stopDuration` exakt die Dauer dieses
Requests — die Subtraktion hebt sie punktgenau weg und lässt `toTT + fromTT − replacedDriveTT`
stehen, also den reinen Fahrumweg. Für einen **gleich-verlinkten** Stop trägt das Bein nur die
*zusätzliche* Standzeit (`ParallelStopTimeCalculator`-max-Semantik) und **überhaupt keine
Fahrterme** — dort ist der wahre Fahrumweg 0. Zieht man aber die Nominalstandzeit **beider** Stops
von der Summe ab, wird die Überzahlung des mitgenommenen Beins gegen echtes Fahren auf dem
**anderen** Bein verrechnet: bis zu `ownDwell(n)` Sekunden realer Umweg lasen sich als 0.

**Zweiter, kleinerer Bias in derselben Größenklasse — mit behoben.** Der Abzug nahm die
*nominale* Eigenstandzeit, der Fahrplan kennt aber einen Boden: `MinimumStopDurationAdapter`
(`drtCfg.getStopDuration() = 60 s`) macht jeden Stop mindestens 60 s lang. Ein Ein-Paket-Segment
lädt nominal 30 s, im Fahrplan aber 60 s — der Abzug von 30 s ließ also 30 s **eigene Standzeit**
im Rest stehen und zählte sie als Umweg. Richtung: Gate zu **streng**, also entgegengesetzt zum
Hauptfehler. Bei χ=600 unter 5 %, bei χ=60 die halbe Schwelle — im neuen Sweep-Gebiet also nicht
vernachlässigbar. Jetzt zieht das Gate je Bein `max(Eigenstandzeit, Boden)` ab und liest den Boden
aus **derselben** `drtCfg`-Quelle, die den Adapter parametrisiert (zwei Literale wären genau die
Drift, die hier zu vermeiden ist). Der Dropoff-Boden bindet in dieser Parametrisierung nie
(`segmentDwellSeconds(1) = 120 s`).

**Kein Doppel-Zufall nötig, deshalb der Normalfall.** Jedes Paketsegment startet am `parcelDepot`;
ein mitgenommener Depot-Stop ist die Regel, nicht die Ausnahme. Ein Bein genügt. Messbild in
`chid600det` (χ=600, 3104 Segmente, 6009 Pakete, 11 849 786 Evaluationen): **1096 Segmente (35 %)
melden exakt 0** — jedes davon mit ≥ 123 Evaluationen, es ist also gemessen und nicht defaultet.
Kanten der Fehlgröße: `ownDwell(1)=150 s`, `ownDwell(13)=1290 s`.

**Was das entwertet.** Die beiden bislang einzigen 1c-Punkte `chid600w21` und `chid600det` haben
Pakete unter der Summenform **zugelassen** — die Entscheidung, nicht nur die Anzeige, war betroffen.
Der Fix ist strikt **strenger** (kein unverdientes Guthaben mehr), die Zustellquote bei χ=600 kann
also nur fallen oder gleich bleiben. **Wie weit, ist aus der vorhandenen Datei nicht invertierbar**:
für ein Segment mit gemeldeter 0 liegt der wahre Fahrumweg irgendwo in `[0, ownDwell(n)]`, das Clamp
hat die Information vernichtet. Genau dafür ist der χ=600-Anker-Rerun die Messung, nicht die
Schätzung. Vom θ-Sweep und dem gesamten 1d-Arm ist **nichts** betroffen: `chiThreshold` existiert nur
in `hagrid.integrated.shareduse` + der Simulations-Verdrahtung, `theta` nur in
`hagrid/integrated/modular/ModularTourDispatcher.java`.

**Was aus der `chid600det`-Messung trotzdem trägt.** Die Kernaussage lebt in der
Entscheidungsvariablen des Gates selbst und ist gegen den Defekt robust, weil er nur nach unten
verzerrt: **215 der 218 verfallenen Segmente (98,6 %) hatten ein Minimum unter χ=600** — sie wurden
nicht von der Schwelle gehindert. Worst-Case-Korrektur (jedem verfallenen Segment das volle
`ownDwell` als unterschlagenen Umweg gutgeschrieben) hebt nur **16 von 218 (7,3 %)** über 600 s;
Grund: **178 der 218 sind Ein-Paket-Segmente** mit `ownDwell = 150 s`, es ist kaum Guthaben da, in
dem sich etwas verstecken könnte. Nicht tragend und **nicht zitierbar** sind dagegen alle
Niveauzahlen derselben Datei — Median 127 s (verfallen) / 25 s (zugestellt), `p25 = 0` (das ist die
Klemmgrenze, kein Quantil: 35 % Punktmasse), „19 Segmente fuhren umsonst mit", `expired_cheapest_s`.

**Nebenbefund, der die Deutung dreht.** Verfallene Segmente sind *kleiner* (1,41 vs. 1,98 Pakete) —
die F1-Hypothese „große Segmente kippen heraus" ist damit invertiert — und wurden im Median
**17 477** mal evaluiert gegen **1 140** bei den zugestellten (Verteilungen berühren sich kaum:
Minimum verfallen 15 907 > Median zugestellt 1 140). Der zirkuläre Teil davon ist die
`ParcelOnlyRetryQueue` (sie bietet jede Runde neu an, bis das Fenster zugeht); der nicht-zirkuläre
Teil ist, dass über ~17 k Angebote hinweg der billigste Kandidat billig **blieb** und Kandidaten den
Kostenrechner erst *nach* Kapazitäts- und Zeitfensterfilter erreichen. Übrig bleibt Konkurrenz:
das Fahrzeug, das es günstig mitgenommen hätte, war jede Runde anderweitig verplant.

**Konsequenz für den Sweep** (BACKLOG): das informative Gebiet liegt **unter 200 s** (bei 60 s
trennen sich zugestellt/verfallen 28 % vs. 64 %, zwischen 200 und 900 s bewegt sich die zulässige
Menge kaum). Dort ist das unverdiente Guthaben **so groß wie die Schwelle selbst oder größer**
(150 s = 75 % von χ=200, > χ=120, 2,5 × χ=60) — ein Sweep auf der Summenform hätte dort den Defekt
gemessen, nicht die Politik. Deshalb ist der Fix Voraussetzung für Block 1 und nicht dessen
Fußnote. χ=0 (nur Piggyback) wird damit ein eigenes Politikszenario statt eines Randwerts.

**Tests.** `ChiGateInsertionCostCalculatorTest` 17 → 23, `ChiGateDetourStatsTest` 8 → 9. Die alten
Fixturen waren **konstruktionsblind**: der Helfer legte den ganzen `totalTimeLoss` auf das
Pickup-Bein und 0 auf das Dropoff-Bein, in dieser Lage sind Summen- und Bein-Form identisch — die
Suite war während des gesamten Defekts grün. Jetzt buchstabiert jede Fixtur beide Beine aus, und drei
Regressionen sind so gelegt, dass die beiden Formen sich im **Urteil** unterscheiden, nicht nur in
einer Zahl (n=1: 100 s statt 70 s, blockiert bei χ=90 · n=13: 300 s statt 0 s, blockiert bei χ=200 ·
Spiegelfall mit mitgenommener Zustellung: 400 s statt 0 s). Eine Fixtur mit vertauschten
Bein-Konstanten fällt auf (60 s statt 0 s), eine weitere pinnt den 60-s-Boden: ein solo
eingefügtes Ein-Paket-Segment ohne Fahrumweg muss bei χ=0 **durchgehen** — ohne Boden läse es
30 s Umweg und würde abgelehnt.

**Offen, aus derselben Messung:** `chid600w21` brauchte 7,0 h, `chid600det` mit identischer 1c-Config
**11,9 h** (+70 %) — Kandidaten: das `recordEvaluation` im DRT-Hot-Path (11,85 Mio.
`ConcurrentHashMap`-Zugriffe aus den *parallelen* Insertion-Providern; der Kommentar dort adressiert
CAS-Schreibvorgänge, nicht Map-Contention), REGRET_INSERTION (§2.34, +9,2 %), Codedrift seit
2026-07-31. Über 24 Pflichtläufe sind das ~120 h, der Diskriminator kostet ~1 h.

Verwandt: §2.3 (χ als untere Schranke — richtige Richtung, aber die dort genannte Ursache
„Teil-Piggyback" war nur die halbe: nicht der gemessene Umweg war unvollständig, sondern die
Verrechnung), §2.31 (das Instrument, das diesen Defekt überhaupt sichtbar gemacht hat),
§2.24 Punkt 4 (`calculate()` je Kandidat, nicht je Entscheidung).

---

### 2.36 Tourdauer hat ein Innenoptimum bei 3,5 h — die Fracht wird effizienter, das System nicht

> ⚠️ **Vorbehalt, nachgetragen 2026-08-18: §2.36–§2.38 stehen auf der ALTEN, providergebundenen
> Depotlogik.** Am 2026-08-17 wurde die Umstellung auf bezirksscharfe Depotzuordnung für 1c/1d
> beschlossen (Spec/Plan `docs/superpowers/{specs,plans}/2026-08-17-integrated-district-depot-assignment*`,
> beide noch ungetrackt) — mit der ausdrücklichen Konsequenz, dass **alle bisherigen
> 1c/1d-Kalibrierläufe hinfällig sind**. Alle Läufe dieser drei Abschnitte (`b120rg`, `f150t015`,
> `f150d40`, `f150d45`, `f150d70`) sind davor entstanden.
>
> **Was das trifft:** jede Niveauzahl — die +7,5 % des besten Punktes, €/Paket, €/Fahrt, und
> besonders die 1.187,93 km Leerfahrt, denn genau dort greift die Umstellung an (Ø Depotdistanz je
> Paket 6,63 km → 1,92 km). Der mit 21 % der Lücke bezifferte Leerfahrt-Kanal wird sich deutlich
> verkleinern; die Richtung ist **zugunsten von 1d**, die Aussage „1d verliert in jeder
> Cap-Einstellung" ist damit **nicht** auf die neue Depotlogik übertragbar.
>
> **Was voraussichtlich trägt**, weil es Mechanismus und Messgüte betrifft, nicht Niveau: die
> Identität Cap ↔ Tourenzahl (7 h ⇒ 41 Touren = Baseline), die Beobachtung, dass der Frachtkanal
> glatt und die Pax-Seite rauh ist, und der Befund, dass die Rauheit der Kostenfläche so groß ist
> wie die verglichenen Differenzen. Das ist vor einer Wiederverwendung zu prüfen, nicht zu
> unterstellen. Die Baseline bleibt laut Beschluss bewusst providergebunden und wird **nicht** neu
> gerechnet — der Headline-Vergleich enthält danach Konsolidierung und Integration gemeinsam.
>
> **Nachtrag 2026-08-26:** §2.36–§2.38 selbst führen keine NOx-Zahlen, aber ihre Läufe sind die
> Datenbasis, aus der solche Zahlen abgeleitet würden — und jede so abgeleitete NOx-Zahl wäre aus
> **zwei unabhängigen Gründen** Altstand, nicht nur einem: (a) sie läge vor dem
> Kaltstart-Zuschlag (§2.29) — reine Hot-Emissionen, ohne Kaltstart —, **und** (b) sie läge vor
> der Depotlogik-Umstellung von oben. Beide Gründe zusammen nennen, nicht nur den Depot-Vorbehalt.


`trägt` · 2026-08-17 · **Der dritte und letzte der drei 1d-Hebel ist vermessen; keiner schließt die Lücke.**

Alle Läufe `fleetSize=150, idleThreshold=0.15, maxIter=150, jspritIter=100`, gegen die
nachgezogene REGRET-Baseline `b120rg` (87.046,09 €/Tag, 9.076 Fahrten). Kosten post-hoc nach
`cost_parameters.csv` v0.7-draft (Overhead = 0), **nicht** nach jsprits interner Zielfunktion:

| Cap | Touren | Swaps | Leerfahrt km | Service km | Fracht-h | Fahrten | vs Ziel | €/Tag | vs Baseline |
|---|---|---|---|---|---|---|---|---|---|
| 2,5 h | 134 | 268 | 1.809 | 4.064 | 377,9 | 8.797 | −3,07 % ✗ | 94.973,65 | +9,1 % |
| **3,5 h** | 89 | 178 | 1.188 | 3.259 | 331,4 | 9.070 | −0,07 % ✓ | **93.570,57** | **+7,5 %** |
| 4,5 h | 65 | 130 | 846 | 2.893 | 307,8 | 9.005 | −0,78 % ✓ | 94.182,63 | +8,2 % |

**Der Mechanismus ist der Befund, nicht die Zahl.** Von 3,5 h auf 4,5 h verbessert sich *jeder*
Frachtkanal deutlich: Touren, Swaps und Retooling −27,0 %, Leerfahrt −28,8 %, Servicekilometer
−11,2 %, Fracht-Fahrzeugstunden −7,1 % (−23,6 h). Trotzdem steigen die Systemkosten um 612 €/Tag,
weil die **Pax-Seite** verliert: `drt_tour_hours_total_pax` +2,2 % (1.991 → 2.036 h),
`drt_wait_hours_total` +9,9 % (481 → 529 h), Fahrten −0,7 %, Ablehnungen +31,0 %. Die 23,6
gesparten Frachtstunden werden von 44,7 zusätzlichen Fahrgaststunden mehr als aufgefressen.
Deutung: 65 *lange* Fahrzeugsperren zerreißen den Fahrgastbetrieb stärker als 89 *kurze* — ein
Fahrzeug, das 4,5 h weg ist, fehlt über einen ganzen Nachfragepeak. **Tourlänge ist im modularen
Konzept kein Fracht-Optimierungsproblem, sondern ein Zielkonflikt zwischen Bündelungsvorteil und
Flottenverfügbarkeit.** Das ist die verallgemeinerbare Aussage; die 3,5 h selbst sind
netz- und nachfragespezifisch.

**⚠️ Der 4,0-h-Lauf hat die Glattheitsannahme widerlegt — und damit die innere Rangfolge
(2026-08-17 abends).** Die oben notierte Vorhersage war **93.624,71 €/Tag**; gemessen wurden
**94.256,91 €/Tag** — daneben um **+632 €/Tag (+0,68 %)**. Der Punkt liegt damit nicht zwischen
3,5 h und 4,5 h, sondern **über beiden**:

| Cap | Touren | Swaps | tour_h | veh_km | Fahrten | vs Ziel | €/Tag | vs Baseline |
|---|---|---|---|---|---|---|---|---|
| 2,5 h | 134 | 268 | 2.362,2 | 53.509 | 8.797 | −3,07 % ✗ | 94.999,72 | +9,10 % |
| **3,5 h** | 89 | 178 | 2.322,6 | 53.178 | 9.070 | −0,07 % ✓ | **93.596,42** | **+7,49 %** |
| 4,0 h | 75 | 150 | 2.351,6 | 51.857 | 8.957 | −1,31 % ✗ | 94.256,91 | +8,25 % |
| 4,5 h | 65 | 130 | 2.343,6 | 52.786 | 9.005 | −0,78 % ✓ | 94.208,38 | +8,19 % |

**Der Fehlschlag ist das Ergebnis.** Die Abweichung der Vorhersage (632 €/Tag) ist praktisch
**gleich groß wie der Unterschied, den ich rangiere** (3,5 h ↔ 4,5 h: 612 €/Tag). Die Rauheit der
Fläche entspricht also der Effektgröße — der Vorbehalt von heute Mittag ist damit nicht nur
bestätigt, sondern **verschärft**: es geht nicht bloß um die genaue Scheitellage, die Fläche ist auf
der Skala der berichteten Differenzen messbar unglatt und nicht konvex (4,0 h liegt über 4,5 h).
Bestätigend: `tour_h` ist **nicht monoton** (2.362 / 2.323 / 2.352 / 2.344) und `veh_km` auch nicht,
während die Tourenzahl streng monoton fällt (134 / 89 / 75 / 65). Die Fracht-Seite reagiert glatt
auf den Cap, die **Systemantwort** nicht. Der 4,0-h-Punkt fällt zudem mit −1,31 % Fahrten durch die
1-%-Zulässigkeitsregel, 4,5 h mit −0,78 % nicht — auch das nicht monoton.

**Was danach noch trägt:** (a) 2,5 h ist eindeutig schlechter (1,6 pp ≈ 4 × Rauheit); (b) 3,5 h ist
der billigste **und** zulässige der vier gemessenen Punkte; (c) der Mechanismus der
Vorzeichenumkehr, weil die Kanalbewegungen zwischen 3,5 h und 4,5 h (Fracht −23,6 h, Pax +44,7 h)
größer sind als die Rauheit von ~19 Lohnstunden. **Was nicht trägt:** jede Aussage über die
Scheitellage innerhalb [3,5 h; 4,5 h] und das Vorzeichen des Netto-Effekts zwischen benachbarten
Punkten. Für eine belastbare Kurve braucht es ≥3 Seeds je Cap → BACKLOG `[H]`
Multi-Run-Aggregation. **Konsequenz für die Formulierung:** „3,5 h ist das Innenoptimum" ist als
Punktaussage zurückzuziehen; tragfähig ist „der operative Bereich liegt bei 3,5–4,5 h, unterhalb
davon wird es klar teurer".

_Hinweis zur Rekonziliation:_ die absoluten €-Werte liegen ~29 €/Tag (0,03 %) über den vormittags
notierten, weil der Van-Mix der Baseline jetzt aus deren **eigener** `kpis_provider.csv` gelesen
wird (5 × size_s / 30 × size_m / 6 × size_l, Präfix `vtype:`) statt aus einem Vorlauf. Alle
Relativaussagen ändern sich um ≤0,01 pp.

**Bilanz aller drei Hebel** — bester zulässiger 1d-Punkt bleibt **+7,5 %**:

| Hebel | Bestwert | Spielraum |
|---|---|---|
| θ (Reserve-Gate) | 0,15 | 1,7 pp, Optimum erreicht |
| Flottengröße | 150 (zulässig ab ~149) | ~0,7 pp |
| Tourdauer | 3,5 h (Bereich 3,5–4,5 h) | 0 — 3,5 h war bereits der beste Punkt |

**Interpolation als Vorhersage, nicht als Fit — und sie ist gefallen.** Die exakte Parabel durch
die drei Punkte (Krümmung +1.007,57 €/Tag·h⁻², Steigung bei 3,5 h −395,51 €/Tag·h⁻¹) legte den
Scheitel auf **3,696 h** und sagte für 4,0 h **93.624,71 €/Tag** voraus. Die Zahl war notiert,
**bevor** der Lauf um 08:40 startete — er war damit ein Test der Glattheitsannahme, keine
Bestätigung. **Er ist durchgefallen** (Messung 94.256,91 €/Tag, +632 €/Tag daneben) → nächster
Block. Die Parabel-Deutung ist damit zurückgezogen; sie bleibt hier nur als Protokoll dessen
stehen, was vorhergesagt und dann widerlegt wurde.

Verwandt: §2.34 (REGRET_INSERTION, auf dem diese Baseline steht), §2.38 (die Cap-Asymmetrie, die
diesen Sweep in ein anderes Licht rückt), §2.33 (jsprit optimiert *nicht* gegen diese Kostenfunktion).

---

### 2.37 Das Schichtfenster ist kein Integrationshebel — es skaliert beide Arme fast gleich

`trägt` · 2026-08-17 · **Ohne neuen Lauf entschieden. Enthält eine Korrektur an meiner eigenen früheren Rahmung.**

Der als „fünfter Hebel" vorgemerkte Kandidat war das DVRP-Servicefenster der DRT-Fahrzeuge
(`t_0=0, t_1=86400` in der Flottendatei). Die Frage ließ sich vollständig aus vorhandenen
Läufen beantworten, weil die **Definition der bepreisten Größe** sie entscheidet.

**Was die Kostenfunktion tatsächlich bepreist.** `drt_tour_hours_total` = `tour_s = sum_active`
mit `active = last_prod[v] − first_prod[v]`
([drt_service_time.py:396](../parcel-demand-2-matsim-pipeline/analysis/drt-headline/drt_service_time.py#L396)) —
die **aktive Spanne** vom ersten produktiven Task bis zum letzten, *nicht* das Schichtfenster
`t_1 − t_0`. Ein engeres Fenster kann die Rechnung also nur dort senken, wo es diese Spanne an
den **Rändern** abschneidet.

**Korrektur.** Meine frühere Formulierung, der fünfte Hebel liege dort, „wo die 481 Leerlaufstunden
mit 16.100 €/Tag sitzen", war im Mechanismus falsch. Diese 481 h sind
`waiting_s = tour_s − drive − stop − freight`, also Leerlauf **innerhalb** der Spanne, mitten am
Tag. Kein Schichtfenster erreicht sie. Erreichbar sind nur die Randstunden, und die sind klein.

**Gemessen** (Event-Rekonstruktion, reproduziert die publizierten KPIs exakt: 2.322,55 h und
481,288 h für `f150t015`; 1.908,70 h / 390,68 h für `b120rg`):

| Fenster | Baseline €/Tag | 1d €/Tag | neue Lücke | Fahrten in den Rändern |
|---|---|---|---|---|
| 00:00–24:00 (Status quo) | 87.046 | 93.571 | **+7,50 %** | — |
| 05:00–23:00 | 84.426 | 90.651 | +7,37 % | 342 (3,8 %) |
| 06:00–22:00 | 80.671 | 86.574 | +7,32 % | 870 (9,6 %) |
| 07:00–21:00 | 75.173 | 80.324 | +6,85 % | 1.795 (19,8 %) |

**Warum der Hebel tot ist.** Das Fenster ist ein **Szenario-Designparameter beider Arme**, kein
1d-Merkmal: die Baseline-DRT-Flotte hat dasselbe 0–24-Fenster und verliert beim Kürzen
dasselbe. Pro Fahrzeug trägt die Baseline sogar *mehr* Randzeit (0,653 h) als 1d (0,602 h) — ein
engeres Fenster hilft ihr also relativ geringfügig **mehr**. Selbst ein brutales 14-h-Fenster
bewegt die Lücke nur um 0,65 pp und vernichtet dafür ein Fünftel aller Fahrten; es fiele durch
die 1-%-Zulässigkeitsregel um das Zwanzigfache. Die Randfahrten sind zudem **nicht
umverteilbar**: außerhalb des Fensters darf kein Fahrzeug fahren, sie entfallen ersatzlos.

**Was bleibt.** Der Mehr-Leerlauf von 1d (481 h vs 391 h, +90 h ≙ 3.022 €/Tag) ist pro Fahrzeug
praktisch identisch (3,32 vs 3,26 h) — er ist ein reiner **Flottengrößeneffekt** der 150 statt
120 Fahrzeuge, also bereits der Preis der Fracht-Verdrängung und kein eigener Hebel. Die
Zahlen der Tabelle sind Obergrenzen (reine Spannenkürzung, ohne Rückwirkung des Umplanens).

Verwandt: §2.36 (die drei vermessenen Hebel), §3.10 (das *Liefer*-Fenster — anderer Parameter,
gleiche Lehre: ein Fenster, das nie bindet, erklärt nichts).

---

### 2.38 Der Vergleich ist in der Tourdauer asymmetrisch: Baseline 7 h, 1d 3,5 h

`trägt` · 2026-08-17 · **Modellannahmen-Audit. Eine Asymmetrie gefunden, drei Verdächtige entlastet.**

Anlass war die Frage, ob die schwache 1d-Performance am Modell statt am Konzept liegt.
Geprüft: Höchstgeschwindigkeit, Kapsel-Wechselzeit, Hub-Positionierung, Servicezeiten — plus
das, was dabei auffiel.

**Entlastet (alle drei symmetrisch zwischen den Armen):**
- **Geschwindigkeit** — `maximumVelocity` der Vans steht bei 140/160 km/h, die DRT-Fahrzeuge
  fahren Netz-Freespeed; der Autonomie-Cap (`autonomousMaxSpeedKmh = 30`) ist inaktiv, weil die
  Läufe `conventional` sind. Kein Cap bindet unterhalb des Freespeeds → Wirkung 0 €/Tag.
  *(Nebenbefund ohne Wirkung: size_m/size_s haben mit 160 km/h einen **höheren** Cap als size_l
  mit 140 — inhaltlich verdreht, aber folgenlos, da beide nie binden.)*
- **Hub-Positionierung** — beide Arme laden dieselben Depots aus derselben Quelle
  (`LmdDepotLoader.load(depotCsv, network)`, je LSP ein synthetisches Depot). Kein Bias.
- **Servicezeiten** — `DURATION_PER_PARCEL_MIN = 2`, `MAX_DURATION_PER_STOP_MIN = 15`, in
  beiden Armen dieselben Konstanten.
- **Kapsel-Wechselzeit** — `Modular.RETOOLING_S = 420` s (Spec §6.1), 178 Swaps = 20,77 h =
  **695 €/Tag = 10,6 % der Lücke**. Real, aber selbst ein *kostenloser* Wechsel ließe +6,7 %
  stehen. Kein Erklärer.

**Die Asymmetrie.** Der LMD-Baseline-Arm routet mit `HAGRIDRouterUtils.MAXROUTEDURATION = 25200`
(**7 h**), der modulare Arm mit dem CLI-`maxTourDuration` (**3,5 h** Default) —
[LausitzFreightPreprocessor.java:163](../parcel-demand-2-matsim-pipeline/src/main/java/hagrid/integrated/freight/LausitzFreightPreprocessor.java#L163)
vs. [:225](../parcel-demand-2-matsim-pipeline/src/main/java/hagrid/integrated/freight/LausitzFreightPreprocessor.java#L225),
wo der Kommentar es selbst benennt: *„capped at the Modular tour duration (not the 7h shift)"*.
Bei identisch 6.052 Paketen:

| | Baseline LMD | 1d modular | Verhältnis |
|---|---|---|---|
| Touren | 41 | 89 | 2,17 |
| Fracht-km | 2.702 | 4.447 | 1,65 |
| Fracht-h | 266,8 | 331,4 | 1,24 |
| Pakete je Tour | 147,6 | 68,0 | 0,46 |
| **Tourdauer-Cap** | **7 h** | **3,5 h** | **0,50** |

Die Tourenzahl skaliert fast exakt invers mit dem Cap (Tour×Cap: 335 / 312 / 293 bei 2,5 / 3,5 /
4,5 h), was bei 7 h auf **~45 Touren** extrapoliert — die 41 der Baseline. **Der Tourenzahl-Unterschied
*ist* der Cap-Unterschied**, nicht das Konzept. Bestätigend: die Kapsel ist mit 68 von 216 Paketen
nur zu **31 %** gefüllt, während die Vans 148 Pakete gegen 100/165/230 tragen — die Kapazität bindet
nicht, die Dauer bindet (mittlere Tour 3,490 h gegen 3,500 h Cap). Und jsprit bestraft im 1d-Arm
jede Tour mit 189,15 €/Tag (Kostenspender = größter Van, `ModularVehicleTypes`) und kommt
*trotzdem* auf 89 Touren: der Cap bindet hart, es ist kein Heuristik-Artefakt.

**Ist die Asymmetrie ein Defekt?** Nein — sie ist verteidigbar: ein Kapselfahrzeug ist ein
DRT-Fahrzeug auf Exkursion und kann nicht 7 h fehlen, das ist der Kern des Konzepts. Aber die
3,5 h sind ein **gesetzter Parameter**, kein physikalischer Zwang, und der Konkurrent bekommt das
Doppelte. Solange das so steht, misst der Vergleich Konzept **und** Cap gemeinsam.

**Konsequenz — Revision einer eigenen Aussage.** Nach §2.36 hatte ich den 7-h-Kontrollarm für
erledigt erklärt („das Optimum ist eingeklammert"). Als *Optimierungsfrage* stimmt das weiterhin.
Als **Symmetriefrage** ist er jetzt der wichtigste offene Lauf: er ist die einzige Konfiguration,
in der 1d und Baseline dieselbe Freiheit haben. Die Erwartung aus §2.36 ist, dass er *schlechter*
ausfällt als 3,5 h (die Pax-Seite bestraft lange Sperren) — dann wäre die Aussage sauber und
stärker als heute: *auch bei voller Cap-Parität verliert das modulare Konzept.* Fällt er besser
aus, ist der bisherige 1d-Nachteil teilweise ein Parameter-Artefakt und die drei Sweeps sind auf
der falschen Achse gefahren worden.

**Gewichtung der übrigen Kanäle** gegen die Lücke von 6.524 €/Tag (Obergrenzen, Leerfahrt-Stunden
mit der mittleren Frachtgeschwindigkeit 36,5 km/h approximiert):

| Kanal | €/Tag | Anteil an der Lücke |
|---|---|---|
| Fracht-Stunden zum DRT-Lohnaufschlag (33,45 statt 28,99 €/h) | 1.478 | 22,7 % |
| davon allein Türstandzeit 188,68 h | 842 | 12,9 % |
| Leerfahrt 1.187,93 km (32,6 h + km-Kosten) | 1.369 | 21,0 % |
| Retooling 20,77 h | 695 | 10,6 % |

Die Leerfahrt ist strukturell: der Baseline-Van *startet* im Depot, das 1d-Fahrzeug muss erst
hinfahren. Sie ist über die Depotlage reduzierbar, aber nicht abschaffbar — und eine Depot-Verlegung
wäre eine Änderung der **Eingangsdaten**, kein Parameter-Sweep.

**✅ AUFGELÖST 2026-08-18 — der 7-h-Kontrollarm ist gefahren (`f150d70`).** Ergebnis in einem Satz:
**die Cap-Asymmetrie erklärt die Tourenzahl vollständig und den Frachtpreis zu zwei Dritteln, aber
sie ist nicht der Grund, warum 1d verliert.**

Bei 7 h produziert 1d **exakt 41 Touren** — die Zahl der LMD-Baseline. Die Extrapolation in §2.36
sagte ~45; gemessen sind es 41, die Vorhersage war also konservativ und die These „der
Tourenzahl-Unterschied *ist* der Cap-Unterschied" ist bestätigt, nicht nur plausibel.

M11-Marginalzurechnung (Fracht zahlt eigene Fahrzeugstunden + eigene km, Pax den Rest samt
Fixblock), alle 1d-Punkte gegen `b120rg`:

| Arm | Cap | Touren | System €/Tag | €/Paket | vs Basis | €/Fahrt | vs Basis | Fahrten vs Ziel |
|---|---|---|---|---|---|---|---|---|
| Baseline | 7,0 h | 41 | 87.073 | 1,497 | — | 8,596 | — | — |
| 1d | 3,5 h | 89 | 93.595 | 2,004 | +33,9 % | 8,982 | +4,5 % | −0,07 % |
| 1d | 4,0 h | 75 | 94.256 | 1,916 | +28,0 % | 9,228 | +7,4 % | −1,31 % |
| 1d | 4,5 h | 65 | 94.207 | 1,847 | +23,4 % | 9,221 | +7,3 % | −0,78 % |
| 1d | 7,0 h | 41 | 95.327 | 1,685 | **+12,6 %** | 9,031 | +5,1 % | **+3,87 %** |

**Drei Befunde, und der dritte ist der wichtige.**

1. **Der Frachtkanal ist sauber und monoton**: der Aufschlag je Paket fällt über alle vier Caps
   gleichmäßig (+33,9 → +28,0 → +23,4 → +12,6 %). Anders als die Systemsumme (§2.36) zeigt er
   **keine** Rauheit — die Unglattheit der Gesamtkosten sitzt also nachweislich auf der Pax-Seite,
   nicht in jsprits Tourenplanung. Das ist ein eigenständiges methodisches Ergebnis: es sagt, wo
   Seed-Bänder gebraucht werden und wo nicht.
2. **Auch bei voller Cap-Parität bleibt Fracht +12,6 % teurer je Paket.** Der Cap erklärt also gut
   zwei Drittel des Frachtaufschlags, aber nicht alles; der Rest ist die Konzeptlast (Anfahrt zur
   Kapsel, Retooling, DRT-Lohnsatz statt LMD-Lohnsatz).
3. **Die Pax-Seite verbessert sich nie.** Über alle Caps kostet eine Fahrt 4,5–7,4 % mehr als in
   der Baseline, ohne Trend, der sich schlösse. **Das ist der irreduzible Teil** — die Verdrängung
   von Fahrgastbetrieb durch Frachtexkursionen lässt sich über die Tourdauer nicht wegstellen.

**Korrektur an meiner Erwartung.** In §2.36 stand, der 7-h-Lauf werde *schlechter* ausfallen und
damit die saubere Aussage „auch bei Cap-Parität verliert 1d" liefern. Die Systemsumme ist
tatsächlich am höchsten (+9,48 %) — **aber aus dem falschen Grund**: `f150d70` bedient **3,87 %
mehr Fahrten** als die Baseline (9.427 gegen 9.076), die Summe mischt also „kostet mehr" mit
„leistet mehr". Genau deshalb steht hier die M11-Zerlegung und nicht die Systemsumme. Die
Schlussfolgerung hält, ihre Begründung ist eine andere als erwartet.

**Direkt anschließendes Experiment (offen).** Der 7-h-Arm überliefert Fahrleistung, weil dieselben
150 Fahrzeuge seltener und kürzer für Fracht wegfallen. Eine faire Cap-Parität bräuchte bei 7 h
eine **kleinere Flotte**, die 9.076 Fahrten gerade trifft. Die Ersparnis ist **nicht** aus diesen
Daten hochzurechnen: der Flottensweep (§2.36) hat gezeigt, dass die Fahrzeugstunden *nicht* mit der
Flottengröße skalieren (150→140 ergab +0,7 %, 140→130 dann −13,1 %). Das ist zu messen, nicht zu
schätzen → BACKLOG.

Verwandt: §2.36 (die Sweeps, die unter dieser Asymmetrie gefahren wurden), §2.33 (jsprits
Zielfunktion bepreist keine Zeit — die Touren sind also *nicht* für die Größe optimiert, mit der
sie hier bewertet werden), §2.5 (Zustellquote/Overlay).

---

### 2.39 Der 15-Minuten-Stopp-Deckel bindet nach dem Pooling weit öfter — 59 h geschenkte Standzeit, poolinvariant

`trägt` · 2026-08-18 · **Nebenwirkung der bezirksscharfen Depotzuordnung (Task 2), gemessen auf dem geclippten Bestand.**

Pooling fasst alle Provider an einem Zustellsegment zu einem Stopp zusammen
(`DeliveryDistrictBuilder.PooledStop`) — damit steigt die Paketzahl je Stopp, und der Deckel
`min(2 min × Pakete, 15 min)` (`DURATION_PER_PARCEL_MIN = 2`, `MAX_DURATION_PER_STOP_MIN = 15`,
[LausitzFreightPreprocessor.java:63-64](../parcel-demand-2-matsim-pipeline/src/main/java/hagrid/integrated/freight/LausitzFreightPreprocessor.java#L63))
bindet ab 7,5 Paketen je Segment weit häufiger als vorher.

**Gemessen:** 29 % der Segmente (68 % der Pakete) überschreiten die 7,5-Paket-Schwelle, das
größte Segment trägt 81 Pakete. Die gesamte Standzeit fällt dadurch von 188,7 h auf 129,4 h —
**poolinvariant**: ungedeckelt wären es 201,7 h in BEIDEN Welten (gepoolt und ungepoolt), der
Unterschied entsteht ausschließlich durch den Deckel, nicht durch das Pooling-Konzept selbst.

Die integrierten Arme (1c/1d) erhalten dadurch **59 h** Standzeit-Ersparnis, die aus der Formel
kommt, nicht aus dem Integrationskonzept. Konsequenz für die Formulierung: eine Kosten- oder
Zeitersparnis, die aus dieser Standzeit-Differenz abgeleitet wird, darf dem Integrationskonzept
nicht ohne diesen Vorbehalt zugeschrieben werden.

**Akzeptiert** zur Konsistenz mit vorherigen Läufen — die Global Constraints des Plans
(`docs/superpowers/plans/2026-08-17-integrated-district-depot-assignment.md`) untersagen
ausdrücklich, den Deckel zu „reparieren"; seine Verzerrung ist eine dokumentierte, keine
verschwiegene Limitation.

---

### 2.40 Der Headline-Vergleich ist konfundiert: providergetrennte Baseline gegen konsolidierte integrierte Arme

`trägt` · 2026-08-18 · **Deckt sich mit dem bereits in §2.36 notierten Vorbehalt, hier als
eigenständiger, allgemeiner Punkt.**

Die Baseline bleibt bewusst providergebunden (ein Depot je LSP, `LmdDepotLoader`), während die
integrierten Arme (1c/1d) mit der bezirksscharfen Depotzuordnung (Task 2-7) alle Provider an
einem Segment zu einem Stopp und einem Bezirk konsolidieren. Jede Differenz zwischen Baseline und
integrierten Armen enthält daher **zwei Effekte gleichzeitig**: Konsolidierung (weniger Stopps,
weniger Depots, gemeinsame Touren) UND Integration (Pax-Fracht-Teilung). Die beiden sind mit dem
aktuellen Versuchsaufbau nicht trennbar.

**Was das nicht ist:** kein neuer Befund — die Konfundierung liegt in der Architektur selbst
(Baseline bewusst unverändert, spec 2026-08-17 §2 „Baseline is out of scope"), nicht in einem
Messfehler.

**Der Ausweg** ist bereits geplant, aber nicht Teil dieser Arbeit: eine „konsolidierte-Operator"-
Baseline-Variante (Bezirke, eigene Vans, aber keine Pax-Fracht-Integration) würde Konsolidierung
und Integration entkoppeln. Bis dahin ist jede Zahl, die „1c/1d spart X gegen die Baseline"
behauptet, als **Konsolidierung + Integration gemeinsam** zu lesen, nicht als reiner
Integrationseffekt.

Verwandt: §2.36 (Vorbehaltsbox, die dieselbe Tatsache für die Tourdauer-Sweeps notiert), §1.1
(Architekturentscheidung, Baseline providergebunden).

---

### 2.41 Alle bisherigen 1c/1d-Plausibilitäts- und Kalibrierläufe sind durch die Depotumstellung hinfällig

`trägt` · Nutzerentscheidung 2026-08-17, nachgetragen 2026-08-18 · **Betrifft JEDEN Lauf vor der
bezirksscharfen Depotzuordnung, nicht nur die in §2.36 genannten.**

Am 2026-08-17 wurde beschlossen, die providergebundene Depotzuordnung in 1c/1d durch eine
bezirksscharfe zu ersetzen
(`docs/superpowers/specs/2026-08-17-integrated-district-depot-assignment-design.md`). Ausdrückliche
Konsequenz: **jeder 1c- und 1d-Lauf, der vor dieser Umstellung entstand, gilt als überholt.**

**Was das konkret trifft:**
- **Alle χ-Aussagen für 1c** — jeder χ-Schwellenwert, jede χ-Sweep-Kurve, jede Aussage über die
  Segmentzuordnung (§2.3, §2.31, §1.2) wurde gegen die alte, providergebundene Depotlage
  kalibriert. Die Umstellung verschiebt die Ø Depotdistanz je Paket massiv (6,63 km → 1,92 km bei
  sieben offenen Depots, s. §2.36-Vorbehaltsbox) — jede χ-Schranke, die auf dem alten Umweg
  beruht, ist neu zu ziehen.
- **Alle Tourdauer-/Flottengrößen-Sweeps aus §2.34-§2.38**, s. dortige Vorbehaltsbox.

**Was NICHT betroffen ist:** der θ-Wertebereich [0,1-0,3] für 1d (Dispatch-Gate-Schwelle) ist eine
Aussage über das Dispatch-Verhalten bei gegebener Nachfrage am Fahrzeug, nicht über die Depotlage
— er bleibt gültig.

**Warum das hier steht statt nur in §2.36:** §2.36s Vorbehaltsbox ist auf die drei
Tourdauer-/Flottensweep-Abschnitte (§2.36-§2.38) verengt. Diese Eintragung macht den
Geltungsbereich vollständig: er umfasst jede 1c/1d-Zahl im gesamten Dokument, die vor 2026-08-17
gemessen wurde, ohne Ausnahme außer der genannten θ-Bandbreite.

---

### 2.42 Inbound-Sortierung ist nicht modelliert — nächstgelegene Depotzuordnung setzt bezirksscharfe Vorsortierung voraus

`trägt` · 2026-08-18 · **Neue, bisher unbenannte Modellannahme der bezirksscharfen
Depotzuordnung.**

Kein Modellbaustein transportiert ein Paket zu SEINEM Bezirksdepot. Die Zuordnung
„nächstgelegener offener Yard" (`DeliveryDistrictBuilder`) setzt still voraus, dass der Vorlauf
(Line-Haul) das Paket bereits dorthin liefert — also eine bezirksscharfe Vorsortierung, die VOR
der letzten Meile stattfindet.

Für einen einzelnen Betreiber im Hub-and-Spoke-Modell ist das plausibel (ein Betreiber kann seine
eigene Sortierung frei auf Bezirke ausrichten). Es ist aber eine **neue** Annahme — sie kostet in
der Realität Sortierinfrastruktur und -zeit, die im Modell nicht bepreist ist —, und die Baseline
bekommt sie nicht (dort bleibt jedes Paket am Depot des eigenen Providers).

`lmd-depots-regional-reference.csv` hält die Line-Haul-Variante (regionale statt Bezirksdepots)
für eine spätere Untersuchung vor, in der sich die Vorsortierungsannahme explizit modellieren oder
vermeiden ließe.

---

### 2.43 Ein Abholort je Paket, kein Bestands-Pooling — die gemessene Verbesserung ist eine Untergrenze

`trägt` · 2026-08-18 · **Strukturelle Grenze der Preprocessing-Zuordnung, nicht behebbar ohne
DVRP-Erweiterung.**

Die Depotzuordnung ist im Preprocessing fixiert (`DeliveryDistrictBuilder.build`), und eine
DVRP-Anfrage hat genau EINEN Ursprung (`CarrierService`/Parcel-Person-Origin-Activity). Kein
Fahrzeug kann ein Paket an einem ANDEREN Yard abholen, selbst wenn dort tatsächlich Bestand läge —
Bestands-Pooling über mehrere Depots ist architektonisch ausgeschlossen, nicht nur ungenutzt.

**Konsequenz:** die gemessene Verbesserung durch bezirksscharfe Depotzuordnung ist eine
**Untergrenze**. Echtes Bestands-Pooling (ein Fahrzeug darf am nächstgelegenen Yard abholen,
unabhängig von der Preprocessing-Zuordnung) würde mindestens so gut abschneiden, vermutlich
besser. Die Einschränkung kostet am meisten bei sieben offenen Depots (viele mögliche
Fehlzuordnungen) und nichts bei einem einzigen (dort gibt es ohnehin nur einen Yard).

---

### 2.44 Unter nächstgelegener Zuordnung ist die Sieben-Depot-Stufe faktisch eine Fünf-Depot-Stufe

`trägt` · 2026-08-18 · **Gemessen auf dem geclippten Bestand, nicht simuliert.**

Bei „alle sieben Depots offen" und Zuordnung nach kürzester Distanz tragen zwei der sieben Yards
fast nichts: `spreetal` (89 Pakete) und `elsterheide` (137 Pakete) zusammen **3,8 %** des
Gesamtvolumens — Standorte, die in der Praxis niemand als eigenen Yard betreiben würde.

**Balancierte Zuordnung würde das beheben, kostet aber +81 % Depotdistanz:** 1,92 km → 3,49 km je
Paket im Mittel — nahe am Einzeldepot-Wert von 3,82 km. Balancierte Zuordnung ist damit für die
Sieben-Depot-Stufe fast so teuer wie ein einziger zentraler Yard, bei nomineller
Sieben-Depot-Infrastruktur.

Bewusst nicht umgesetzt (Nutzerentscheidung 2026-08-17: „weglassen, aber spannend") — eine gleich
große Bezirksaufteilung ist ein kapazitiertes Transportproblem, kein `argmin`, und die
Headline-Zahl (+81 %) liegt bereits ohne Simulation vor (spec §10). Verwandt: §2.42
(Inbound-Sortierung — dieselbe Nächstgelegen-Logik trägt beide Befunde).

---

### 2.45 Keine Swap-Kapazität am Hof — bei einem offenen Depot konzentriert sich jeder Wechsel auf einen Standort

`trägt` · 2026-08-18 · **Verschärft §2.19 (dort: unbeschränkt an sieben Depots) für den
Ein-Depot-Fall.**

§2.19 hat bereits notiert, dass die Kapsel-Swap-Infrastruktur unbeschränkt modelliert ist —
unbegrenzt parallele Swap-Plätze, keine Warteschlange. Unter der bezirksscharfen Depotzuordnung
wird dieselbe Annahme an einem einzigen offenen Depot (z. B. `openDepots=hoy_sued`) schärfer:
JEDER Kapselwechsel im gesamten Untersuchungsgebiet konzentriert sich auf einen physischen
Standort. In einer Dispatch-Welle sind das überschlägig ein Dutzend gleichzeitige Wechsel — das
Modell nimmt implizit ein Dutzend Swap-Bays an einem Hof an, ohne das je zu benennen.

**Nicht beschränkt** — wird als Kennzahl je Depot ausgewiesen (Task 10: Peak gleichzeitiger Swaps
je Depot, 15-min-Bins, s. §2.19), aber nicht als Kapazitätsgrenze durchgesetzt. Eine echte
Kapazitätsgrenze würde Warteschlangen vor dem Hof erzeugen und wäre eine eigene
Modellerweiterung.

Verwandt: §2.19 (die ursprüngliche, breiter gefasste Limitation).

### 2.46 Die Segmentaufteilung, nicht das χ-Gate, verursachte die nicht zugestellten Pakete in 1c

`trägt` · Untersuchung 2026-08-27, behoben `2ff5dbb`. **Defekt, nicht Limitation.**

⚠️ **Nachtrag v2 (2026-11-24):** Die Spanne „erreichbare Umwege 111–534 s“ kommt aus dem
χ-Instrument, das Vorfilter-Schätzungen und Exaktwerte mischte (Audit SU-02). Die Hauptaussage
(Segmentgröße, nicht χ) bleibt; die Spanne ist nicht belastbar. In v2 zählt das Instrument nur die
Exaktstufe (§2.94).

`splitLoad` zerlegte gepoolte Stopps „volle Plätze zuerst" (45 → [20,20,5]). Ein Segment von
genau `PARCEL_SLOTS`=20 passt nur in ein Fahrzeug, dessen Paketdimension **vollständig** frei ist.
Gemessen an `d1c_dep7_f140_chi600`: von 52 Legs der Größe 20 ist **keines** (0 %) in ein Fahrzeug
eingestiegen, das schon ein Paket trug — gegen 33–67 % bei Größen unter 10. Diese Segmente warten
im Median **10,2 h** auf ein paketleeres Fahrzeug, und **22,4 %** laufen über das 21:00-Fenster
hinaus. Alle 335 nicht zugestellten Pakete kamen aus den größten Segmenten; unter 10 Paketen ging
kein einziges verloren.

Ausfallrate je Segmentgröße, in jedem Arm streng monoton:

| Größe | n | χ→∞ | χ=600 | χ=300 | χ=150 |
|---|---|---|---|---|---|
| 1–4 | 508 | 0 % | 0 % | 6,3 % | 13,0 % |
| 10–14 | 101 | 0 % | 0 % | 40,6 % | 75,2 % |
| 15–19 | 48 | 0 % | 4,2 % | 66,7 % | 91,7 % |
| 20 | 67 | 0 % | 22,4 % | 79,1 % | 94,0 % |

**χ war der Stressor, nicht die Ursache.** Die eigenen erreichbaren Umwege der 17 Opfer lagen bei
111–534 s, also in *jedem* Arm unter dem Gate — auch bei χ→∞, wo überhaupt nichts verfällt. Und
das Ergebnis je Segment ist **nicht monoton in χ**: `parcel_hoy_sued_256_p0` verfällt bei χ=600,
wird bei χ=300 zugestellt und verfällt bei χ=150 wieder; die Verfallsmengen sind nicht
verschachtelt. Das schließt „der Gate blockt sie" und „die Kostenfunktion deprioritisiert sie"
gleichermaßen aus — beides wäre monoton. Es ist ein Wettlauf um paketleere Fahrzeuge, den der
Gate über die Retry-Queue neu mischt.

**Behebung:** gleichmäßige Aufteilung über dieselbe Blockanzahl (`ceil(amount/SLOTS)`), also keine
zusätzlichen Requests und keine zusätzlichen Haustür-Besuche. Segmente auf der Kapazitätsgrenze
**67 → 5** von 945 (die 5 sind Stopps mit genau 20 Paketen; sie wegzubekommen würde einen
zusätzlichen Besuch kosten und wird bewusst nicht gemacht). Nicht ganz kostenlos: das Auffüllen
kleiner Restblöcke erhöht die Haustür-Standzeit, weil `segmentDwellSeconds` bei 8 Paketen sättigt
— gemessen **+4,0 Fahrzeugstunden** auf der dep7-Nachfrage gegen 1.066 Fahrzeugstunden Idle. Die
Depot-Beladung bleibt unverändert.

⚠️ **Konsequenz für die Zahlen:** die Aufteilung ändert die Nachfrage-Population, also sind
1c-Läufe über `2ff5dbb` hinweg nicht vergleichbar. Das gemessene χ-Raster (χ = 150/300/450/600/900
bei f140) und der Iso-Service-Punkt f140 liegen auf der **alten** Aufteilung und überzeichnen die
Ausfälle. Nachgemessen werden gezielt f140 und χ=600 (User-Entscheidung 2026-08-27); die alte
Kurve bleibt als Diagnosebasis erhalten und ist als „alte Aufteilung" zu etikettieren.

**Was das Instrument nicht konnte:** die Rejections-Datei enthält **null** Paketzeilen — ein nicht
eingefügtes Paket kehrt in die Retry-Queue zurück und fällt ohne Event hinter seinem Fenster
heraus (§2.31). Die Ursache war nur durch Verfolgen derselben Segment-IDs über alle vier Arme
auffindbar, nicht aus einem einzelnen Lauf.

**Nachmessung auf der gleichmäßigen Aufteilung** (2026-08-28/29, Arme
`d1c_dep7_f140[_chi900|_chi600]_evensplit`, alle drei mit identischer Population, Hash
`DA17247C…`):

| χ=600 | alt | gleichmäßig |
|---|---|---|
| nicht zugestellte Pakete | 395 | **268** (−32 %) |
| Zustellquote | 0,9323 | **0,9532** |
| Pakete per DRT | 5.551 | 5.678 |
| Pax-Fahrten | 9.217 | 8.928 |
| Fahrzeug-km | 51.894 | 50.642 |

Die Paketzahlen stehen auf der KPI-Basis, gegengerechnet mit der Teile-summieren-sich-zum-Ganzen-
Probe: 6.052 = zugestellt + zu Fuß + Hoftor + nicht zugestellt geht in **beiden** Armen exakt auf
(5.551+91+15+395 und 5.678+91+15+268). ⚠️ Eine frühere Fassung dieser Zeile nannte 335 → 196 und
−41 % — diese Zahlen kamen aus einem eigenen Segment-Skript und lagen auf einer anderen Basis als
die daneben zitierte Quote, mit der sie sich nicht verrechnen ließen. Zurückgezogen.

Der Mechanismus trägt: die Ausfälle bleiben streng auf die größten Segmente konzentriert, und von
den fünf verbliebenen 20er-Segmenten kam **jedes** durch.

**Auf der KPI-Basis nachgerechnet 2026-11-17** (zitierbar). Quelle je Arm:
`<run>.shareduse_detour_min.csv` (945 Segmente, 5.946 Pakete, Spalte `outcome`), gegen
`shareduse_channel_stats.csv` und `kpis_long.csv` verprobt. „Nicht zugestellt“ = verfallen **plus**
verspätet zugestellt, wie `parcels_undelivered`; nur so ergibt die Summe 395 bzw. 268.

| Größe | alt: Segmente | verfallen / verspätet | Pakete nicht zugestellt | gleichmäßig: Segmente | verfallen / verspätet | Pakete nicht zugestellt |
|---|---|---|---|---|---|---|
| 1–9 | 729 | 0 / 0 | 0 von 2.628 (0 %) | 692 | 0 / 0 | 0 von 2.463 (0 %) |
| 10–14 | 101 | 0 / 0 | 0 von 1.187 (0 %) | 154 | 4 / 3 | 92 von 1.838 (5,0 %) |
| 15–19 | 48 | 2 / 0 | 35 von 791 (4,4 %) | 94 | 9 / 2 | 176 von 1.545 (11,4 %) |
| 20 | 67 | 15 / 3 | 360 von 1.340 (26,9 %) | 5 | 0 / 0 | 0 von 100 (0 %) |
| **Σ** | **945** | **17 / 3** | **395** | **945** | **13 / 5** | **268** |

**Was die alte Tabelle falsch hatte:** Segmentzahlen und verfallene Segmente stimmen exakt. Es
fehlten die verspätet zugestellten Segmente (alt 3 Segmente / 60 Pakete, gleichmäßig 5 / 72). Genau
daher kamen die zurückgezogenen 335 → 196: Das waren nur die verfallenen Pakete. Die Verteilungsaussage
trägt unverändert: Unter 10 Paketen fällt in beiden Armen nichts aus, die Ausfälle sitzen in den
größten besetzten Klassen, die 20er-Spalte ist geleert. Auf Segmentebene (verfallen + verspätet)
steigen die Raten der Zielbuckets von 0 auf 4,5 % (10–14) und von 4,2 auf 11,7 % (15–19).
Rechnung: Session-Scratchpad `s246\`, Daten der beiden χ=600-Läufe vom Sim.

⚠️ **Die Mengenvorhersage lag daneben, und das präzisiert den Mechanismus.** Erwartet waren 5,1
verfallene Segmente (alte Bucket-Raten auf die neue Verteilung angewandt), gemessen wurden 13. Der
Fehler steckt in der Annahme, die Ausfallrate sei eine Eigenschaft der Segmentgröße. Ist sie
nicht: die 62 Segmente, die von Größe 20 nach unten gewandert sind, haben die Rate **in ihren
Zielbuckets angehoben** — 15–19 von 4,2 auf 9,6 %, 10–14 von 0 auf 2,6 %. Die knappe Ressource ist
**paketfreie Fahrzeugkapazität insgesamt**, nicht die 20-Platz-Kante. Umverteilen verschiebt den
Wettlauf, es beendet ihn nicht — das Paketvolumen, das große zusammenhängende Kapazität braucht,
ist unverändert. Folge für die zurückgestellte Cap-Frage: eine niedrigere Obergrenze hilft weiter,
mit abnehmendem Ertrag und steigender Standzeit.

Auf der **Pax-Achse** ist über die sechs Zellen (alt/gleichmäßig × χ→∞/900/600) keine Ordnung
erkennbar: 9.036 / 9.266 / 9.286 / 9.164 / 9.217 / 8.928. Die gleichmäßige Aufteilung — eine
Intervention im Umfang von ~1 % des Idle-Pools — bewegt bei χ→∞ um +230 und bei χ=900 um −122,
mit Vorzeichenwechsel. Das ist chaotische Empfindlichkeit, kein Effekt, und der Anlass für den
Seed-Fächer (§2.52).

Verwandt: §2.31 (χ-Zähler saturieren; die Detour-Minima als Instrument), §3.11 (die drei in dieser
Untersuchung zurückgezogenen Aussagen), §2.52 (der Fächer, der die Pax-Achse vermisst).

---

### 2.47 150 MATSim-Iterationen sind nicht konvergiert — 250 ist der Standard

`trägt` · gemessen 2026-08-25/27, Nutzerentscheidung 2026-08-27 („250 iters ist gesetzter
Goldstandard"). **Betrifft jede Pax-Fahrtenzahl im Dokument, die aus einem 150er-Lauf stammt.**

**Warum überhaupt ein Fenster.** `fractionOfIterationsToDisableInnovation = 0.9` schaltet die
Planinnovation bei Iteration 135 von 150 bzw. 225 von 250 ab — aus dem `output_config_reduced.xml`
der Läufe gelesen, nicht angenommen. Jede Reihe hat dort eine Stufe. Ein Plateaufenster muss
deshalb *nach* der Abschaltung beginnen; verwendete Kennzahl ist der Mittelwert über 226–249, der
Endwert der Einzeliteration nur Nebenangabe.

**Die Messung.** Der einzige unkontaminierte 150↔250-Vergleich ist 1d `f130`: identischer JAR,
identische Konfiguration, einziger Unterschied `maxIter`.

| Lauf | Fenster | Plateau | sd | Endwert | Reststeigung |
|---|---|---|---|---|---|
| 1d `f130` @150 | 136–149 | 9.192 | 43,5 | 9.137 | −10,09 |
| 1d `f130` @250 | 226–249 | **8.973** | 30,8 | 8.946 | −3,43 |

Das Plateau fällt um **219 Fahrten (−2,4 %)**. Der einzige gemessene Seed-Abstand auf diesem Kanal
beträgt 48 Fahrten (`d1d_nopart` 9.590 gegen `d1d_nopart_s2` 9.638, Plateau) — die Differenz ist
das 4,6-fache davon und damit kein Rauschen.

**Konvergenznachweis.** Im 250er-Fenster in Achterblöcken zerfällt die Steigung gegen null:
−2,38 / −1,96 / −0,38. Bei 150 tut sie das nicht, dort steht −10,09 über das ganze Fenster. Die
beiden Kalibrierläufe sind ebenfalls eingeschwungen, aber nicht gleich sauber: `f135_it250`
−7,93 / +0,89 / +0,26 (die letzten zwei Drittel flach), `basew21_it250` −6,08 / −6,25 / +1,01 —
dort trägt das erste Drittel die Reststeigung von −2,49, das Plateau 9.183 ist deshalb eine
leichte **Obergrenze**.

**Was hier NICHT belegt ist.** Das Baseline-Paar `basew21` @150 → @250 bewegt sich um **+156** in
die *Gegenrichtung* — zwischen den beiden liegt aber ein Codewechsel (§2.48), das Paar vermischt
Iterationszahl und Code und ist für diese Frage unbrauchbar. Das **Vorzeichen** des
Iterationseffekts ist damit an genau *einem* Punkt gemessen. Dass 150er-Zahlen verzerrt sind,
steht; in welche Richtung, ist nur für 1d belegt. Ob 250 auch für 1c genügt, ist nicht gemessen.

**Preis.** Je 250er-Lauf auf dem Dev-PC ohne konkurrierende Läufe gemessen: 9,0 h (`f135_it250`)
bis 19,0 h (`f130_it250`, davon 3,5 h Einmal-Stall). Die Streuung ist ungeklärt — die Kettenlogs
zeigen keine Überlappung — und macht ETA-Angaben für Ketten entsprechend unsicher.

---

### 2.48 Die 150er-Baseline `basew21` ist nicht gegen Läufe nach `158cc8c` vergleichbar

`trägt` · entdeckt 2026-08-27 durch eine geplante Regressionsprobe. **Zurückgezogen wird ein
Bezugswert, kein Befund:** REGRET_INSERTION selbst steht seit §2.34 und ist unstrittig — neu ist,
dass der Wechsel die *alte Baseline als Vergleichsanker* entwertet.

**Die Probe.** Weil die Innovation bei 0,9·maxIter abschaltet (§2.47), müssen die Iterationen
0–134 eines 250er-Laufs **bit-identisch** zu denen des 150er-Laufs sein, solange Code und Inputs
gleich sind. Die Probe kostet nichts und lief als Beifang der Konvergenzmessung mit.

**Sie schlug fehl — 0 von 135 Iterationen stimmen überein**, schon it. 0 mit 905 gegen 900
Fahrten. Die Inputs sind es nicht: DRT-Flotte (10.466 B) und Population (79.377.199 B, 41.874
Personen) sind per SHA256 bitgleich. In den Fenstern mit aktiver Innovation liegt der Abstand weit
außerhalb des Rauschens:

| Fenster | alt (@150) | neu (@250) | Δ |
|---|---|---|---|
| it. 0–49 | 7.405 (sd 1641) | 7.592 (sd 1641) | +187 |
| it. 50–99 | 9.159 (sd 180) | 9.537 (sd 234) | +379 |
| it. 100–134 | 9.474 (sd 82) | 9.774 (sd 64) | **+300 ≈ 4σ** |

**Ursache:** `158cc8c` (2026-08-11) stellte die jsprit-Konstruktionsheuristik auf REGRET_INSERTION
um (§2.34). Die Baseline-Fracht fällt dadurch von **52 auf 41** Touren und Fahrzeuge
(52 × 0,79 = 41,08) und von 3.724,7 auf 2.701,5 Fahrzeug-km — elf Lieferwagen weniger im Netz, die
den Pax-Verkehr entsprechend weniger behindern.

**Folge.** `basew21` @150 (Plateau 9.027 / Endwert 8.973) ist als **armübergreifender Bezugswert
zurückgezogen**. Ersetzt durch `basew21_it250` (Plateau **9.183** / Endwert 9.143), gefahren auf
demselben JAR wie sämtliche 1d-Arme der Depotstufe.

**Was dadurch NICHT falsch wird.** §2.32 und die θ-Kurve in §1.2 sind intern konsistent — ihre
Läufe stammen sämtlich von vor dem 2026-08-11 und vergleichen Gleiches mit Gleichem, ihre
*relativen* Aussagen tragen weiter. Nicht übertragbar sind die **absoluten** Bezugszahlen: jede
Δ-Angabe gegen „basew21 = 8.973" gilt nur innerhalb jener Kohorte und darf nicht neben
Nach-REGRET-Zahlen in dieselbe Tabelle.

**Eine dabei widerlegte Hypothese.** Als Ursache war zunächst `27f18b3` (Bezirkscarrier /
Missed-Delivery-Overlay) vermutet, gestützt auf alte 387 gegen 1d-seitige 415 verfehlte Pakete.
Der fertige Lauf zeigt in *beiden* Baselines `parcels_missed` 387, `parcels_handled` 5.665 und
`delivery_rate_net_overlay` 0,936054 — identisch. Das Overlay war unverändert; die Hypothese ist
erledigt.

**Reproduktion.** `drt_customer_stats_drt.csv` beider Läufe iterationsweise gegenüberstellen;
Inputgleichheit über SHA256 der `*_drt_fleet.xml.gz` und `*_drt_population.xml.gz` aus den in
`*_prepare.log` protokollierten Pfaden.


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



### 2.50 Der Walk-Fallback in 1c — 91 Pakete kommen ohne Fahrzeug an, und nichts protokolliert das

`trägt` · Messung 2026-08-28 am Arm `d1c_dep7_f140_evensplit`. **Modell-Artefakt, 1c-only.**

⚠️ **Nachtrag v2 (2026-11-24):** Die Ursache ist geklärt (Audit SU-04): Bei `serviceAreaBased`
ignoriert der Router die Generator-Links; 41 Pakete haben die Tür > 1.000 m vom nächsten
Halte-Knoten, bei 50 fallen Zugang und Abgang auf denselben Knoten (Summe 91). In v2 behoben
(§2.89): L2 0 gelaufene Pakete, 956/956 Segmente an der Tür.

Zwischen der Baseline-Nachfrage (6.052) und den DRT-getragenen Paketen (5.946) liegen 106. Sie
zerfallen in zwei Kanäle, beide unabhängig belegt (Summe geht exakt auf: 5.946 + 91 + 15 + 0):

| Kanal | Pakete | Was passiert |
|---|---|---|
| DRT | 5.946 | regulär, per Fahrzeug |
| **Walk-Fallback** | **91** | Router lehnt bei der Routensuche ab, MATSim setzt ein Walk-Leg, Paket kommt an |
| **Hoftor-Verwurf** | **15** | 2 gepoolte Stopps schnappen auf ihren eigenen Depot-Link ⇒ Start == Ziel ⇒ keine gültige DVRP-Anfrage, im Preprocessing übersprungen |

Der Walk-Kanal ist **flotten- und χ-invariant**: über den ganzen Flottenfächer (f120–f140) und das
ganze χ-Raster (150–∞) stehen konstant 91 Pakete in 10 Personen. Er entsteht am Ort, nicht am
Paket — `parcel_hoy_sued_299_p0/_p1/_p2` sind drei Teile desselben Stopps und laufen alle drei.

**Größenordnung, parcel-gewichtet:** 42 der 91 laufen 97 m (Depotkante → Tür, belanglos), 41 laufen
**2,3–6,7 km**, der Extremfall 9 Pakete über 6.747 m in 1,78 h; zusammen 192 Paket-km zu Fuß.

**Was es NICHT ist:** eine Kostenverzerrung. Als Fahrten hätten die langen Fälle rund 40
Fahrzeug-km gekostet, gegen 51.989 km Flottenleistung — ~0,1 %, in Kosten und Emissionen nicht
messbar. Eine frühere Formulierung in diese Richtung ist zurückgezogen.

**Was es ist:** (a) ein Plausibilitätsproblem — ein Zusteller, der 9 Pakete 6,7 km weit trägt, ist
kein Lieferkonzept, sondern ein Routing-Fallback, und 1,5 % der 1c-Zustellungen laufen darüber;
(b) ein Sichtbarkeitsproblem — **es wird keine Ablehnung geloggt** (`output_drt_rejections` enthält
null Paketzeilen), die Pakete zählen als zugestellt, und ohne die gezielte Gegenprobe auf
`output_trips` taucht der Kanal in keiner Kennzahl auf.

**Konvention:** beide Kanäle zählen als zugestellt, die Quote steht auf der Nachfragebasis 6.052
(gleiche Konvention wie die Baseline, §2.21). Die Lücke zu 1,0 sind genau die 15 Hoftor-Pakete —
ein 1c-only-Artefakt, keine Zustellschwäche: die Baseline routet Pakete als jsprit-`CarrierService`
und kennt die `from == to`-Schranke nicht.

**Nachtrag 2026-09-29 — ausgewiesen, nicht behoben.** Die KPI-Schicht führt beide Kanäle seit
2026-08-26 (`parcels_walked`, gegen `output_trips` bestätigt; `parcels_dropped_at_depot_link`).
Jetzt zeigt das 1c-Board sie auch: „Pakete zugestellt“ steht auf demselben Zähler wie die Quote
(vorher 5.946 neben 99,75 % = 6.037/6.052), dazu eine Paket-Bilanz Nachfrage = DRT + zu Fuß +
Hoftor + nicht zugestellt mit Warnung, wenn sie nicht aufgeht. `SharedUseKpiHandler` loggt den
Kanal als WARN mit bis zu fünf Personen-IDs. Die Ursache im Router bleibt offen (BACKLOG).

Verwandt: §2.46 (die Segmentaufteilung als eigentliche Ausfallursache), §2.31 (warum ein nicht
eingefügtes Paket ohne Event verschwindet).

---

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

### 2.52 Seed-Fächer 1c: warum die Flotte NICHT vor der Streuung rekalibriert wird

`trägt` · Entscheidung 2026-09-01, abgeschlossen 2026-09-02. **Ergebnis: f140 bleibt.**

**Anlass.** Bei f140/χ=600/gleichmäßig fehlten im Anker 148 Fahrten auf das Iso-Service-Ziel
9.076, und 4,4 % der Pakete blieben liegen. Die naheliegende Reaktion — Flotte hochkalibrieren — wäre auf n=1
nicht begründbar: die gleichmäßige Aufteilung hat die Pax-Zahl um **+230** bewegt, obwohl sie nur
~1 % des Idle-Pools berührt (§2.46). Das Defizit ist kleiner als der Ausschlag einer
Fast-Null-Intervention.

**Aufbau.** Vier Replikate 1338–1341 auf den Anker 1337 (dessen `matsim_seed` in
`run_metadata.json` verifiziert) ⇒ n=5 am Betriebspunkt f140/χ=600/gleichmäßig.

**Entscheidungsregel, vorab festgelegt** (steht im Kopf des Chain-Skripts, damit sie nicht
nachträglich an die Zahlen angepasst wird):

- 9.076 **innerhalb** der Spannweite der fünf Replikate ⇒ f140 bleibt, keine Rekalibrierung.
- 9.076 **außerhalb** ⇒ *ein* Flottenschritt aus der bestehenden Iso-Service-Kurve, und dieser
  neue Punkt braucht seinerseits ≥ 3 Seeds.

Die Zustellquote ist dabei **kein zweites Ziel**: Iso-Service pinnt die Flotte, die Quote fällt als
Ergebnis an. Der Rest ist der gemessene Preis der 10-Minuten-Schranke, kein Defekt.

**Ergebnis** (5 Replikate, jeder Seed gegen das `matsim_seed` im eigenen `run_metadata.json`
geprüft, alle fünf mit identischem Populations-Hash):

| Seed | Pax-Fahrten | Zustellquote | nicht zugestellt | Fahrzeug-km |
|---|---|---|---|---|
| 1337 (Anker) | 8.928 | 0,9532 | 268 | 50.642 |
| 1338 | 9.243 | 0,9374 | 364 | 52.278 |
| 1339 | 9.176 | 0,9549 | 258 | 51.359 |
| 1340 | 9.135 | 0,9369 | 367 | 51.492 |
| 1341 | 9.245 | 0,9316 | 399 | 52.207 |
| **Mittel** | **9.145** | **0,9428** | **331** | **51.596** |
| sd | 130 | 0,0106 | 64 | 674 |

**Die Regel greift auf „keine Rekalibrierung“.** Das Ziel 9.076 liegt innerhalb der Spannweite
8.928–9.245 und nur 0,53 sd unter dem Mittel; das Mittel liegt mit **+69 Fahrten (+0,8 %)**
sogar *über* dem Ziel. Der Anker, auf dem das vermeintliche Defizit beruhte, war mit −1,67 sd die
**tiefste** der fünf Ziehungen — „148 Fahrten fehlen“ hat den unteren Rand der Verteilung für das
Niveau gelesen. Genau das war der Grund, den Fächer der Rekalibrierung vorzuziehen.

⚠️ **Die Frachtseite ist die rauhe, nicht die Pax-Seite** — das kehrt die Erwartung um, mit der
der Fächer begründet wurde. Variationskoeffizienten: Pax-Fahrten 1,4 %, Fahrzeug-km 1,3 %,
Zustellquote 1,1 % — aber **nicht zugestellte Pakete 19,3 %** (258–399 bei n=5). Die *Zahl* der
Ausfälle ist die volatile Größe, nicht die Quote, weil sie ein kleiner Rest auf einer großen Basis
ist. Konsequenz: eine Aussage der Form „χ=600 kostet N Pakete“ ist aus einem Einzellauf **nicht**
belastbar (± ein Fünftel), eine Aussage über die Quote schon. Und wegen Limitation 1 ist auch
diese 19,3 % noch eine Untergrenze.

⚠️ **Limitation 1 — die Frachtstreuung ist eine Untergrenze.** Der Fächer variiert nur
`config.global().setRandomSeed`. Die Paketpopulation wird mit hart verdrahtetem `4711` erzeugt
(`LausitzDrtPreprocessor:232`), und dieser Random steuert ausschließlich den Jitter der
Anmeldezeiten (`ParcelAgentGenerator:184`). Nachfrage, Sub-Loads und Anmeldezeiten sind über alle
Seeds identisch — belegt dadurch, dass jeder Arm denselben Populations-Hash `DA17247C…` erzeugen
muss und sonst vor der Simulation abbricht. Für die Pax-Achse ist das gewollt; für die Frachtseite
heißt es, dass eine Zufallsquelle festgehalten ist.

⚠️ **Limitation 2 — 150 Iterationen, entgegen §2.47.** Der Fächer läuft mit `maxIter=150`, wie der
Anker und die gesamte 1c-Kampagne; seit 2026-08-27 gilt aber 250 als Goldstandard. **Für 1c ist der
Iterationseffekt nie gemessen worden** — die −219 stammen aus 1d, und §2.47 hält selbst fest, dass
das Vorzeichen an genau einem Punkt bestimmt ist. Die Frage ist bewusst vertagt
(Nutzerentscheidung 2026-09-01). Konsequenz: Streuung und Kalibrierpunkt stehen auf einer Basis,
die nicht die publizierte sein wird, solange kein 1c-Lauf mit 250 Iterationen existiert.

Verwandt: §2.46 (warum die Pax-Achse rauh ist), §2.47 (der Iterationsstandard), §2.51 (warum der
erste Anlauf des Fächers verloren ging).

### 2.53 Die Region hat keine Pendler-Doppelspitze — die Off-Peak-Prämisse der Modular-Literatur trägt hier nicht

`trägt` · gemessen 2026-09-01, ausgelöst von der Frage, ob das flache Nachfrageprofil des
Bediengebiets ein Flotten- oder ein Zuschnittsartefakt ist. Beides ist ausgeschlossen.

**Drei Profile aus `lausitz-100pct.plans.xml.gz`, nach Wohnort geschnitten** (Index = % des
Tagesmaximums, alle Modi, Abfahrtsstunde):

| Std | Deutschland (1.195.422 P.) | Ring 25 km (290.982 P.) | Bediengebiet (41.848 P.) |
|---|---|---|---|
| 07 | **100** | 90 | 86 |
| 10 | **66** | 70 | 79 |
| 15 | 92 | **100** | **100** |
| 19 | 49 | 52 | 54 |
| 20 | 38 | 40 | 46 |

Deutschland hat die klassische Doppelspitze mit Maximum um 07:00 und Mittagstal bei 66 %. Ring
und Bediengebiet haben ihr Maximum um 15:00 und **kein Tal**. Auf 07:00 normiert ist der
Gradient monoton — 15:00-Index 92 / 111 / 116 —, das Bediengebiet ist also das Extrem einer
regionalen Eigenschaft, nicht ein Sonderfall für sich.

**Der Zuschnitt ist intakt.** 41.848 Personen wohnen im Bediengebiet, der Lauf hat 41.874.
Es wurde niemand weggeschnitten; die Flachheit ist nicht durch fehlende Auspendler erzeugt.

**Es liegt nicht an fehlenden Arbeitsplätzen.** 72 % der Arbeits-/Bildungsaktivitäten der
Bewohner liegen **im** Bediengebiet (18.190 gegen 7.062 außerhalb), dazu 11.149 von
Einpendlern — das Gebiet ist netto Arbeitsort. Die Pendlerspitze existiert auch: Arbeits- und
Bildungswege haben ihr Maximum um 06:00–07:00 und stellen dort 59 % bzw. 58 % aller Fahrten.

**Es liegt auch nicht an Schichtarbeit oder an der Wegezweckmischung.** Der Anteil von
Arbeit+Bildung an allen Wegen ist 19,7 % (Gebiet) / 23,0 % (Ring) / 22,6 % (Rest DE), und die
*zeitliche Verteilung der Arbeitswege ist praktisch identisch* — 07:00 trägt 19,0 / 20,1 /
20,4 % der jeweiligen Arbeitswege. Die Morgenspitzen-Komponente ist überall dieselbe.

**Was übrig bleibt: die Pendlerspitze wird überstimmt, nicht vermisst.** Die Bewohner machen
2,62 Wege/Person gegen 2,35–2,37 im Ring und im Rest DE, und der Überschuss ist diskretionär
(1,41 „other"-Wege/Person gegen 1,18). Diese Wege haben ihr Maximum um 14–15 Uhr. Dazu passt
die Altersstruktur — 41,5 % über 60, **19,8 % über 75** gegen ~15 % im Ring und im Rest DE —,
aber die Kausalität ist nicht belegt, und für die Flachheit des demografisch unauffälligen
Rings erklärt sie nichts. Der Restmechanismus ist offen.

**Konsequenz für 1d.** Die Erzählung „Frachttouren in die Off-Peak-Zeiten legen" setzt eine
Doppelspitze voraus, die hier nachweislich fehlt. Innerhalb des Zustellfensters ist
08:00–09:00 mit Index 74 zwar die *günstigste* Tagesstunde (Belegung 86–95 von 120 gegen
97–107 in 12–17 h) — der Dispatcher setzt die Fracht also nicht falsch. Aber der Frachtblock
braucht dort 34–36 Fahrzeuge gleichzeitig, und das Loch ist 25–34 groß: **kein Tagesloch ist
groß genug.** Deshalb war der Gleichzeitigkeits-Cap ein Nullergebnis — er verschiebt aus einem
zu kleinen Loch in ein noch kleineres. Ausreichend große Löcher gibt es erst nach 19:00
(frei 21–35 bis 20:00, danach 46–63; Nachfrageindex 54 / 46 / 39). Das ist eine
Scope-Limitation der Fallstudie und gehört so ins Paper, nicht als Mangel: eine schrumpfende,
alternde Region ohne Pendlerspitze ist genau das Umfeld, für das integrierte Bedienung
vorgeschlagen wird.

**Messvorbehalt.** Der Parser zählt nur Aktivitäten mit `end_time`, nicht die mit `max_dur` —
109.447 statt ~144.000 Wegen der Bewohner, also ~24 % fehlen. Die fehlenden dürften
mittags/nachmittags liegen (kurze Erledigungen), der Fehler zeichnet den Morgenpeak also eher
zu stark. Für die Aussage „keine Doppelspitze" ist er konservativ. Alle drei Gruppen sind
gleich behandelt.

Verwandt: §2.26 (warum integrierte Arme keine Pro-Einheit-Kosten tragen), §2.47 (Iterationsstandard).

---

### 2.54 Die 9.000 DRT-Fahrten/Tag sind nicht der weggefallene Linien-ÖV

`trägt` (Kernaussage) · gemessen 2026-09-01, ausgelöst von der Frage, ob die DRT-Nachfrage im
Bediengebiet ein Artefakt der ÖV-Abschaltung ist. Sie ist es nicht.

**Die Größenordnung.** Das Clip hat 41.937 Personen, davon 33.224 mit Wegen, 144.393 Wege/Tag
(3,44 je Einwohner). Darauf: 7.992 DRT-Wege bei Flotte 80 (5,53 %), 9.036 bei Flotte 140.
Die Rejection-Rate ist 1 % (f80) bzw. 0 % (f120) — die Zahl ist **kein Kapazitätsartefakt**,
sondern das Nachfrage-Gleichgewicht.

**Die Schiene zurückzuschalten ändert nichts.** `RailScheduleFilter` wirft Bus und Tram raus und
behält die Schiene; beide Varianten sind bei identischer Flotte gelaufen:

| Lauf (it150) | drt | pt |
|---|---|---|
| `fleet80_depot` (DRT-only) | 5,62 % | 0,78 % |
| `fleet80_depot_railpt` (Schiene an) | 5,68 % | 0,81 % |

**+0,06 pp.** Der Schienenanteil der ÖV-Abschaltung trägt die Nachfrage nicht.

**Auch der Bus trägt sie nicht.** Jeder DRT-Weg des f80-Laufs, zurückverfolgt auf seinen Modus in
den geclippten Eingangsplänen (Schlüssel `person` + `trip_number`):

| Herkunft der 7.992 DRT-Wege | car | bike | ride | **pt** | walk |
|---|---|---|---|---|---|
| | 35,5 % | 29,5 % | 22,6 % | **10,6 %** | 1,8 % |

Nur **849 Fahrten** waren im Input `pt`. Umgekehrt landen von den 12.258 zuordenbaren Ex-`pt`-Wegen
43,4 % auf `walk`, 25,6 % auf `ride`, 13,7 % auf `car` und nur 6,9 % auf `drt`. Selbst eine
vollständige Rückkehr des Busnetzes könnte höchstens ~10 % der DRT-Nachfrage erklären.

**Kein Fernwege-Effekt.** DRT-Wege haben Median 4,58 km, p90 7,72 km, Maximum 16,96 km (gegen
car-Median 4,23 km bei Maximum 439 km). Das DRT frisst keine Wege, für die es nicht gedacht ist.

⚠️ **Messvorbehalt — die Herkunftszerlegung ist kompositorisch, nicht kausal.** Die Eingangspläne
sind `plans-initial` (`score="0.0"`, ein Plan je Person), also kein konvergiertes Basis-Gleichgewicht.
Der Lauf driftet auch fern vom DRT: der Radanteil fällt von 19,2 % (Input) auf 6,9 %. „29,5 % der
DRT-Fahrten kamen vom Rad" heißt daher **nicht**, dass das DRT sie geholt hat. Die entscheidende
Zelle — derselbe Clip, Bus und Schiene an, kein DRT — ist nicht gefahren (→ BACKLOG). Der
Schienenvergleich oben ist davon nicht betroffen: dort stehen zwei echte Läufe gegeneinander.

**Konsequenz fürs Paper.** Der Sprinti-Vergleich (Region Hannover) ist der falsche Maßstab: Sprinti
ist eine *Ergänzung* zu einem intakten Bus- und Bahnnetz, unser DRT ist dessen *Ersatz*. Pro Kopf
0,19–0,22 gegen ~0,009 Fahrten/Einwohner/Tag ist deshalb kein Plausibilitätsdefekt, sondern der
Designunterschied. Die ehrliche Referenzgröße ist die Fahrgastleistung des ersetzten Busnetzes.
Die verbleibende offene Frage ist nicht der ÖV, sondern der vom ÖV **kopierte DRT-ASC** (→ BACKLOG).

**Reproduktion.** `hagrid-matsim-output/DRT_BASELINE_13052025_fleet80_depot{,_railpt}_iter150_jsprit100/`
(`*.modestats.csv`, `*.drt_customer_stats_drt.csv`, `*.output_trips.csv.gz`) gegen
`hagrid-output/DRT_BASELINE_13052025_fleet80_depot/*_drt_population.xml.gz`.

Verwandt: §2.53 (das flache Nachfrageprofil derselben Bevölkerung), §2.47 (Iterationsstandard).

---

### 2.55 Der Strom-Emissionsfaktor steht auf einer anderen Systemgrenze als der Diesel — zugunsten BEV

`trägt` · gemessen 2026-09-03. **Defekt, nicht Limitation.** Betrifft jede BEV-Zahl im Dokument.

Die Systemgrenze ist Well-to-Wheel für **beide** Antriebe (§1.4). Diesel trägt 74,22 g CO₂/MJ TTW
plus 18,9 g CO₂e/MJ Vorkette (JEC WTW v5, B7), gemessen über alle Arme **94,30 g CO₂e/MJ**
(die Differenz zu 93,12 sind CH₄ und N₂O über GWP100).

`grid_co2e_g_per_mj` = 105,6 entspricht 380 g/kWh, also dem **UBA-Strommix 2023** (379 g/kWh;
2024: 353, 2025 vorläufig: 344). Das ist die **direkte** Kennzahl: Verbrennung im Kraftwerk, ohne
Brennstoffvorkette, ohne Methanschlupf, ohne Netzverluste.

Beim Strom ist die Kraftwerksverbrennung aber **nicht** das Gegenstück zum Diesel-TTW — im
Fahrzeug verbrennt nichts, die Kraftwerksemission gehört auf die WTT-Seite. Es steht damit eine
*unvollständige* Strom-WTT gegen eine *vollständige* Diesel-WTW. Die Asymmetrie begünstigt das
**BEV**, nicht den Diesel.

**Korrekter Wert, gefunden 2026-09-03** — UBA Climate Change **16/2026**, Icha & Lauf,
„Entwicklung der spezifischen Treibhausgas-Emissionen des deutschen Strommix in den Jahren
1990–2025", Umweltbundesamt Dessau-Roßlau, März 2026, DOI 10.60810/openumwelt-8399,
**Tabelle 3** (Datenstand Februar 2026):

| Indikator, g/kWh | 2022 | 2023 | 2024* | 2025** |
|---|---:|---:|---:|---:|
| direkter CO₂-Faktor | 433 | **379** | 353 | 344 |
| direkte THG ohne Vorketten | 441 | 387 | 361 | 352 |
| **THG mit Vorketten** | 503 | **442** | 414 | **406** |
| davon Vorketten | 62 | 56 | 53 | 54 |

\* vorläufig · \*\* geschätzt. Unsere 105,6 g/MJ = 380 g/kWh sind die Zeile *direkter CO₂-Faktor
2023* (379). Der grenzrichtige Wert derselben Quelle für dasselbe Jahr ist **442** — das Modell
liegt **16,3 % zu niedrig**.

Zwei Präzisierungen aus dem Methodenteil des Reports (§2.7–2.9 dort):

- Die Faktoren beziehen sich auf **Stromverbrauch**, und `inländischer Stromverbrauch =
  Bruttostromerzeugung − Kraftwerkseigenverbrauch − Leitungsverluste − Pumparbeit −
  Stromhandelssaldo`. **Netzverluste sind bereits enthalten**; ergänzt werden muss nur der
  fahrzeugseitige Ladeverlust.
- Die Zeile „THG mit Vorketten" enthält CH₄ und N₂O über GWP100 — dieselbe Bilanzierung wie
  unsere Dieselseite.

**Wirkung** (2025 mit Vorkette = 112,78 g/MJ, plus Ladeverluste × 1/0,93):

| Arm | BEV vorher (105,6, ohne Aux) | BEV jetzt | gg. Diesel vorher → jetzt |
|---|---:|---:|---|
| Baseline `basew21_it250` | 4.983,5 kg | **6.581,4 kg** | −65,2 % → **−54,1 %** |
| 1d `dep7_f135_it250` | 4.806,6 kg | **6.347,8 kg** | −65,2 % → **−54,0 %** |
| 1c `f140_c900_i250`, 5 Seeds | 4.897,3 kg (Projektion) | **6.579,2 kg** [6.494,9–6.659,2] | −65,1 % → **−54,0 %** |

„BEV jetzt" enthält drei Korrekturen gemeinsam: Grenzzuschnitt (+6,8 % auf den Faktor),
Ladeverluste (× 1/0,93) und Nebenverbraucher (× 1,15, §2.63). Die 1c-Zeile ist seit
2026-09-08 **gemessen** (fünf Seeds, iter250, evensplit — vorher eine Projektion aus dem
iter150-Raster).

Jahrgang und Grenze wirken gegenläufig und heben sich **nicht** auf: die Aktualisierung
2023 → 2025 zieht um −8,1 % nach unten, die Vorkette drückt um +17,7 % nach oben, netto +6,8 %
auf den Faktor und mit den Ladeverlusten +14,8 % auf das Ergebnis. Nur den Jahrgang zu
aktualisieren hätte die Zahl **verbessert** und den Defekt stehengelassen.

**Zerlegung des BEV-Vorteils** (1d, korrigiert):

```
Effizienz Antrieb    2,795 x   (146.290 MJ Diesel gegen 52.344 MJ Strom,
                                letzteres inkl. Nebenverbraucher)
Intensitaet je MJ    0,836 x   (94,30 Diesel-WTW gegen 112,78 Netz)
Ladeverluste         0,930 x
                     2,173 x   =  -54,0 %
```

Der Strom ist je MJ **20 % schmutziger als Diesel-WTW**. Der gesamte BEV-Vorteil kommt aus dem
Antriebsstrang; Intensität und Ladeverluste zusammen fressen ein Fünftel davon wieder auf. Das
ist der Grund, warum die Netzintensität nicht weggelassen werden darf: sie ist der einzige Term,
in dem das Vorzeichen der Intensitätskomponente wechseln kann.

**Ladeverluste: 7 %** (Entscheidung User 2026-09-03). ADAC misst an der 11-kW-Wallbox über fünf
Modelle 5,1–7,0 % (Mercedes CLA 350 EQ 6,9 · Renault R5 E-Tech 5,1 · Tesla Model Y 6,1 · Volvo
EX30 7,0 · VW ID.7 6,9). Der Steckdosenfall (12,7–24,2 %) ist Endverbraucherladen und nicht
unser Depotfall. Die EMEP-BEV-Kurve ist Fahrzeugverbrauch, die Verluste liegen davor —
netzseitige Energie also × 1/0,93, im 1d-Arm **+7,53 %**.

**BEV-Kaltverbrauch bleibt offen, aber die Struktur steht.** Es sind zwei physikalisch
verschiedene Effekte, und sie unterscheiden sich um mehr als den Faktor 20:

| | Struktur | Größe (1d) |
|---|---|---:|
| Warmlauf (Batterie/Antrieb, erste km) | distanzbasiert, wie der Diesel-Kaltstart: `n × cold_km × EC × (Q−1)` bei n = 251 Starts, cold_km = 3,50 km | +0,52 / +1,21 / +1,89 % bei Q = 1,3 / 1,7 / 2,1 |
| Dauerheizung (Kabine) | zeitbasiert, `P × Betriebsstunden` über 1.300 Fahr- bzw. 1.719 aktive Stunden | +10,3 % (1 kW) · +20,6 % (2 kW) · +30,9 % (3 kW) |

Die verbreitete Faustzahl „bis zu 70 % Mehrverbrauch auf den ersten 5 km" beschreibt **nur den
Warmlauf** und ist damit der kleinere der beiden Posten; als pauschaler Tagesaufschlag angesetzt
wäre sie um das 35- bis 70-fache zu groß. Warum die Dauerheizung hier so schwer wiegt: bei
247,9 Wh/km und 37 km/h Mittelgeschwindigkeit liegt die Traktionsleistung bei **9,2 kW**, ein
2-kW-Heizer sind davon 22 % — die Flotte ist wegen langsamer Fahrt und langer Betriebszeit
ungewöhnlich nebenverbraucherexponiert. Kalibrieranker: ADAC-Winterreichweitentests liegen
typisch bei −20 bis −30 % Reichweite, die 2-kW-Rechnung bei −20,6 %.

**Quellenwahl: UBA** (Entscheidung User 2026-09-03), nicht JEC WTW v5. Begründung: JEC hätte
Quellenkonsistenz mit der Diesel-Vorkette gebracht, liefert aber EU-Mix; bei einer deutschen
Fallstudie wiegt die geografische Auflösung schwerer, weil der deutsche Mix stark vom
EU-Schnitt abweicht. Der Grenzzuschnitt ist im `source`-String auszuweisen, weil die Diesel-
und die Stromseite damit aus zwei Quellen kommen.

**Zum unteren Sweep-Punkt: „Klimaneutralität 2045" ist als Stromfaktor nicht zitierbar**
(geprüft 2026-09-03). Weder die UBA-Szenarienseite noch der Projektionsbericht 2026 führen einen
g/kWh-Wert für das Zieljahr. Zusätzlich wäre das Label angreifbar: UBAs eigene Projektion 2026
weist für 2045 **212,5 Mt CO₂e Restemissionen brutto** aus, d. h. die Quelle projiziert die
Klimaneutralität selbst nicht. Der methodisch saubere Weg wären die per-Technologie-
Lebenszyklusfaktoren aus UBA CC **11/2026** „Emissionsbilanz erneuerbarer Energieträger"
(Lauf, Memmler & Schneider, Januar 2026 — derselbe Report, aus dem CC 16/2026 seine Vorketten
baut; PV §4.1.3, Wind onshore §4.2.3, offshore §4.3.3, Wasserkraft §4.4.3, PV-Faktoren aus
Sphera/Fraunhofer IBP, Hengstler et al. 2021), gewichtet mit einer 2045-Mixannahme — die
Mixannahme wäre dann aber selbst wieder ein Szenario.

Gewählter Ersatz: die **Vorketten-Zeile derselben Tabelle 3**, 54 g/kWh (2025), als *Schranke*
etikettiert („direkte Verbrennungsemissionen null, Vorketten auf heutigem Niveau"), nicht als
Szenario. ⚠️ Die 54 g/kWh sind die Vorkette eines Mixes, der bereits ~55 % erneuerbar ist; ihre
Zusammensetzung verschiebt sich mit dem Wegfall der fossilen Förderkette, und ob der reine
EE-Wert darüber oder darunter liegt, ist aus CC 11/2026 auszulesen und hier **nicht** geprüft.

Resultierender Sweep (× 1/0,93 Ladeverluste):

| Punkt | g/kWh | g/MJ | Baseline | 1d | 1c |
|---|---:|---:|---:|---:|---:|
| `high` 2023 endgültig | 442 | 122,78 | 7.165,0 (−50 %) | 6.910,6 (−50 %) | 7.162,6 (−50 %) |
| `mid` 2025 geschätzt | 406 | 112,78 | 6.581,4 (−54 %) | 6.347,8 (−54 %) | 6.579,2 (−54 %) |
| `low` nur Vorketten | 54 | 15,00 | 875,3 (−94 %) | 844,3 (−94 %) | 875,1 (−94 %) |

**Die Spannweite −50 % bis −94 % ist der Befund**, nicht ein Nebenergebnis: der Stromfaktor
dominiert die BEV-Bilanz vollständig. Ein Einzelwert hätte das verdeckt — dieselbe Lehre wie beim
verworfenen 250-km-Einzelgate (§1.4-Kontext) und beim χ-Raster (§2.46).

Verwandt: §1.4 (Systemgrenze WTW), §4.4 (volle LCA bewusst ausgeklammert). Reproduktion:
`hagrid-matsim-output/DRT_MODULAR_13052025_d1d_dep7_f135_it250_iter250_jsprit100/analysis/`
(`kpis_long.csv`, `kpi_emissions_vehicles.csv`), Parameter in
`analysis/kpi/data/emep_supplement.csv`.

---

### 2.56 EV-Reichweiten aus belegten Fahrzeugen — und die erste externe Gegenprobe des BEV-Verbrauchskanals

`trägt` · gemessen 2026-09-03. Ersetzt die unbelegten Schwellen 150/200/250 km.

Die drei alten `ev_range_km_*` trugen als einzige Zeilen von `emep_supplement.csv` **keine
Quelle**, nur ein Plausibilitätslabel („pessimistic/mid/optimistic real-world range, e-LCV").
Bei unserem eigenen gemessenen BEV-Verbrauch von **247,9 Wh/km** entsprachen sie 37 / 50 /
62 kWh nutzbarer Batterie — deutlich unter Markt.

Neue Ableitung: **nutzbare Kapazität eines real existierenden Fahrzeugs ÷ unserem gemessenen
Verbrauch.** Nicht die Herstellerreichweite, weil die WLTP-basiert ist und nicht zu unserem
Fahrprofil (37 km/h Mittelgeschwindigkeit) passt.

| Fahrzeug | nutzbar | Schwelle | Herstellerangabe | impliziert |
|---|---:|---:|---:|---:|
| Ford Tourneo Tourer | 70 kWh | **245,5 km** | 370 km (WLTP) | 189 Wh/km (−24 %) |
| VW ID.Buzz, 6-Sitzer | 86 kWh | **301,7 km** | — | — |
| Mercedes eSprinter | 113 kWh | **396,4 km** | 440 km (ADAC) | **257 Wh/km (+3,5 %)** |

Geteilt wird durch **285,1 Wh/km** = 247,9 Traktion × 1,15 Nebenverbraucher (§2.57): eine
Reichweite muss die Nebenverbraucher tragen, weil sie aus derselben Batterie ziehen. Die
Spalte „impliziert" vergleicht dagegen gegen die **Traktion allein** — die Hersteller-
Bestwerte (ADAC, WLTP) fahren ohne Heizung, gegen 285,1 wäre das die falsche Paarung.

**Der eSprinter-Wert ist die erste externe Validierung des BEV-EC-Kanals überhaupt**: 257 gegen
unsere 247,9 Wh/km, 3,5 % Abweichung — eine unabhängige Datenblattangabe gegen die
guidebook-interne BEV-Kurve am Betriebspunkt unserer Läufe. Der Ford-WLTP-Wert liegt dagegen
24 % daneben, was die Entscheidung gegen WLTP nachträglich stützt.

Gemessene Überschreitung (Anteil der **Fahrzeuge**, deren längster Fahrblock die Schwelle reißt):

| | 245,5 km (70 kWh) | 301,7 km (86 kWh) | 396,4 km (113 kWh) |
|---|---|---|---|
| **1d f135_it250**, n = 135 | | | |
| 20-min-Fenster | 31,9 % (43 Fz) | 19,3 % (26 Fz) | **6,7 % (9 Fz)** |
| 40-min-Fenster | 56,3 % (76 Fz) | 36,3 % (49 Fz) | 16,3 % (22 Fz) |
| 60-min-Fenster | 65,2 % (88 Fz) | 48,1 % (65 Fz) | 27,4 % (37 Fz) |
| **Baseline it250**, n = 120 | | | |
| 20-min-Fenster | 56,7 % (68 Fz) | 40,0 % (48 Fz) | 17,5 % (21 Fz) |
| 40-min-Fenster | 71,7 % (86 Fz) | 60,8 % (73 Fz) | 35,8 % (43 Fz) |
| 60-min-Fenster | 78,3 % (94 Fz) | 70,8 % (85 Fz) | 50,8 % (61 Fz) |
| **1c f140_c900_i250**, n = 140, 5 Seeds, Mittel [min–max] | | | |
| 20-min-Fenster | 45,9 [42,1–50,7] % | 29,0 [24,3–36,4] % | 5,4 [2,1–9,3] % |
| 40-min-Fenster | 64,6 [61,4–68,6] % | 47,6 [45,7–51,4] % | 16,0 [12,9–20,7] % |
| 60-min-Fenster | 76,0 [71,4–77,9] % | 60,9 [54,3–65,7] % | 25,3 [22,1–29,3] % |

⚠️ Der Seed-Fächer auf der 1c-Zeile zeigt, wie schmal die Aussage im **Tail** ist: bei
396,4 km und 20 min streut sie über fünf Seeds von 2,1 auf 9,3 % (3 bis 13 Fahrzeuge). Eine
Einzellaufzahl aus diesem Eck ist damit nicht belastbar — Baseline und 1d haben je n=1 und
tragen dieselbe Unsicherheit, sie ist dort nur nicht sichtbar.

Die Frachtseite bleibt bei **0 % an allen drei Schwellen** (längste Tour 158,8 km, unter
der niedrigsten Schwelle von 245,5 km). Dass dort
alles null ist, ist hier der Befund und nicht ein Nullresultat aus zu hohen Schwellen — die
Trennschärfe sitzt jetzt auf dem Fahrblock-Kanal, siehe §3.12.

Reproduktion: `analysis/kpi/data/emep_supplement.csv` (`ev_range_km_*`), Zeilen
`drive_block_exceed_<w>_<thr>` in `kpis_long.csv` der beiden it250-Läufe.

---

### 2.57 χ=900 ist der Betriebspunkt: volle Zustellung, deterministisch, ohne messbaren Pax-Preis

`trägt` · Seed-Fächer gefahren 2026-09-02/03, n=5 gegen n=5. **Ergebnis: χ=900 statt χ=600.**

Nach dem χ=600-Fächer (§2.52) blieb die Frage, was die 10-Minuten-Schranke eigentlich kauft. Bei
χ=600 bleiben 268 Pakete liegen, bei χ=900 keines — der Pax-Unterschied sah nach nichts aus, war
aber n=1. Also derselbe Fächer auf χ=900: Seeds 1338–1341 auf den Anker 1337.

| Seed | Pax-Fahrten | per Fahrzeug | nicht zugestellt | Quote | Fahrzeug-km |
|---|---|---|---|---|---|
| 1337 (Anker) | 9.164 | 5.946 | 0 | 0,997521 | 51.409 |
| 1338 | 8.970 | 5.946 | 0 | 0,997521 | 51.528 |
| 1339 | 8.954 | 5.946 | 0 | 0,997521 | 51.270 |
| 1340 | 9.219 | 5.946 | 0 | 0,997521 | 51.639 |
| 1341 | 8.999 | 5.946 | 0 | 0,997521 | 50.580 |

Beide Fächer gegeneinander, zweiseitiger t-Test bei df=8 (kritisch |t| = 2,31):

| | χ=600 | χ=900 | Δ | t | |
|---|---|---|---|---|---|
| nicht zugestellt | 331,2 ± 63,8 | **0,0 ± 0,0** | −331 | **11,60** | trennbar |
| Pax-Fahrten | 9.145,4 ± 130,1 | 9.061,2 ± 121,6 | −84 | 1,06 | nicht trennbar |
| Fahrzeug-km | 51.596 ± 674 | 51.285 ± 417 | −311 | 0,88 | nicht trennbar |
| Wartezeit ⌀ | 697,0 ± 7,7 s | 687,6 ± 4,0 s | −9,4 s | 2,43 | grenzwertig |

Die χ=900-Spannweite (8.954–9.219) liegt **vollständig innerhalb** der χ=600-Spannweite
(8.928–9.245); beide enthalten das Iso-Service-Ziel 9.076.

**Der tragende Befund ist die Determiniertheit der Frachtseite.** Bei χ=900 stehen in allen fünf
Läufen 5.946 Pakete per Fahrzeug, 0 nicht zugestellt und die Quote auf sechs Dezimalen gleich —
**sd exakt null**. Bei χ=600 war `parcels_undelivered` mit cv 19,3 % die volatilste Größe im
Modell. Damit ist die Volatilität aus §2.52 erklärt: sie ist kein Modellrauschen, sondern ein
**Artefakt des Betriebs an der Schranke**. Wenn χ bindet, entscheidet der Wettlauf um paketleere
Fahrzeuge (§2.46), welche Segmente durchkommen, und der hängt an der Mobsim-Ziehung; oberhalb der
Schranke gibt es keinen Wettlauf. Dasselbe Muster schwächer in den Fahrzeug-km (sd 674 → 417).

⚠️ **Zur grenzwertigen Wartezeit.** Sie ist bei χ=900 **kürzer**, also mit *mehr* Paketen besser —
Gegenrichtung zur Erwartung. Drei Gründe, daraus nichts zu bauen: t=2,43 gegen kritisch 2,31 ist
knapp; es ist einer von vier Tests, bei vier Tests liegt die Wahrscheinlichkeit eines
Fehlalarms bei ~19 %; und χ=900 hat gleichzeitig weniger Fahrgäste (−84), was eine kürzere
Wartezeit ohne jeden Paketbezug erklärt. Menge und Service sind hier nicht identifizierbar
getrennt.

**Schluss.** χ=900 stellt jedes Paket zu, das eine gültige Anfrage wurde, tut das
seed-unabhängig, und kostet auf der Fahrgastseite nichts, was mit n=5 messbar wäre. Der
Punktschätzer −84 Fahrten (−0,9 %) ist die Obergrenze des Preises, nicht sein Nachweis.

**Was von der Lücke zu 100 % bleibt**, und beides hat mit χ nichts zu tun: die **91 Pakete im
Walk-Fallback** (§2.50, flotten- und χ-invariant) und die **15 Hoftor-Verwürfe** (Modellartefakt,
im Preprocessing behebbar). „Zu 100 % per Fahrzeug zugestellt“ ist bei χ=900 also 98,25 %.

Verwandt: §2.46 (der Wettlauf), §2.50 (die zwei anderen Kanäle), §2.52 (der χ=600-Fächer),
§3.13 (der zurückgezogene Knick).

---

### 2.58 Der Dispositions-Umschlag war 16 Minuten zu optimistisch — und hat den ersten Budget-Arm getötet

⚠️ **Nachtrag v2 (2026-11-24):** „Fix 1 hat gewirkt“ stützt sich auf die letzte Iteration von
`bud2`. Über den ganzen Lauf gab es 51 Splicer-Absagen, 41 davon mit Verfall; die Kette Override →
Splicer-Absage → Verfall besteht fort (Audit MOD-01). v2-Antwort: `modularDispatch=v2` (§2.90),
an der Zustellkante noch ungeprüft.

**Der Befund.** Der Modular-Dispatcher entscheidet „kann diese Tour noch fertig werden?" mit
`now + 2·RETOOLING_S + plannedDuration > latestEnd`. Der Splicer, der die Tour tatsächlich in
einen Fahrzeugplan einhängt, entscheidet mit der **real gerouteten** Fertigstellung gegen
`min(latestEnd, vehicle.getServiceEndTime())`. Das sind zwei verschiedene Größen, und die
Differenz ist gemessen worden — Anker `d1d_dep7_f130_it250`, it.250, alle 46 Dispatch-Events:

| | min | p50 | p90 | max |
|---|---|---|---|---|
| `routedDurationS − plannedDurationS` | 912 s | 1.783 s | 2.475 s | 3.243 s |
| **Fehler des Umschlags** (= davon − 2·RETOOLING_S) | 72 s | **943 s** | **1.635 s** | **2.403 s** |

Der Umschlag ist also im Median **~16 Minuten**, im p90 **~27 Minuten** und schlimmstenfalls
**40 Minuten** zu optimistisch. Drei Ursachen, alle im Code belegt
(`ModularTourScheduler:121` gegen `ModularTourDispatcher:269`):

1. **Die Anfahrt Fahrzeug→Depot fehlt.** jsprit plant ab Depot; keine Planzeitgröße enthält den
   Weg dorthin. Das war im Klassen-Javadoc qualitativ notiert („guaranteed optimistic in that one
   respect") — nur nie beziffert.
2. **Auto-Netz-Freifluss statt DRT-Netz mit Stau.**
3. **`vehicle.getServiceEndTime()` wurde ignoriert**, obwohl der Splicer das Minimum aus beidem
   nimmt.

**Warum das erst jetzt weh tat.** Unter dem reinen θ-Gate gehen alle 46 Touren um ~07:16 raus, mit
~10 h Vorlauf gegen eine ~3,8-h-Kette. Der Fehler ist dort nicht bindend — der Anker verfällt
**null** Touren. Erst der Look-ahead-Budget-Arm hält Touren bis in die Nähe ihrer Frist zurück,
und dort ist die Frist falsch.

**Wie es sich äußerte.** `d1d_f130_bud` wurde bei Iteration 130/250 abgebrochen. Verfallene Touren
je Iteration: 0 bis it.55, dann 14 (it.80), 20 (it.100), 24 (it.120), **33 (it.127)** — von 46.
Im Log steht die Ursache als Dreierkette innerhalb derselben Sekunde: Budget lehnt ab →
Verfallshülle feuert ihren „letzte Gelegenheit"-Override → **der Splicer lehnt genau diesen
Override ab** → nächster Simstep: `expired pending`. Override-Zahl ≈ Splicer-Absagen ≈ Verfälle,
in jeder Iteration. Der Override kam systematisch zu spät, weil er gegen eine Frist feuerte, die
schon vorbei war.

**Und es verschlimmerte sich selbst.** Fahrten je Iteration gegen den Anker, gleicher
Iterationsindex: +63 (it.60), +382 (it.80), +437 (it.100), +486 (it.120). Rückkopplung: Fracht
blockiert → Pax-Service besser → mehr Modenwahl auf DRT → höhere Pax-Last in N−1 → Budget
schrumpft → mehr Fracht blockiert. Der selbstreferenzielle Regler konvergiert, aber gegen
„Fracht verliert". Die +460 bis +520 Fahrten sind **kein Ergebnis**, sie sind der Gegenwert für
zwei Drittel nicht ausgeführter Touren.

**Konsequenz für die Auswertung.** `d1d_f130_bud` liefert **keine** zitierbare Zahl. Was daraus
bleibt, ist der Mechanismus — und die Warnung, dass ein Gate, das Aufträge zurückhält, eine
ehrliche Frist braucht, sonst verwandelt es Zurückhalten in Verlieren.

**Was geändert wurde** (Plan `2026-09-05-honest-envelope-and-urgency-ramp`):

- **Ehrliche Frist.** Die Kettendauer wird selbstreferenziell **gelernt** — `FreightChainProfile`
  merkt sich je Tour das längste real geroutete `routedDurationS` der letzten k Iterationen
  (max, nicht Mittel: zu klein verliert Pakete, zu groß kostet einen früheren Dispatch). Für eine
  noch nie disponierte Tour dient `ModularTourScheduler.minimumChainDurationS` — eine bewiesene
  Freifluss-Untergrenze auf dem **DRT**-Netz über die echte Stoppfolge inklusive beider
  Retoolings — mal `CHAIN_BOOTSTRAP_FACTOR = 1,25`. Dieser Faktor ist die **einzige geratene
  Zahl** des Fixes; er bindet praktisch nur in Iteration 0 und wird über die neuen CSV-Zeilen
  `chain_ratio_p90` / `chain_ratio_max` durch Messung ersetzt.
- **`min(latestEnd, max serviceEnd)`** als Kappe, Maximum über die Flotte: die Verfallsprüfung
  läuft, bevor ein Fahrzeug gewählt ist, und eine Tour ist erst tot, wenn *kein* Fahrzeug sie
  mehr könnte.
- **Rampe statt Klippe** (Vorschlag des Nutzers, „Strafe für verfallende Touren"). Statt eines
  binären Overrides in der letzten Sekunde wächst eine Dringlichkeit über
  `budgetUrgencyLeadS = 3600 s` Restschlupf von 0 auf die volle Reserve:
  `projFreight + 1 ≤ budget(bin) + urgency`, `urgency = (1 − slack/lead)·h·fleet`. Der Endpunkt
  ist genau die Reserve, nicht eine gewählte Skala — bei voller Rampe liest das Gate
  `projFreight + 1 ≤ fleet − passengerBusy`, also „nimm sie, wenn wirklich ein Fahrzeug frei ist".
  Damit sinkt die Genauigkeitsanforderung an die Frist von Minuten auf Größenordnung.

**Zwei Eigenschaften, die man kennen muss.** (a) Bei `headroom = 0` ist die Rampe **inert** — sie
schaltet die Reserve frei, und es gibt keine. Nur der terminale Zweig bei Schlupf 0 kann dann noch
tragen. Das ist Absicht und per Test festgenagelt, damit ein künftiger Headroom-Sweep bis 0 nicht
als „Rampe kaputt" gelesen wird. (b) Die Reihenfolge der Pending-Liste bleibt der C7-Interleave;
die Ordnung nach Dringlichkeit entsteht über die **Zulassung**, nicht über Sortieren — eine
weniger dringende Tour weiter vorn wird abgelehnt, wo eine dringendere weiter hinten durchkommt.

**Offen und ausdrücklich nicht gemessen.** Die ehrliche Frist gilt **unbedingt**, nicht nur unter
`budgetMode=selfref` — sonst unterschiede sich der Budget-Arm in zwei Dingen zugleich von jedem
Bestandsarm und wäre nie einfaktoriell vergleichbar. Dass sie auf dem Anker **inert** ist, ist per
Test gepinnt (großer Schlupf ⇒ gleiche Entscheidung), aber der Anker wurde **nicht neu gerechnet**.
Das ist eine begründete Annahme, keine Messung.

**ERGEBNIS DES FIXES (`d1d_f130_bud2`, 250 Iterationen, 06.09.2026) — Gate 1 erneut durchgefallen.**
30 von 46 Touren disponiert, **16 verfallen**, **3.639 von 6.052 Paketen** zugestellt. Die
scheinbaren +387 Fahrten gegenüber dem Anker sind mit 2.413 nicht zugestellten Paketen bezahlt und
sind kein Ergebnis. Die Diagnose zerfällt in drei Teile:

- **Fix 1 hat gewirkt.** `tours_rejected_at_splice = 0` (im getöteten Arm ≈ Verfallszahl). Die
  Dreierkette Override → Splicer-Absage → Verfall existiert nicht mehr. Die ehrliche Frist ist
  richtig, und sie ist der Teil dieses Plans, der bleibt.
- **Fix 2 trägt nicht, und der terminale Zweig ist unerreichbar.** `budget_overrides_expiry = 0`:
  der Unendlich-Zweig bei Schlupf ≤ 0 hat kein einziges Mal gefeuert. Die gelernte Kettendauer ist
  eine Fließkommazahl, die Frist liegt damit zwischen zwei 1-s-Ticks — bei `now` davor greift die
  Rampe (Endpunkt `h*fleet` = 19,5 Fahrzeuge, zu wenig), bei `now` danach hat die Verfallsprüfung
  die Tour bereits entfernt. Das ist **wörtlich der Fall, vor dem das gelöschte
  `isLastDispatchOpportunity` in seinem Javadoc warnte**; die Rampe ersetzt diesen Wächter nicht.
  Die Rampe selbst ist nicht inert (`budget_urgency_admits = 10`), aber chancenlos gegen 776.917
  abgelehnte Versuche.
- **Der Regler zielt richtig — die Tourlänge sperrt ihn aus.** Gemessen an den
  Task-Time-Profilen von it.250 verschiebt das Budget die Fracht genau dorthin, wofür es gebaut
  wurde: Mittagsfracht von 33,0 auf 14,0 Fahrzeuge (10:00), dafür **10,0 / 10,0 / 8,0 Fahrzeuge um
  18/19/20 Uhr, wo der Anker exakt null hat**. Der Dispatcher ist also weniger gierig geworden und
  nutzt das Abendtal. Er kommt nur nicht weit genug: alle 16 verfallenen Touren sterben zwischen
  **17:00 und 17:41**, an der letzten Dispatchgelegenheit. Eine 3,5-h-Tour hat eine reale Kette von
  ~4,0 h und muss deshalb um 17:00 starten, um `latestEnd` 21:00 zu halten — und um 17:00 sind nur
  15,1 Fahrzeuge frei, mitten in der **Tageshöchstlast** (116,2 Pax-belegt um 16:00). Das Tal
  beginnt um 18:00, eine Stunde nach der Frist.

**Nebenbefund, der eine geratene Zahl ersetzt.** `chain_ratio_p90 = 1,094`, `chain_ratio_max =
1,137` über 30 Dispatches: `CHAIN_BOOTSTRAP_FACTOR = 1,25` überschätzt das Verhältnis von realer
gerouteter Kette zur Freifluss-Untergrenze; gemessen sind ~1,15. Der Faktor bindet nur vor der
ersten Beobachtung einer Tour, also praktisch nur in Iteration 0 — die Überschätzung war folgenlos.

**Instrumentenfehler, protokolliert.** Der Laufwächter zählte „expired pending“ in der
`logfileWarningsErrors.log`; die WARNs des Dispatchers landen in der Konsolen-Log. Zwei
Statusmeldungen lang wurden deshalb „0 Verfälle“ berichtet, während der Arm seit Iteration 63
Touren verlor. Ein Wächter, dessen Fehlerzweig nicht greift, meldet Stille als Erfolg — dieselbe
Lehre wie 2026-08, nur mit der falschen Datei statt dem verworfenen stderr.

**ZURÜCKGENOMMEN, noch am selben Tag: „die Region hat kein Tal“.** Der erste Schluss aus diesem
Arm lautete, der Look-ahead-Regler könne hier prinzipiell nicht greifen, weil §2.53 keine ruhigen
Bins lässt. Das ist eine Überdehnung von §2.53, die über die fehlende Pendler-*Doppelspitze*
spricht, nicht über eine flache Tageslinie. Die gemessene Kurve des Ankers zeigt ein **großes**
Abendtal — freie Fahrzeuge 30,4 / 37,9 / 38,4 / 51,8 um 18/19/20/21 Uhr gegen 9,6 um 10 Uhr. Das
Tal ist da; es liegt nur hinter der 21:00-Zustellgrenze, sobald die Kette 4 h lang ist. Die Sperre
ist die **Tourlänge gegen das Zustelltagsende**, nicht die Nachfragestruktur der Region.

Daraus folgt die noch nie gelaufene Zelle: **kurze Touren PLUS Budget**. Der 2,0-h-Arm
(`d1d_dep7_f130_dur20_it250`: 81 Touren, alle disponiert, alle 6.052 Pakete, aber −238 Fahrten)
scheiterte daran, dass er ohne Regler wieder alle 81 Touren um 07:16 rauswarf. Das Budget allein
scheiterte daran, dass es ans Tal nicht heranreicht. Zusammen verschiebt die kurze Tour die letzte
Dispatchgelegenheit von 17:00 auf ~18:35, also **in** das Tal hinein statt eine Stunde davor.

Verwandt: §2.18 (Splicer-Absage ≠ Verfall — hier sind die beiden verkettet), §2.47 (Konvergenz),
§2.51 (der Pfadlängen-Tod eines fertigen Laufs), §2.53 (die Doppelspitze — und wofür sie NICHT
herhalten darf).

---

### 2.59 Die DRT-Threadzahl verändert das Ergebnis — und sie steht in einer ungetrackten Datei

`trägt` · gefunden 2026-09-06 beim Auswerten des Baseline-Paars b120rgs.

**Der Befund.** `multiModeDrt/drt/numberOfThreads` ist ergebnisrelevant. Zwei Baseline-Läufe
auf dem Dev, gleicher Seed 1337, gleiche Population (SHA256 byteidentisch), gleiche 150
Iterationen, unterscheiden sich in **genau diesem einen** Parameter — und liefern 9.076
gegen 8.973 Fahrten, also **−103**. Das ist größer als der Iterationseffekt selbst (§3.14,
+67) und liegt in derselben Größenordnung wie ein Seed-Wechsel (sd 130, §2.52).

Belegt mit einem vollständigen Parameter-Diff über alle Config-Pfade, eine Extraktion für
alle Dateien (Pfad-Strings normalisiert, Run-Tag herausgerechnet):

| Vergleich | Pfade | abweichend | Fahrten |
|---|---|---|---|
| dev b120rg@150 vs. dev basew21@150 | 310 | 4 — drei kosmetische Pfadstrings, **einer real: drt-Threads 12 vs. 14** | 9.076 vs. 8.973 |
| dev b120rg@150 vs. **sim** b120rgs@150 | 310 | **0** | 9.076 vs. **9.076** |
| sim b120rgs@150 vs. @250 | 310 | 2 — `lastIteration` + Ausgabepfad | 9.076 vs. 9.143 |

Die mittlere Zeile ist der Grund, warum die obere als Kausalaussage trägt und nicht als eine
Ziehung von zweien: **bei identischer Config ist das Modell hier maschinenübergreifend exakt
deterministisch** — dieselbe ganze Zahl auf zwei verschiedenen Rechnern. Wo Gleiches Gleiches
erzeugt, ist ein Unterschied von 103 Fahrten dem einen abweichenden Parameter zuzurechnen.

**Woher die 12 kommt.** `DrtConfigGroup` setzt `numberOfThreads` per Default auf
`Runtime.getRuntime().availableProcessors()` (im Bytecode von `drt-2025.0-2025w13.jar`
nachgesehen); `global.numberOfThreads` wird dort nur für eine **Warnung** gelesen und
propagiert NICHT. Auf 12 kommt der Wert nur, weil `vmargs_lausitz.txt` die JVM mit
`-XX:ActiveProcessorCount=12` deckelt — deshalb meldet auch die 24-Kern-Maschine 12.

⚠️ **Diese Datei ist ungetrackt und auf dem Dev gar nicht vorhanden.** Ein ergebnisänderndes
Modellparameter hängt damit an einer Datei, die weder versioniert noch zwischen den Rechnern
synchronisiert ist. Genau so ist der Wert bei basew21 auf 14 gerutscht. Steht im BACKLOG.

**Stand der laufenden Kampagne.** Unkritisch: beide Baseline-Hälften und alle χ=900-1c-Arme
(vier es-Arme, zwei i250-Arme) tragen 12, jeweils aus ihrer eigenen `output_config.xml`
geprüft. Betroffen ist ausschließlich der Altlauf basew21@150.

---

### 2.60 Die Flottenkapazität hat zwei Taschen, und die Tourlänge entscheidet, welche erreichbar sind

**Der Befund.** Aus den Task-Time-Profilen des Ankers `d1d_dep7_f130_it250` (it.250, Flotte 130)
ergibt sich die für Fracht verfügbare Kapazität als `130 − pax_belegt(t) − h·130` mit h = 0,15.
Sie ist nicht flach und sie ist auch nicht einfach „tagsüber knapp“, sondern **zweigipflig mit
einem Loch**:

| Zeit | frei für Fracht |
|---|---|
| 08:00–13:00 | 16 bis 28 Fz (**Vormittagstasche**) |
| 13:30–17:15 | 0 bis −11 Fz (**Loch**, Tagesspitze 116,2 Pax-belegt um 16:00) |
| ab 17:15 | 12 bis 32 Fz (**Abendtasche**) |

Der Anker fährt seine gesamte Fracht 08:00–14:00 und hat nach 15:00 **null**. Die Abendtasche wird
heute nicht genutzt — nicht aus Mangel an Kapazität, sondern weil eine Tour ganz in eine Tasche
passen muss und die Kette einer 3,5-h-Tour dafür zu lang ist.

**Die Schwelle, geschlossen gerechnet.** Mit `Kette = (Tourdauer + 2·RETOOLING_S) · r` und dem
gemessenen Routing-Verhältnis r (p90 1,094 / max 1,137, aus `d1d_f130_bud2`, 30 Dispatches) folgt
aus der Breite der Abendtasche eine maximale Tourdauer:

| Zustellschluss | Abendtasche | max. Tourdauer (r = p90) | (r = max) |
|---|---|---|---|
| **21:00** (Studienannahme) | 3,8 h | 3,19 h | **3,06 h** |
| 21:30 | 4,2 h | 3,65 h | 3,50 h |
| 22:00 | 4,8 h | 4,11 h | 3,94 h |

Die heutigen 3,5 h liegen **über** der 21:00-Schwelle — das ist der geschlossene Ausdruck dafür,
warum in `d1d_f130_bud2` alle 16 Verfälle zwischen 17:00 und 17:41 liegen. 21:30 würde die
heutige Tourlänge gerade eben tragen (3,50 h verfügbar gegen 3,5 h Bedarf, also **null Marge**);
das wäre allerdings eine Änderung der Zustellfenster-Annahme für alle drei Arme und wurde
deshalb nicht gewählt.

**Der Preis der kürzeren Tour.** Die Gesamtarbeit ist invariant (gemessen: 46 × 3,5 h = 161 und
81 × 2,0 h = 162 Tour-Stunden), die Tourenzahl skaliert also mit 1/Dauer — und mit ihr die
Depot-Trips, da jede Tour zwei Retoolings am Depot kostet:

| Tourdauer | Touren | Depot-Trips vs. heute |
|---|---|---|
| 2,0 h | ~80 | +75 % |
| 2,5 h | ~64 | +40 % |
| **3,0 h** | **~54** | **+17 %** |
| 3,5 h | 46 | ±0 |

Gewählt wurde **3,0 h bei unverändertem 21:00-Schluss** (Nutzerentscheidung 2026-09-06): unter der
konservativen Schwelle von 3,06 h, und +17 % Depot-Trips statt der +75 %, die 2,0 h gekostet
hätten.

**Was diese Rechnung NICHT leistet, ausdrücklich.** (a) Die Pax-Kurve stammt aus dem Anker, der
abends keine Fracht fährt; fährt dort Fracht, ändert sich Servicequalität und damit Modenwahl,
und die Kurve verschiebt sich. Es ist ein Screening erster Ordnung, keine Prognose. (b) Die
Abendtasche hat eine Delle (5,3 freie Fz um 18:30). Die begrenzt den **Durchsatz**, nicht die
Dauer — wie viele Touren tatsächlich hineinpassen, beantwortet nur die Simulation. (c) Die
Tourenzahl je Dauer ist aus zwei Stützpunkten interpoliert; wie jsprit die Arbeit bei 3,0 h
tatsächlich schneidet, steht erst nach dem Lauf fest.

**Wert der Rechnung.** Sie ersetzt einen Tourdauer-Sweep. Die Schwelle ist ein Verhältnis aus
Taschenbreite und Kettenlänge und damit scharf; abgetastet werden musste sie nicht, nur der eine
Punkt darunter muss simuliert werden.

Verwandt: §2.53 (die Doppelspitze — und wofür sie NICHT herhalten darf), §2.58 (warum der
Budgetregler die Abendtasche findet, aber nicht erreicht).

---

### 2.61 Zwei gestapelte Reserven: theta schaltet den Disponenten ab, bevor das Budget gefragt wird

**Der Lauf.** `d1d_f130_d30_bud` (3,0-h-Touren + selfref-Budget k=5, h=0,15, lead=3600, Zustellschluss
unveraendert 21:00, 250 Iterationen) sollte den Verfall aus §2.58 beheben. Er hat ihn nicht behoben:

| | Anker `d1d_dep7_f130_it250` | `d1d_f130_bud2` (3,5 h) | `d1d_f130_d30_bud` (3,0 h) |
|---|---|---|---|
| Touren geplant / disponiert | 46 / 46 | 46 / 30 | 54 / 34 |
| Pakete | 6.052 | 3.639 | **3.551** |
| Pax-Fahrten | 8.946 | 9.263 | 9.346 |
| Fahrzeug-km | 50.133 | 51.027 | 51.519 |

Die kuerzere Tour hat nichts gewonnen. Beide Budget-Arme fahren MEHR Kilometer als der Anker und
stellen dabei rund 41 % der Pakete nicht zu.

**Was die Tourdauer geleistet hat, und was nicht.** Die Prognose aus §2.60 traf, soweit sie die
Planung betraf: jsprit schneidet dieselbe Arbeit bei 3,0 h in **exakt 54 Touren** (vorhergesagt ~54
aus zwei Stuetzpunkten), Summe der Pakete ueber alle geplanten Touren 6.052, 108 Retoolings. Die
Kettenlaengen liegen bei p50 3,24 h / max 3,45 h, also unter der berechneten Taschenbreite von
3,8 h. Die Schwellenrechnung selbst ist damit nicht widerlegt — sie war nur nicht die bindende
Beschraenkung.

**Die bindende Beschraenkung.** Alle 20 Verfaelle liegen zwischen 17:29 und 17:53, jeder exakt an
der Wand `now + Kette = 75600`, und `budget_overrides_expiry` ist **0**. Der terminale Zweig der
Rampe haette einen Tick vorher feuern muessen. Er konnte nicht: `idleThreshold` (theta) ist eine
harte Konjunktion der `while`-Bedingung in `ModularTourDispatcher` und steht **vor** dem
Budget-Gate. Faellt der Leerlaufanteil unter theta, wird der Schleifenkoerper nie betreten — die
Tour wird nie angesehen, die Rampe nie ausgewertet, der terminale Zweig nie erreicht. Gemessen an
it.250 (STAY-Spalte der Task-Time-Profile, Schwelle 0,15·130 = 19,5 Fz):

| Zeit | STAY | Anteil | Schleife |
|---|---|---|---|
| 17:15 | 17,0 | 0,131 | blockiert |
| 17:30 | 17,4 | 0,134 | blockiert |
| 17:40 | 14,9 | 0,115 | blockiert |
| 18:30 | 13,7 | 0,105 | blockiert |
| 18:35 | 20,2 | 0,155 | laeuft — alle 20 Touren sind da bereits tot |

Dass ueberhaupt 34 Touren rauskamen, liegt an kurzen Momenten, in denen der Momentanwert die
5-Minuten-Mittel ueberschritt; die Disposition troepfelte.

**Die Fracht draengt sich selbst unter die Schwelle.** Gegen den Anker, dieselbe Spalte, 17:30:

| | Anker | bud3 |
|---|---|---|
| STAY (leer) | 31,7 | 17,4 |
| auf Fracht | 0 | 8,5 |
| Pax-belegt | 98,3 | 104,1 |

Von 14,3 fehlenden Leerfahrzeugen sind **8,5 die Fracht selbst** und **5,8 zusaetzlich
Pax-belegt** — bessere Servicequalitaet zieht Nachfrage (9.346 statt 8.946 Fahrten). Das ist die
Rueckkopplung aus §2.58, hier erstmals zerlegt. Das System begrenzt sich bei 13 Frachtfahrzeugen
am Abend selbst.

**Der eigentliche Konstruktionsfehler.** theta = 0,15 und `budgetHeadroom` h = 0,15 reservieren
**dieselben 19,5 Fahrzeuge doppelt**, zusammen 30 % der Flotte — und die groebere der beiden
Reserven entscheidet. theta ist ein flacher Boden ohne Vorausschau; das Budget ist derselbe
Gedanke binweise und vorausschauend. Solange theta davorsteht, kann das Budget nicht Regler sein,
sondern nur mitreden, wenn theta ohnehin offen ist.

**Was das ueber §2.60 sagt.** Vorbehalt (a) dort — die Pax-Kurve stammt aus dem Anker, der abends
keine Fracht faehrt — ist eingetreten: die Abendtasche oeffnet in diesem Lauf um 18:35 statt um
17:15. Der Vorbehalt war richtig formuliert und hat gehalten. **Nicht** vorgesehen war theta: die
Schwellenrechnung in §2.60 kennt nur Taschenbreite und Kettenlaenge und uebersieht, dass ein
zweiter, haerterer Riegel davorsitzt. Die Rechnung bleibt gueltig als notwendige Bedingung, sie
ist aber nicht hinreichend.

**Was NICHT gezeigt ist.** Ob theta = 0,02 die Pakete tatsaechlich rettet, ist offen — der Arm
`d1d_f130_d30_th02` laeuft. theta war der Schutz der Passagiere; ob das Budget ihn ohne messbaren
Pax-Preis uebernimmt, entscheidet `wait_mean` und `drt_rejections` gegen 689,5 s / 39 (Anker).

Verwandt: §2.58 (der Umschlagfehler, der den ersten Budget-Arm toetete), §2.60 (die
Taschenrechnung und ihre Vorbehalte).

---

### 2.62 250 Iterationen für 1c: der Modal Split bewegt sich klar, die Fahrtenzahl nicht — und die Iso-Service-Frage ist damit offen

> **Nachtrag 2026-09-09:** beantwortet in §2.65 — der Baseline-Fächer steht, f140 ist bei
> 250 Iterationen überversorgt (+166 Fahrten, t=3,04).

`trägt` · Fächer abgeschlossen 2026-09-07, n=5 gepaart (Seeds 1337–1341, f140, χ=900).
Kette: `3 of 3 arms clean` nach den drei Nachzüglern, je ~10,2 h.

Jeder Arm ändert gegen seinen 150er-Zwilling **ausschließlich `maxIter`** — geprüft mit
`analysis/kpi/config_diff.py` (eine Abweichung von 307 Pfaden) und mit dem Populations-Hash
(alle zehn Läufe `DA17247C…`). Beide Absicherungen waren nötig: der 1337er-Anker trägt einen
anderen Tag (`d1c_dep7_f140_chi900_evensplit`) — genau die Konstellation, die das
basew21-Paar zerlegt hat (§3.14).

| Seed | Fahrten 150 | Fahrten 250 | Δ |
|---|---|---|---|
| 1337 | 9.164 | 9.183 | +19 |
| 1338 | 8.970 | 9.317 | +347 |
| 1339 | 8.954 | 9.153 | +199 |
| 1340 | 9.219 | 9.232 | +13 |
| 1341 | 8.999 | 9.228 | +229 |

Gepaarte t-Tests, df=4, kritisch 2,78:

| Größe | Δ (250 − 150) | t | |
|---|---|---|---|
| Walk-Modal-Share | **−2,86 pp ± 0,15** | **41,7** | trennbar |
| Fahrzeug-km | **+1.598 ± 787** | **4,54** | trennbar |
| Pax-Fahrten | +161,4 ± 143,8 | 2,51 | nicht trennbar |
| Wartezeit ⌀ | +10,3 ± 11,6 s | 1,99 | nicht trennbar |

**Der Befund ist die Aufspaltung.** „Der Iterationseffekt ist nicht messbar“ wäre falsch: der
Modal Split verschiebt sich mit t=41,7 — der schärfste Effekt, der in diesem Modell bisher
gemessen wurde — und die Flottenleistung mit t=4,54. Nur die **Fahrtenzahl** bleibt im Rauschen,
und ihr Effekt streut über den Faktor 27 (+13 bis +347). Zwischen Iteration 150 und 250 ist der
Mode Choice also noch deutlich in Bewegung; er landet nur nicht überwiegend auf dem DRT.
Derselbe Walk-Share-Sprung steht auch in der Baseline (19,3 % → 16,2 % gegen 19,2 % → 16,2 %
bei 1c) — er ist szenariounabhängig und verzerrt den Armvergleich daher nicht.

Nebenbei: die Streuung der Fahrtenzahl **halbiert** sich von sd 122 auf sd 62 (−49 %), was zur
Konvergenzerwartung passt. Und die Frachtseite ist auch iterationsinvariant: `delivery_rate` =
0,997521 auf sechs Dezimalen in **allen zehn** Läufen — §2.57 hatte das nur seed-invariant
gezeigt.

⚠️ **Die Iso-Service-Frage ist durch diesen Fächer NICHT beantwortet, sondern eröffnet.**

| | 1c (n=5) | Baseline (n=1) | Δ |
|---|---|---|---|
| @150 | 9.061,2 ± 121,6 | 9.076 | −14,8 → t=0,27, nicht trennbar |
| @250 | 9.222,6 ± 62,1 | 9.143 | **+79,6 → t=2,86, grenzwertig trennbar** |

Bei 150 Iterationen sitzt 1c praktisch auf der Baseline; bei 250 liegt es 79,6 Fahrten darüber,
und das ist **knapp jenseits der Schwelle** — aber nur, wenn man den Baseline-Wert als exakt
behandelt. Er ist n=1. Sobald man der Baseline eine eigene Seed-Streuung zugesteht, kippt es
zurück:

| angenommene Baseline-sd | n | t |
|---|---|---|
| 62 (die 1c-sd bei 250) | 3 | 1,76 |
| 122 (die 1c-sd bei 150) | 3 | 1,05 |
| 62 | 5 | 2,03 |
| 122 | 5 | 1,30 |

**Das Urteil hängt an einer Streuung, die für die Baseline nie gemessen wurde.** Solange die
fehlt, ist „1c ist bei 250 Iterationen nicht mehr iso-service“ genauso unbelegt wie das
Gegenteil. Was es klärt, ist ein Baseline-Seed-Fächer bei 250 — drei zusätzliche Seeds, rund
32 h. Steht im BACKLOG.

⚠️ **Eigene Zahl korrigiert:** ich hatte den 250er-Abstand als „+78 Fahrten = 0,64 sd, deutlich
innerhalb der Streuung“ gemeldet. Der Abstand war gegen die **150er**-Streuung normiert; gegen
die tatsächliche 250er-Streuung sind es **1,28 sd**. „Deutlich innerhalb“ war zu stark.

Verwandt: §2.57 (χ=900 als Betriebspunkt), §2.59 (Threadzahl), §3.14 (die +170-Rücknahme).

---

### 2.63 BEV-Nebenverbraucher: 15 % Aufschlag, und die Kopplung an die Reichweite

`trägt` · Nutzerentscheidung 2026-09-08. **Annahme, keine Quelle.**

EMEP führt keine BEV-Nebenverbraucher- und keine BEV-Kaltstartparametrisierung — der BEV-Arm
stand damit bei **0**, während ein realer 10-Sitzer Kabinenheizung, Lüfter, Licht und
Steuergeräte aus derselben Batterie speist. Statt eines Sweeps ein Einzelwert
(Nutzerentscheidung, das Modell soll einfach bleiben): `aux_load_share_bev` = **0,15** des
Traktionsverbrauchs bei `ambient_temp_c` = 10 °C.

Einordnung: 0,15 von 9,2 kW Traktionsleistung = **1,38 kW** Dauerlast. Band bei 10 °C —
Wärmepumpe 0,3–0,75 kW, Widerstandsheizung 0,8–1,5 kW, Basis-Nebenverbraucher 0,3–0,5 kW.
1,38 kW ist die **Summe** und liegt in der oberen Hälfte; das rechtfertigt die
Türöffnungsfrequenz des DRT-Betriebs (9.148 Fahrten plus 892 Frachtstopps am Tag), die in einem
Pkw-Testzyklus nicht vorkommt. Deshalb ist die Größe als **Nebenverbraucher** benannt und nicht
als „Heizung": als reiner Wärmepumpen-Heizwert wäre 15 % bei 10 °C zu hoch.

Die Annahme wirkt **gegen** das BEV — die konservative Richtung, weil die übrigen
Vereinfachungen des Kanals (BEV-Kaltstart 0, keine Batterie-LCA) alle für das BEV wirken.

**Eingerechnet, nicht nur deklariert.** Ein deklarierter, aber nicht angewandter Aufschlag hätte
bedeutet, dass jede BEV-Zahl im Dokument bewusst 15 % zu niedrig ist — schlechter als eine
offengelegte Annahme.

⚠️ **Die Kopplung, die dabei fast durchgerutscht ist.** Der Aufschlag geht in `ENERGY_MJ`, nicht
erst in die CO₂e-Kette — also muss auch `ev_range_km_*` ihn tragen: der gemessene Verbrauch
steigt von 247,9 auf **285,1 Wh/km**, die Schwellen fallen von 282/347/456 auf
**245,5/301,7/396,4 km**. Hätte man nur den Verbrauch erhöht, stände eine *unbeheizte*
Reichweite gegen einen *beheizten* Verbrauch und die Machbarkeitsaussage wäre zu optimistisch
geblieben — der Tail wächst durch die Korrektur von 3 auf 9 Fahrzeuge (§3.12). Ein Test pinnt
die Kopplung fest (`test_range_thresholds_match_the_aux_inclusive_consumption`).

**Vereinfachung, offen deklariert:** der Aufschlag wird **je km** angesetzt, physikalisch ist der
Effekt **je Stunde**. Alle Arme liegen im Band 36–38 km/h, deshalb verschiebt das den
Armvergleich nicht — bei deutlich anderer Reisegeschwindigkeit wäre die Umrechnung neu zu
prüfen. Diesel bekommt keinen Gegenpart: dort ist Kabinenwärme Abwärme.

Verwandt: §2.55 (Netzintensität, Ladeverluste), §2.56 (die Schwellen), §3.12 (der Tail).

---

### 2.64 theta = 0,02: die Fracht wandert in den Abend, alle Pakete kommen an, und die Pax-Seite zahlt dafür

⚠️ **Nachtrag v2 (2026-11-24):** Von den 63 `budget_overrides_expiry` wurden 41 vom Splicer abgelehnt
(der Zähler zählte Versuche, nicht Erfolge; in v2 MOD-02 behoben). „Physisch, nicht regelbedingt“
gilt nur für Verfälle ohne Angebot: Bei 27–34 % aller Verfälle gab es ein Fahrzeug, nur zu spät
(Audit MOD-01, §2.90).

**Der Lauf.** `d1d_f130_d30_th02` — identisch zu `d1d_f130_d30_bud` bis auf **einen** Faktor:
`idleThreshold` 0,15 → 0,02. Gleicher Seed (1337), gleiche Flotte (130), gleiche Tourdauer
(3,0 h), gleiches Budget (selfref, k=5, h=0,15, lead=3600 s), gleicher Zustellschluss (21:00),
250 Iterationen. Er bestaetigt die Diagnose aus §2.61.

**Vollzustellung, und sie ist konvergiert, nicht gelost.** 54 von 54 Touren disponiert, 6.052 von
6.052 Paketen, `tours_expired_pending = 0`, `tours_rejected_at_splice = 0`, `delta_parcels = 0`.
Entscheidend fuer die Belastbarkeit: im Plateau 226–249 stehen **22 aufeinanderfolgende
Nullen** (nur it.226 und it.227 verlieren je eine Tour). Die Null bei it.250 ist damit der
konvergierte Zustand und kein gluecklicher Einzelzug — vor it.225, solange die Innovation
noch lief, schwankte der Wert zwischen 0 und 6 je Iteration.

**Der Effekt, den der Arm eigentlich zeigen sollte.** Die Fracht verlaesst die Vormittagsspitze
und fuellt das Abendtal (Fracht-Fahrzeugstunden, it.250):

| | Anker `d1d_dep7_f130_it250` | `th02` |
|---|---|---|
| vor 14:00 | 153,8 | **66,9** |
| 14:00–17:00 | 6,1 | 3,1 |
| ab 17:00 | **0,0** | **95,7** |

Punktuell: um 10:00 stehen 14,8 statt 33,0 Fahrzeuge auf Fracht, um 18–19 Uhr 30–31 statt null.
Der Anker faehrt nach 15:00 gar keine Fracht mehr.

**Der Preis, gegen den Anker bei identischer Zustellmenge** (Plateau-Mittel 226–249, damit
Einzeliterationen nicht taeuschen):

| | Anker | th02 | Δ |
|---|---|---|---|
| Pax-Fahrten (Spanne) | 8.973 (107) | 9.179 (131) | **+206** |
| Wartezeit ⌀ | 698,4 s | 710,0 s | **+11,6 s** |
| Ablehnungen ⌀ | 32,6 | 36,1 | **+3,5** |
| Fahrzeug-km (it.250) | 50.133 | 51.136 | **+1.003** |
| Touren (→ Depot-Trips) | 46 | 54 | **+17 %** |

Die +206 Fahrten liegen ueber der Plateau-Spanne von 131 und sind damit real; sie sind ein
Gleichgewichtseffekt der Modenwahl, keine Serviceverbesserung — die Wartezeit steigt
gleichzeitig. Ob dieser Tausch gut ist, ist eine Bewertungs- und keine Messfrage.

**Warum §2.61 recht behaelt.** Bei identischer Iteration verlor `bud3` (theta = 0,15) kumuliert
2.167 Touren bis it.182, `th02` 207 — Faktor 10. `budget_overrides_expiry` stieg von 4 auf 63:
der terminale Zweig der Rampe, der in `bud3` ueber 250 Iterationen praktisch nie feuerte, wird
mit gesenktem theta regelmaessig erreicht. theta war der bindende Riegel, nicht die Tourdauer und
nicht der Umschlagfehler aus §2.58.

**Die Restverfaelle vor dem Plateau waren physisch, nicht regelbedingt.** In it.195 (6 Verfaelle,
Sterbezeiten 17:15–17:43) lag die STAY-Spalte bei **1,0 bis 1,9 Fahrzeugen von 130**, bei 20–30
auf Fracht. Kein Gate hielt die Touren zurueck; es gab kein Fahrzeug. Genau einer der sechs ging
auf den Splicer zurueck. Mit abgeschalteter Innovation entspannt sich das von selbst.

**Was NICHT gezeigt ist, ausdruecklich.** (a) **n = 1.** Kein Seed-Faecher; die Plateau-Spanne
(107–196 Fahrten je nach Arm) misst Iterationsrauschen innerhalb EINES Seeds, nicht
Seed-Streuung. Der Vergleich mit dem Anker steht und faellt damit. (b) Der Vergleich
`th02` ↔ `bud3` bei den Pax-Zahlen ist **irrefuehrend** und wird hier bewusst nicht gefuehrt:
`bud3` laesst 41 % der Pakete liegen und hat deshalb mehr Kapazitaet fuer Passagiere frei. Nur
der Anker ist iso-service. (c) `chain_ratio_p90 = 1,1507` liegt jetzt **knapp ueber** dem
Bootstrap-Faktor `CHAIN_BOOTSTRAP_FACTOR = 1,15`, der aus `bud2` gemessen wurde. Hier hat das
nichts gekostet — der Faktor bindet nur vor der ersten Beobachtung einer Tour — aber der Wert
sitzt auf der Kante und gehoert beim naechsten Arm nachgeprueft. (d) `parcels_missed_overlay =
415` ist ein statistisches Not-at-home-Overlay aus dem Planbau, kein Zustellausfall dieses Arms;
es steht im Anker auf derselben 415. (e) **Der Anker und dieser Arm wurden von
VERSCHIEDENEN Codestaenden erzeugt.** `d1d_dep7_f130_it250` lief am 25.08.2026; seither haben
`9a37dd1`, `2ff5dbb` und `2200a89` Java angefasst, und `th02` lief auf dem JAR vom 06.09. Die
Pax-Differenz oben vergleicht damit streng genommen zwei Codestaende und nicht nur zwei
Konfigurationen. Die drei Commits sind 1c- bzw. Dashboard-seitig und sollten den 1d-Mobsim nicht
beruehren — **verifiziert ist das nicht**. Der Preis-Befund (c) wird erst durch einen Ankerlauf
auf dem aktuellen JAR belastbar. Dieser Vorbehalt wurde am 08.09. beim Aufsetzen des Seed-Faechers
gefunden, also NACH der ersten Fassung dieses Eintrags.

**Zurueckgezogen aus dem Verlauf dieser Untersuchung.** Ich hatte am 08.09. aus `it.250` allein
berichtet, die Ablehnungen seien gegenueber dem Anker „fast halbiert“ (18 gegen 33). Im
Plateau-Mittel sind sie **hoeher** (36,1 gegen 32,6). Bei zweistelligen Zaehlwerten ist eine
Einzeliteration Rauschen; nur das Plateau-Mittel zaehlt.

Verwandt: §2.58 (der Umschlagfehler), §2.60 (Taschenrechnung, notwendig aber nicht
hinreichend), §2.61 (theta als Riegel).

---

### 2.65 f140 ist bei 250 Iterationen NICHT iso-service — 1c ist überversorgt, nicht ineffizient

`trägt` · Baseline-Seed-Fächer abgeschlossen 2026-09-09 (`4 of 4 arms clean`, je ~10,7 h, alle
vier Populations-Hashes identisch `F76FE8A8…`). Beantwortet die Frage, die §2.62 offenlassen
musste, weil der Baseline-Wert dort n=1 war.

Jetzt n=5 gegen n=5 über **dieselben fünf Seeds**, alles außer dem Szenario gleich:

| Größe (1c − Baseline) | Δ gepaart | t (df=4, krit. 2,78) | |
|---|---|---|---|
| DRT-Fahrzeug-km | **+3.317 ± 892** | **8,31** | trennbar |
| Pax-Fahrten | **+166,4 ± 122,4** | **3,04** | trennbar |
| CO₂e wtw | +173,3 ± 251,8 kg | 1,54 | nicht trennbar |

**Der tragende Befund: f140 ist bei 250 Iterationen überversorgt.** 1c bedient 166 Fahrten mehr
als die Baseline, und das ist gesichert (gepaart t=3,04; als Zweistichprobe t=3,12 bei df=8 gegen
krit. 2,31). Bei 150 Iterationen war der Abstand −14,8 Fahrten (t=0,27) — die Kalibrierung
hängt also an der Iterationszahl, und f140 stammt aus dem 150er-Regime.

⚠️ **Daraus folgt NICHT, dass 1c ineffizienter ist.** Auf konsistenter Paketbasis (beide brutto)
emittiert die Baseline 0,9352 und 1c 0,9372 kg je Service — **+0,22 %**. Die Mehremission ist
nicht trennbar (t=1,54); trennbar sind nur die Mehr-km, und die entsprechen der größeren Flotte.
Pro Fahrzeug fährt 1c **weniger** (378 gegen 413 km). 1c ist größer, nicht schlechter.

**Was strukturell bleibt — unabhängig von jeder Kalibrierung:** die gesamte dedizierte
Frachtflotte sind 732 kg = 5,2 % des Systemtotals, gefahren mit 2,24 Paketen/km über 41 Touren
und 2.701,54 km. Das ist die **Obergrenze** dessen, was Cargo-Hitching je einsparen kann, und es
muss sie holen, ohne selbst km hinzuzufügen. Die Zerlegung geht auf: +3.317 km × 0,2704 kg/km =
+897 kg gegen −732 kg eingesparte Frachtflotte = **+165 kg vorhergesagt, +173 gemessen**.

**Elektrifizierung dreht das nicht.** Unter BEV liegt 1c mit +1,46 % sogar minimal ungünstiger
als unter Diesel (+1,23 %) — geprüft über alle fünf Seiten-Paare, nicht an einem Einzelpaar,
bei dem der Anker zufällig die höchste Baseline-Ziehung ist.

**Frachtseite der Baseline exakt seed-invariant:** 41 Touren, 2.701,54 km, Quote 1,000 in allen
fünf Läufen — jsprit hängt an seinem eigenen festen Seed, nicht am Mobsim-Seed.

Verwandt: §2.62 (der 1c-250er-Fächer), §3.14 (die +170-Rücknahme), §2.59 (Threadzahl).

### 2.66 Das Not-at-home-Overlay ist jetzt überall gestrichen — die Baseline stand 387 Pakete zu niedrig

`trägt` · 2026-09-10, auf Nachdruck des Users („das hatten wir jetzt schon 3x“ — zu Recht:
§2.21 stellte 2026-08-10 nur `delivery_rate` auf brutto um, §2.65 rechnete die Paketbasis von Hand
brutto, und der Code trug den Abzug weiter).

**Der Befund am Code, nicht an der Konvention.** `LmdCarrierBuilder` legt jeden Stopp mit voller
`capacityDemand` als jsprit-Service an und würfelt „missed“ **erst danach** — die Schleife
hängt nur eine Service-ID an eine Liste, sie kürzt oder entfernt keinen Job. Die Flotte plant
und fährt also **jedes** Paket. Das Overlay ist ein Etikett, kein Transportvorgang; im POC
existiert weder Rücktransport noch Packstation-Zustellung, und es gibt das Overlay nur im
Baseline-Arm (1c und 1d melden roh).

**Was das verzerrt hat.** Der Abzug lief nicht in einer Quote, sondern in einer **physischen**
Kennzahl und einem **Kostennenner**: `parcels_handled`, `parcels_per_vehicle_km` und
`freight_cost_per_parcel` standen auf 5.665 statt 6.052. Damit verglich sich die Baseline auf
genau der Achse, um die es im Szenarienvergleich geht, mit 6,4 % weniger Paketen als 1c.

**Der scheinbare Servicevorsprung von 1c war damit vollständig Artefakt — und das Vorzeichen
dreht sich.** Beide Arme haben dieselbe Nachfrage von 6.052 Paketen (`parcels_in_demand`).
1c f120 stellt davon 5.946 per DRT zu, 91 laufen (`parcels_walked`) und 15 bleiben am
Depot-Link liegen (`parcels_dropped_at_depot_link`) — also **6.037** beim Kunden. Die
Baseline stellt brutto **6.052** zu. Der Vergleich las vorher 5.665 gegen 6.037 und gab 1c
+372 Pakete Vorsprung; korrekt sind 6.052 gegen 6.037, also **15 Pakete Rückstand.** Der
Kostennenner verteilte zudem die Kosten aller gefahrenen Pakete auf einen Teil davon.

**Gestrichen 2026-09-10.** Basis ist jetzt durchgängig `parcels_total - parcels_unassigned`,
dieselbe wie bei `delivery_rate`; `unassigned` bleibt abgezogen, weil das ein echter
Zustellausfall ist (jsprit konnte den Job nicht vergeben). Betroffen: `extract_freight.py`
(Headline) und `extract_freight_provider.py` (Provider-Block, derselbe Geschwister-Defekt wie
2026-08-10).

Gemessen an `basew21_it250`, alle 164 KPIs des Laufs neu gerechnet — **genau drei bewegen sich:**

| KPI | vorher | nachher | |
|---|---|---|---|
| `parcels_handled` | 5.665 | **6.052** | +6,8 % |
| `parcels_per_vehicle_km` | 2,09695 | **2,2402** | +6,8 % |
| `cost_per_parcel` | 1,59857 | **1,49635 EUR** | −6,4 % |

Die 2,2402 bestätigen nebenbei §2.65 — dort war die Obergrenzen-Zerlegung bereits von Hand mit
2,24 Paketen/km gerechnet. Die €-Verschiebung ist **gewollt** und war der Grund, aus dem der
Abzug 2026-08-10 stehenblieb; sie macht die Kennzahl richtig, nicht falsch.

**Was bewusst bleibt.** `parcels_missed` und `delivery_rate_net_overlay` stehen weiter in der
KPI-Tabelle — sie sind eine Modellausgabe und dokumentieren, was gewürfelt wurde. Sie sind nur
keine Basis mehr für irgendeine physische oder monetäre Größe. Der
`Load_perVehicle`-Pfad (MATSims eigene `handledDemand`-Buchführung) ist unberührt; er kannte
das Overlay nie, greift aber bei service-basierten Carriern ohnehin nicht — jeder reale Lauf
nimmt den Fallback.

⚠️ **Alle vor dem 2026-09-10 erzeugten `kpis_long.csv` tragen die alte Basis.** Maschinell
unterscheidbar am `source`-Feld von `parcels_per_vehicle_km`: neu steht dort
`computed (gross: overlay NOT deducted)`, alt nur `computed`. Wer €/Paket oder Pakete/km über
Vintages hinweg vergleicht, mischt zwei Basen.

Verwandt: §2.21 (die halbe Umstellung von 2026-08-10), §2.65 (rechnete schon brutto).

---

### 2.67 Der Emissionskanal ist ein Kilometerzähler — und das Drei-Arm-Delta liegt unter dem Seed-Rauschen

`trägt` · gemessen 2026-09-08/10. Alle drei Arme durch **denselben** Extraktor gerechnet: Baseline
`b120rgs` (f120, Sim, 3 Seeds), 1c `d1c_f140_c900_i250` (f140, Sim, 5 Seeds), 1d
`d1d_dep7_f135_it250` (f135, Dev, 1 Lauf) — alle it250, Netz-Mittelpunkt, operative Zustellquote
1,0 (§2.66). Der Sim steht auf einem älteren HEAD; damit die Zahlen dieselbe Grenze tragen, lief der
aktuelle Analysecode aus `%TEMP%\kpicur` gegen die Sim-Läufe mit `build_kpis.py --out-dir`
(`ensure_caches` steigt bei vorhandenen Event-Caches aus, also **null Schreibzugriffe** in die
Run-Ordner — nachgezählt).

| Arm | Flotten-km | Diesel CO₂e kg | BEV mid kg | Δ BEV | Netz low–high |
|---|---:|---:|---:|---:|---:|
| Baseline, 3 Seeds | 52.231 | **14.124,1** [14.006,0–14.334,7] | 6.484,5 [6.427,9–6.581,4] | −54,1 % | 862–7.059 |
| 1c, 5 Seeds | 52.883 | **14.301,8** [14.109,7–14.472,9] | 6.579,2 [6.494,9–6.659,2] | −54,0 % | 875–7.163 |
| 1d f135, 1 Lauf | 51.009 | **13.794,6** | 6.347,8 | −54,0 % | 844–6.911 |

**Befund 1 — die Intensität ist über alle Arme flach.**

| Arm | g CO₂e/km | g NOₓ/km | g PM10/km |
|---|---:|---:|---:|
| Baseline | 270,415 | 0,08841 | 0,05890 |
| 1c | 270,441 | 0,08823 | 0,05894 |
| 1d f135 | 270,433 | 0,08836 | 0,05888 |
| 1d w1117 | 270,418 | 0,08817 | 0,05890 |
| 1d bud2 | 270,587 | 0,08811 | 0,05900 |
| 1d d30_bud | 270,616 | 0,08799 | 0,05899 |

CO₂e streut **0,07 %**, NOₓ 0,5 %, PM10 0,2 % — über Konzepte, die sich in Flottengröße
(120/130/135/140), Betriebsform und Frachtorganisation unterscheiden. Das Geschwindigkeitsprofil ist
damit praktisch armunabhängig, und **jede Emissionsdifferenz zwischen den Armen IST eine
Fahrleistungsdifferenz.** Der Kanal trägt gegenüber `drt_vehicle_km` keine eigene Information;
eigenständig sind nur zwei Schichten: der Kaltstart (0,4 % CO₂e, 2,4–2,7 % NOₓ) und die
BEV-/Netzebene. Für D-4 der Emissions-Checkliste heißt das: weitere Schadstoffe freizuschalten
erzeugt Spalten, keine Befunde. Die Nenner sind armgerecht — bei der Baseline fährt die LMD-Flotte
eigene 2.701,5 km, in 1d ist der Regime-Split rückstandsfrei (`drt_* + freight_modular_* == total_*`,
`extract_emissions.py:45`), die Frachtkilometer stecken also in denselben Flottenkilometern.

**Befund 2 — das 1d-Delta ist genau eine Seed-Breite groß.** Die Baseline-Seedspanne beträgt
**328,7 kg**; 1d liegt **329,5 kg** unter dem Baseline-Mittel, Verhältnis **1,002**. Und 1d hat
**keinen Seed-Fächer**. Das Vorzeichen ist plausibel (1d fährt 2,3 % weniger km), die Größe ist
nicht belegt. Für 1c überlappt das Band [14.109,7–14.472,9] das Baseline-Band [14.006,0–14.334,7]
— die +1,26 % sind nicht von Seed-Rauschen getrennt.

⚠️ **Ohne 1d-Seed-Fächer ist keine der beiden Emissionsdifferenzen zitierfähig.** Die −54 %
Elektrifizierung sind davon unberührt: sie sind ein Verhältnis aus Wirkungsgrad × Netzintensität ×
Ladeverlusten und hängen an keiner Route — in allen drei Armen −54,0/−54,1 %.

**Befund 3 — die Budget-Arme sind emissionsseitig nicht vergleichbar.** `d1d_f130_bud2` erreicht
Zustellquote 0,601, `d1d_f130_d30_bud` 0,587, `d1d_f130_w1117` 0,947. w1117 sieht mit −5,4 % gegen
die Baseline am besten aus und lässt 5,3 % der Pakete liegen; die Budget-Arme liegen bei ~40 %
Ausfall (16 bzw. 20 Touren `expired_pending`). Weniger Arbeit, weniger Emissionen — das ist kein
Vorteil. Emissionsseitig vergleichbar ist nur, was Quote 1,0 erreicht.

**Befund 4 — Dev und Sim liefern bitidentische Läufe.** `basew21_it250` (Dev) und `b120rgs` Seed
1337 (Sim) stimmen in allen verglichenen KPIs auf jede Stelle überein: CO₂e 14.334,7 kg, Fahrten
9.143, Fahrzeug-km 50.312, Pakete 6.052, Touren 41. Der Baseline-Fächer hat damit faktisch **vier**
Seeds; das „s" im Tag `b120rgs` markiert die Maschine, nicht eine Konfiguration.

⚠️ **Vintage-Regel für den Emissionskanal.** Emissionen entstehen **nachgelagert**
(`build_kpis.py` → `extract_emissions.py`), nicht im MATSim-Lauf; im Java-Code gibt es kein
Emissionsmodell. Ein Lauf trägt deshalb nicht seinen eigenen Stand, sondern den des Codes zum
Zeitpunkt seines **KPI-Builds**. Gefunden am 08.09.: die drei neuen 1d-Arme standen auf
bev/diesel = 0,400 statt 0,4605, also **15 % zu niedrig auf der BEV-Seite** — der
Nebenverbraucher-Aufschlag (§2.63) war erst nach ihrem Build entstanden. Erkennbar ohne
Datumsvergleich am Verhältnis selbst, weil es ohne Aufschlag armunabhängig 0,400 ist. Damit ist das
der dritte Vintage-Fall in vier Tagen, neben dem JAR-Vintage (§2.64e) und der Paketbasis (§2.66).

Verwandt: §2.55 (die BEV-Korrekturkette), §2.63 (Nebenverbraucher), §2.66 (Paketbasis),
§3.12 (die Reichweitenklammer), §2.62/§2.65 (die Iso-Service-Frage hinter den Flottengrößen).

### 2.68 Die 1c-Flottenkurve: Iso-Service liegt bei 138, und dort ist der Emissionsabstand null

`trägt` · beide Fächer abgeschlossen 2026-09-12 08:44. Acht Läufe, Seeds 1337/1338, Flotten
120/130/140/150, χ=900, 250 Iterationen, Sim; f140 zusätzlich mit n=5. Beantwortet, was §2.65
offenlassen musste: dort war f140 als überversorgt erkannt, aber der richtige Punkt unbekannt.

| Flotte | Fahrten | CO₂e wtw [kg] | DRT-km | Grenzertrag ab Vorpunkt |
|---|---:|---:|---:|---|
| 120 | 7.952,0 | 12.690,6 | 46.901 | — |
| 130 | 8.537,5 | 13.522,7 | 50.039 | 58,6 Fahrten/Fzg · 5,36 km je Grenzfahrt |
| 140 | 9.222,6 | 14.301,8 | 52.883 | 68,5 Fahrten/Fzg · 4,15 km je Grenzfahrt |
| 150 | 9.528,5 | 14.852,9 | 55.023 | **30,6** Fahrten/Fzg · 7,00 km je Grenzfahrt |

**Der tragende Befund.** Für die Baseline-Fahrtenzahl 9.056,2 ± 101,9 liegt 1c bei **Flotte
≈ 138** und emittiert dort **14.112,6 kg gegen 14.128,5 kg — −15,9 kg, 0,10 sd** (1c-Laufrauschen
gepoolt sd = 123,3 kg, 7 df; Baseline 160,2 kg). **Bei gleichem Service sind die beiden Konzepte
emissionsneutral.** Das ist keine Aussage „Unterschied nicht trennbar bei großer Unsicherheit“,
sondern ein Abstand von einem Zehntel einer Standardabweichung. Der kalibrierte Punkt f140 lag
bei 250 Iterationen rund **zwei Fahrzeuge zu hoch**.

**Sättigung oberhalb f140.** Der Grenzertrag bricht von 68,5 auf 30,6 Fahrten je Fahrzeug ein,
die km je Grenzfahrt steigen von 4,15 auf 7,00. Der günstigste Bereich ist 130–140. Die Kurve ist
auf der Fahrtenachse also nicht monoton konkav, sondern U-förmig im Grenzaufwand — das war am
Einzelseed sichtbar, hielt aber erst auf den Mitteln als Befund.

⚠️ **Der Seed-Versatz ist nicht konstant und wechselt das Vorzeichen** (s1338 − s1337):
f120 +74 Fahrten / +124,6 kg · f130 −61 / −15,1 · f140 +134 / +131,0 · f150 −61 / +134,7. Eine
Ankerkorrektur einzelner Punkte auf einen gemeinsamen Seed ist damit **nicht zulässig** — nur
die Mittel je Flottengröße tragen. Zwei Zwischenstände dieser Kampagne, die auf einem
konstanten Versatz beruhten (−138 kg roh, +17 kg „korrigiert“), sind damit gegenstandslos.

**Nebenbefund, unabhängige Stütze für §2.67.** Die Emissionsintensität liegt über alle acht
Läufe bei **270,2–270,7 g/km** — über 30 Fahrzeuge Flottenspanne und zwei Seeds. Der Kanal ist
ein reiner Kilometerzähler; die Streuung entsteht in der Mobsim, nicht im Emissionsmodell.

**Paketkanal flotteninvariant:** 5.946 per DRT + 91 gelaufen in **allen acht** Läufen, auf die
Einheit. Flottengröße kauft ausschließlich Personenfahrten. 1c stellt damit 6.037 der 6.052
Pakete beim Kunden zu (15 bleiben am Depot-Link), die Baseline 6.052 (§2.66).

Verwandt: §2.65 (die Überversorgung), §2.66 (Paketbasis), §2.67 (Emissionskanal).

**Nachtrag 2026-09-21 — n=3 je Punkt (f140 n=5), Kurve bis f100 verlängert.** Dritter Seed 1339 für
f100–f130 und f150, Sim, 18.–20.09. (Plan-A-Fächer, `docs/superpowers/plans/2026-09-18-seed-fan-completion-runplan.md`);
Laufliste in PAPER-RUNS.

| Flotte | n | Fahrten | CO₂e wtw [kg] | DRT-km | Fahrten/Fzg · km je Grenzfahrt ab Vorpunkt |
|---|---:|---:|---:|---:|---|
| 100 ⚠️ | 3 | 6.700,7 ± 72,1 | 11.007,5 ± 140,9 | 40.666 | — |
| 110 | 3 | 7.325,0 ± 40,0 | 11.899,4 ± 73,5 | 43.969 | 62,4 · 5,29 |
| 120 | 3 | 7.923,7 ± 61,5 | 12.679,1 ± 65,4 | 46.869 | 59,9 · 4,84 |
| 130 | 3 | 8.598,0 ± 109,1 | 13.567,5 ± 78,0 | 50.171 | 67,4 · 4,90 |
| 140 | 5 | 9.222,6 ± 62,1 | 14.301,8 ± 149,6 | 52.883 | 62,5 · 4,34 |
| 150 | 3 | 9.538,7 ± 35,2 | 14.826,7 ± 81,1 | 54.896 | **31,6 · 6,37** |

- **Iso-Service bleibt bei ≈137 (137,3):** dort 14.106,2 kg gegen 14.128,5 kg = **−22,3 kg, 0,2 sd**
  (1c-Laufrauschen gepoolt jetzt 111,5 kg bei 14 df). Der Befund „bei gleichem Service emissionsneutral“
  steht mit n=3 unverändert.
- **Die Sättigung oberhalb f140 bleibt, aber schwächer:** 62,5 → 31,6 Fahrten je Fahrzeug, 4,34 → 6,37 km
  je Grenzfahrt (bei n=2 waren es 68,5 → 30,6 und 4,15 → 7,00). Der günstigste Bereich ist weiter 130–140.
  Die U-Form im Grenzaufwand ist ein Befund der Mittel, nicht eines Seeds.
- **Seed-Versatz wechselt auch mit dem dritten Seed das Vorzeichen** — s1339 liegt bei f110 und f120 unter
  s1337 (−79 / −48 Fahrten), bei f130 darüber (+151). Die Sperre gegen Ankerkorrektur einzelner Punkte gilt.
- **f100 liegt in allen drei Seeds unter der Zustellkante** (5.789 / 5.626 / 5.912 per DRT), f110 stellt in
  allen dreien 5.946 + 91 zu. Die Kante zwischen 100 und 110 ist damit reproduziert; die f100-Zeile ist als
  Emissionspunkt gesperrt (§2.67-Regel) und steht nur der Vollständigkeit halber in der Tabelle.
- Emissionsintensität aller 16 Läufe 270,0–270,9 g/km — der Kilometerzähler (§2.67) hält auch hier.

---

---

### 2.69 Elektrifizierung am Iso-Service-Punkt: die Klammer, und zwei Instrumentenfehler auf dem Weg

`trägt` · 2026-09-13, `analysis/paper-figures/emissions-services/charging_feasibility.py`, 13 Läufe
(S1 f120 n=5 · S2 f140 n=5 · S3 f130 n=3), alle mit **einem** Codestand gerechnet.

**Die Klammer.** Zwei Zahlen je Arm, keine allein zitierfähig. Untergrenze = Anteil der
Fahrzeugtage, deren Tagesstrecke die Reichweite übersteigt (annahmefrei — die Energie hängt nicht
von der Tagesanordnung ab). Obergrenze = Anteil, der selbst dann strandet, wenn **jeder** Halt
≥ W min die Batterie **voll** lädt. Mittel über die Seeds, Seed-Spanne in Klammern, Mercedes
eSprinter 113 kWh (396,4 km):

| | braucht ≥1 Zwischenladung | strandet trotz Vollladen ≥20 min | ≥40 min | ≥60 min |
|---|---|---|---|---|
| S1 Baseline f120 | 68,9 % [66,7–72,5] | 14,2 % [10,1–17,5] | 31,2 % | 45,1 % |
| S2 1c f140 | 43,1 % [37,9–47,1] | 5,4 % [2,1–9,3] | 16,0 % | 25,3 % |
| S3 1d f130 | 55,6 % [52,3–61,5] | 12,1 % [8,5–14,6] | 25,4 % | 36,2 % |

Median-Fahrzeugtag 429,7 / 385,6 / 409,2 km. Die **41 LMD-Vans der Baseline sind bei jeder der
drei Batterien zu 0 % betroffen** (Median 57,0 km, Max 124,5 km) — das Reichweitenproblem sitzt
vollständig im DRT-Fahrzeugtag, nicht in der Zustellung. Ebenso die 1d-Kapseltouren (Max 96 km).

**Instrumentenfehler 1 — die ausgelieferte KPI teilt den 1d-Fahrzeugtag in zwei Fahrzeuge.**
`ev_range_exceed_drt_*` vergleicht die Reichweite gegen die **Passagier**-Kilometer eines
Fahrzeugs; dessen Frachtregime-Kilometer stehen als eigener Posten unter `freight_modular` und
gehen in den Vergleich nicht ein. Die Batterie kennt kein Regime. Gemessen bei S3 f130:
**51,8 % → 55,6 %** (+3,8 pp). Betroffen ist ausschließlich der 1d-Arm und ausschließlich die
Tageskennzahl — `drive_block_*` läuft laut `_blocks_from_seq` bewusst über beide Regime und ist
korrekt. Der KPI-Kanal wurde **nicht** angefasst (laufende Kampagne); der Papierpfad rechnet die
Summe. **Behoben 2026-09-29:** `_range_rows` summiert je Fahrzeug Pax- und Kapsel-km, die
Quellenangabe der Zeile sagt das („pax + capsule km of the same vehicle“) und ist zugleich der
Vintage-Stempel. `--verify` liest ihn und prüft neue Dateien gegen den Tageswert, alte weiter
gegen die Regime-Trennung. Die lokal neu gebauten 1d-Läufe tragen damit dieselbe Zahl wie dieses
Modul; Läufe auf den Rechenmaschinen erst nach ihrem Neubau.

**Instrumentenfehler 2 — zwei Vintages im selben Tabellensatz.** Die zehn S1/S2-Läufe sind auf dem
Sim-PC KPI-gebaut, der für den Hannover-Sweep auf altem HEAD steht: sie tragen die Schwellen
150/200/250 km und keinen Nebenverbraucher-Aufschlag (bev/diesel 0,348), die Dev-Läufe
245,5/301,7/396,4 und 0,459. Ein Neubau war lokal unmöglich — die zehn Läufe liegen hier nur als
beschnittene Kopien ohne `output_trips`/`output_legs`/`output_plans`. Deshalb das eigene Modul auf
Events + Netz, das alle 13 Läufe mit einem Stand rechnet.

**Die Kontrolle ist stärker als die Neuzahlen.** `--verify` rechnet zuerst nach, was auf der Platte
steht — für den Tageswert **absichtlich in der Regime-Trennung**, weil das die veröffentlichte
Konvention ist — und bricht bei jeder Abweichung ab. **16/16 Schlüssel reproduzieren in allen 13
Läufen**, über beide Vintages (Schwellen aus den Schlüsselnamen der geprüften Datei, nicht aus dem
heutigen Supplement). Verglichen wird auf `{:.6g}`, der Schreibgenauigkeit von `kpi_writer.py:13`,
statt auf einer selbstgewählten Toleranz. Unabhängige Gegenprobe: der Baseline-Seed 1337 liefert
**72,5 % / 17,5 %** — exakt die Zahlen aus §3.12, die dort anders gemessen worden waren.

**Die beiden Instrumente sind dieselbe Messung.** §3.12 stellt Energie je Fahrzeugtag gegen
Batteriekapazität, dieses Modul km gegen Reichweite. Über 9 Zellen (3 Seeds × 3 Batterien, 1d f130)
stimmen sie in 7 exakt überein und weichen in 2 um **ein Fahrzeug** (0,8 pp) ab: der
Flottenmittelverbrauch liegt bei 284,8 Wh/km gegen die 285,1 im Supplement. Daher auch 43,1 %
hier gegen 42,7 % in §3.12 für 1c — kein Widerspruch, ein Fahrzeug auf einem Seed.

⚠️ **S2 ist an einem überversorgten Punkt gemessen.** §2.68 verortet den 1c-Iso-Service bei
f≈138; f140 ist rund zwei Fahrzeuge zu hoch. Mehr Fahrzeuge heißt weniger km je Fahrzeugtag, also
ist **43,1 % eine Untergrenze** für S2 am echten Iso-Service-Punkt. Die Größe des Versatzes ist
**nicht gemessen**: 1c liegt lokal nur bei f140 vor, f130/f150 stehen auf dem Sim. S1 und S3 sind
davon nicht berührt.

⚠️ **Die Obergrenze ist extrem optimistisch und darf nie allein zitiert werden.** 113 kWh in ein
20-min-Fenster sind 339 kW am Bordstein; eine Depot-Wallbox liefert dort 3,67 kWh (11 kW) bzw.
7,33 kWh (22 kW), also 15 bzw. 30 km. Die belastbare Fassung nennt beide Zahlen (§3.12).

Verwandt: §3.12 (die Vorfassung auf f135 und die zurückgezogene Bindungs-Aussage), §2.63
(Nebenverbraucher), §2.68 (f138), §2.67 (Kilometerzähler).

---

### 2.70 CO₂e je Paket und je Fahrgast: der Nenner war das Overlay, und der Armvergleich hängt an einer Konvention

`trägt` · 2026-09-13, `analysis/paper-figures/emissions-services/per_unit_emissions.py`, dieselben
13 Läufe wie §2.69 (S1 f120 n=5 · S2 f140 n=5 · S3 f130 n=3). Löst die Einzellauf-Zahlen vom
Juli-Artifact ab, von denen **alle drei** sich bewegt haben.

**Was am Artifact falsch war.** Drei unabhängige Fehler, die ersten beiden in derselben Richtung:

| | Artifact | jetzt | Ursache |
|---|---|---|---|
| Baseline-Paketnenner | 5.656 | **6.042** | `parcels_handled` = das am 10.09. zurückgezogene Not-at-home-Overlay (§2.66) |
| 1d-Arm | f135 | **f130** | f135 ist nicht der Iso-Service-Punkt; die Modularfracht emittiert bei f130 20,2 % mehr |
| Baseline-Kernzone | 6.755 kg | **6.860 kg** | älter als `spatial_emissions.py`, lag 1,53 % neben dem reconciled Zonentotal |

**Die Emissionsseite selbst war unverändert** — b120rgs 13.602,3 DRT + 732,45 LMD = 14.334,7 kg
reproduziert auf die Nachkommastelle. Der Fehler saß ausschließlich in Nennern und Zonenaufteilung.

**Die Zahlen.** g CO₂e je Einheit, Mittel [Seed-Spanne], Betriebskern 22,86 km²:

| | Pakete Kern | Pakete Umland | S/U | Fahrgäste Kern | Fahrgäste Umland |
|---|---|---|---|---|---|
| S1 f120 | 72,5 | 227,5 | 3,14× | 1.377 [1.368–1.387] | 1.593 |
| S2 f140 | 1,2 *(Masse)* · 55,5 *(Einheiten)* | 2,7 · — | 2,28× | 1.439 [1.421–1.460] | 1.674 |
| S3 f130 | 32,7 [31,3–33,9] | 129,5 | 3,96× | 1.376 [1.372–1.382] | 1.578 |

**Je Fahrgast sind die drei Arme eine Zahl** — 1,0 % Spanne im Kern — und das ist der belastbare
Befund der Tabelle: Fracht mitzunehmen macht die Fahrgastfahrt nicht schmutziger. Er ist zudem
flotteninvariant (f135→f130 bewegt 1d um −0,2 %).

⚠️ **Je Paket sind die drei Arme NICHT dasselbe Maß.** S1 (eigene Vans) und S3 (restfreier
Regimesplit) teilen **physisch**, S2 teilt per **Konvention** — dort trägt ein Kilometer beides.
Die drei im Code vorhandenen Konventionen spannen hier Faktor 47 (Kern | Umland): Masse 1,2 | 2,7 g,
Slots 22,7 | 51,8 g, Einheiten 55,5 | 127,1 g. **Der Zonenkontrast hängt aber NICHT an der
Konvention** — S/U ist auf allen dreien 2,28–2,29×. Die Wahl bewegt das *Niveau* von 1c und lässt
seine räumliche Struktur unberührt; zitierfähig ist damit der Kontrast, kaveatpflichtig das Niveau. Der ausgelieferte KPI-Kanal rechnet Masse. Wer die
1,2 g gegen S1s gemessene 72,5 g hält, vergleicht eine Konvention mit einer Messung. Alle drei
stehen in `per_unit_runs.csv`, die Anteile werden **je Zone** gemessen, nicht flottenweit —
ein globaler Anteil machte den Zonenkontrast zur Tautologie aus Emissions- mal Paketkontrast.

⚠️ **Der Frachtvorsprung gegenüber S1 ist überwiegend Konsolidierung, nicht Integration** —
3.123 providergebundene Halte gegen 892 bezirkskonsolidierte bei identisch 6.052 Paketen. Ein
konsolidierter konventioneller Zusteller hätte denselben Vorteil ohne jedes DRT. Sauber ist nur
**S2 gegen S3**. (Unverändert aus dem Artifact übernommen; der Kontrollarm fehlt weiter, M12.)

**Zwei Guards, und beide haben je einen echten Fehler gefangen** — keiner davon wäre am Ergebnis
aufgefallen:
1. *Die Paketpartition muss 4.323 / 1.719 / 10 reproduzieren.* Ein `<service>` im Carrier-Plan ist
   ein **Halt, kein Paket**: 3.123 Services tragen 6.052 Pakete. Ungewichtet gezählt wäre jede
   Je-Paket-Zahl um Faktor 1,94 zu groß gewesen — und hätte plausibel ausgesehen.
2. *Der Pax/Fracht-Split darf die Zonentotale nur TEILEN, nie ändern.* Die **Kilometer** sind linear
   und werden exakt geprüft; sie fanden den zweiten Fehler (km wurden nur gebucht, wenn eine
   Emission berechenbar war → 0,65 % der X-Zone verschwanden). CO₂e ist **nicht** linear: der
   Regimesplit wertet die Geschwindigkeitskurve zweimal aus. Deshalb gegen die **Laufsumme**
   geschrankt (2·10⁻⁴) statt gegen die winzige Zone. Gemessen: exakt 0 bei S1 und S2, die keinen
   Regimesplit haben, maximal 0,0026 % bei S3.

**Bestätigt statt widerlegt:** die Allokationsanteile des Artifacts (Einheiten 3,24 %, Slots
1,32 % flottenweit) reproduzieren auf die zweite Stelle. Der KPI `alloc_share_parcels_slots`
= 20,6 % ist **keine** Gegenaussage — er ist eine reine **Kopfzahl-Quote** (Pakete/2,5 gegen
Fahrgäste), während Masse, Slots und Einheiten hier alle auf kg·km-artiger Basis stehen. Zwei
verschiedene Größen mit ähnlichem Namen.

Verwandt: §2.66 (das Overlay), §2.69 (dieselben Iso-Service-Punkte), §2.67 (Kilometerzähler),
§4.2 (der fehlende DOF-Kontrollarm).

### 2.71 Die drei Umweltindikatoren stehen auf ZWEI Systemgrenzen, nicht auf einer

`trägt` · 2026-09-14, aus einem Review-Einwand des Nutzers, im Code verifiziert.

**Der Befund.** Die einzigen Vorketten-Faktoren im gesamten Faktorensatz sind CO₂e-Faktoren:
`wtt_co2e_g_per_mj_diesel` und `grid_co2e_g_per_mj_{low,mid,high}`. Es gibt **kein** Vorketten-NOx
und **kein** Vorketten-PM — weder für Diesel (Raffinerie) noch für Strom (Kraftwerk).

| Indikator | Diesel | BEV | Grenze |
|---|---|---|---|
| CO₂e | TTW + WTT | Netzstrom inkl. Vorketten | **well-to-wheel** |
| NOx | Auspuff (EMEP Tier 3) | 0 | **vehicle operation** |
| PM10 | Auspuff + Abrieb | 0 + Abrieb | **vehicle operation** |

`assumptions-table.tex` behauptete bis heute in **einer** Zeile „System boundary: well-to-wheel +
non-exhaust" für alle Indikatoren — das ist genau die Gleichsetzung, die eine mit
„environmental impacts" überschriebene Tabelle suggeriert. Zeile ist in zwei aufgeteilt.

**Das ist ein Etikettenfehler, keine Modelllücke.** Die Betriebsgrenze für Luftschadstoffe *ist*
die EMEP/EEA-Konvention; das Guidebook ist so gebaut und führt für diese Spezies keine
Vorkettenfaktoren. Sauber, sobald es dasteht.

⚠️ **Tragend ist es an genau einer Zahl: den −100 % NOx des BEV-Arms — und dort kippt das
Vorzeichen.** Gemessen mit dem echten Faktor (UBA-Tabelle, Spalte 2021, **0,374 g/kWh**) statt
mit meinem ersten Überschlag: bei ~16.000 kWh netzseitig je Tag entstehen **5.982 g** am
Kraftwerk gegen **4.620 g** Diesel-Auspuff — also **+29 % statt −100 %**. Alle drei Arme liegen
bei +29 bis +30 %.

*Mein erster Überschlag (0,10–0,20 g/kWh ⇒ −65 bis −31 %) war um den Faktor 2–4 zu niedrig
angesetzt und ist damit gegenstandslos — ich hatte eine Größenordnung geraten, statt die
publizierte Tabelle zu holen. Die Richtung der Aussage hat sich dadurch umgekehrt.*

**Der Mechanismus.** Unser Euro-7-SCR-Diesel liegt bei **0,0884 g NOx/km**, der Strom bei
0,374 g/kWh und 0,3061 kWh/km netzseitig bei **0,1144 g/km**. Ein moderner SCR-Diesel ist je
Kilometer sauberer als der deutsche Strommix von 2021 — nicht weil der Diesel gut wäre, sondern
weil NOx am Fahrzeug seit Euro 6d/7 drastisch gefallen ist, während Kohle im Mix 2021 noch
groß war. Zum Vergleich der älteren Spalten: 2000 (0,490) gäbe +70 %, 1990 (1,055) +265 %.

**PM10 ist dagegen robust**, wie vermutet: Kraftwerks-PM10 (0,009 g/kWh) sind 144 g gegen
1.792 g Abrieb, die −41,8 % werden zu **−37 %**. CO₂e ist gar nicht betroffen.

**Gegenprobe der Quelle gegen unseren eigenen Faktorensatz:** die UBA-Tabelle nennt für 2021
418 g CO₂e/kWh *direkt*; unser Satz führt 442 g/kWh *mit Vorketten* für 2023 und 54 g/kWh
Vorketten allein ⇒ 388 g direkt für 2023. 418 (2021) → 388 (2023) ist fallend und konsistent.
Die beiden UBA-Quellen widersprechen sich nicht.

⚠️ **Zweiter Einwand des Nutzers, 2026-09-14 — und er sitzt: die Sensitivität ist EINSEITIG.**
Sie belastet den Strom mit dem Kraftwerk, lässt dem Diesel aber Rohölförderung, Tankertransport,
Raffinerie und Verteilung geschenkt. Ich habe die Asymmetrie beim Reparieren **gespiegelt statt
behoben**. Es gibt drei konsistente Zuschnitte:

| | Diesel | BEV | |
|---|---|---|---|
| A | Betrieb | Betrieb | die publizierten Tabellen — symmetrisch, BEV-Null ist Grenzartefakt |
| B | Betrieb + Vorkette | Betrieb + Kraftwerk | **der faire Vergleich** |
| C | Betrieb | Betrieb + Kraftwerk | **diese Sensitivität** |

Die **+29 % sind C und damit eine OBERGRENZE des Nachteils, kein Schätzwert.**

**Was ohne zweiten Faktorensatz trotzdem exakt geht: die Frage umdrehen.** Die Schwelle folgt
allein aus unseren Läufen — Lücke geteilt durch unseren eigenen Kraftstoffverbrauch:

| Arm | MJ Diesel/Tag | Lücke | Break-even Vorkette | je Liter | Anteil am Auspuff |
|---|---|---|---|---|---|
| S1 f120 | 149.840 | 1.362 g | **0,0091 g NOx/MJ** | 0,323 g/l | **29 %** |
| S2 f140 | 151.684 | 1.398 g | 0,0092 | 0,328 g/l | 30 % |
| S3 f130 | 147.326 | 1.361 g | 0,0092 | 0,328 g/l | 30 % |

Die Anteilsform ist die brauchbare: **das +29 % verschwindet genau dann, wenn die
Kraftstoffvorkette mehr als 29 % dessen emittiert, was der Auspuff emittiert.** Arithmetisch
identisch mit der berichteten Prozentzahl, als *Aussage* aber gegen Literatur prüfbar — während
die Prozentzahl allein dazu einlädt, als Ergebnis gelesen zu werden. Und sie veraltet nicht, wenn
ein besserer Vorkettenfaktor kommt. Implementiert als `break_even()`, im Ausdruck des Skripts.

⚠️ **Eine Zahl für die Dieselvorkette wird hier bewusst NICHT geschätzt.** Genau diese Schätzung
hat oben, auf der Stromseite, um Faktor 2–4 danebengelegen und das Vorzeichen invertiert. Zu
holen aus ecoinvent (`diesel, low-sulfur, market for`) oder ProBas. Qualitativ lässt sich nur
sagen: unser Euro-7-SCR-Auspuff liegt nahe der regulatorischen Untergrenze, der *Anteil* der
Vorkette ist damit historisch maximal — ein Argument, die Schwelle zu **messen**, keines, sie
anzunehmen.

**Teilmessung 2026-09-14 (Nutzer lieferte beide Quellen).** Gegen die Schwelle 0,0091 g/MJ:

*Weg A — EMEP/EEA, gleiche Quellenfamilie.* Zwei Kettenglieder, beide Tier 1 je Mg Rohöl:
1.A.1.b Raffinerie-Feuerung (Tab. 4-2) 0,2218 + 1.B.2.a.iv diffus (Tab. 3-1) 0,0350 =
**0,2568 kg NOx/Mg Rohöl**. Bei 42,3 MJ/kg (IPCC-Default) und 93 % Energieausbeute:

| | g NOx/MJ Diesel | Anteil an der Schwelle |
|---|---|---|
| untere CI | 0,0037 | 41 % |
| **Zentralwert** | **0,0065** | **72 %** |
| obere CI | 0,0096 | **106 %** |

⚠️ Das ist eine **Untergrenze**: Rohölförderung (1.B.2.a.i) und Seetransport (1.A.3.d) fehlen.
Der Auszug führt für beide kein NOx, und sie wären keine Nachschlage-, sondern eine
Modellierungsaufgabe (Mg × km × Schiffsverbrauch). **Zwei von vier Gliedern erreichen 72 %, die
obere CI allein reißt die Schwelle.** Die Richtung steht damit; das Vorzeichen ist *nicht*
bewiesen. Implementiert als `diesel_upstream_emep()`, Rohdaten unter
`emissions-services/data/emep_upstream_1a1b_1b2a.csv`.

*Weg B — ProBas `Diesel-Mix-DE-2030 (inkl. Biokraftstoffe)`: **verworfen**.* Er gäbe 36,3 kg
NOx/TJ = 0,0363 g/MJ = 399 % der Schwelle, und die Zahl ist **intern konsistent**
(0,7·36,3 + 26,1 + 1,88·0,226 = 51,9 kg SO₂-Äq = exakt die ausgewiesene Versauerung, also kein
Tippfehler). Ausschlussgrund ist trotzdem eindeutig: **37 % Biomasse-Input** (370.000 von
1.000.000 MJ). Der Beleg steckt im Datensatz selbst — seine **9,87 g CO₂e/MJ gegen unsere
fossilen 18,9** (nur 52 %, weil biogenes CO₂ ungezählt bleibt) zeigen, dass das kein fossiler
Dieselstrang ist. Dazu Referenzjahr 2030, Projekt renewbility II (2012), GEMIS-Handbücher
1995–2004, und doppelt konvertiert (GEMIS → ILCD → ProBas2). **Gesucht ist stattdessen ein
ProBas-Datensatz für fossilen Diesel OHNE Bio-Anteil mit gegenwartsnahem Bezugsjahr** — der
lieferte die Vollkette in einer Zahl.

*Robust ist schon jetzt PM10:* die Vorkette trägt 53 g (EMEP) bis 785 g (ProBas) auf die
**Diesel**seite. Beides vergrößert den BEV-Vorteil; die −37 % sind nach unten sicher.

**Abschluss noch am 2026-09-14: der Nutzer fand den passenden ProBas-Datensatz.**
`Diesel-Mix-DE-2020 (inkl. Biokraftstoffe) – Szenario`, **UUID fd182012-1e39-48da-bc2a-03acb869bf1b**,
Datensatztyp **LCI result**. ⚠️ Ein Geschwisterdatensatz mit *identischem Namen* (UUID 64be43ea)
ist ein **Unit process** und führt gar keine Emissionen — **am Typ unterscheiden, nicht am Titel.**

Je 1 TJ Diesel: **NOx 30,8 kg** (= 0,0308 g/MJ, **338 % der Schwelle**), PM10 4,49 kg.
Reine Bereitstellung, keine Verbrennung — belegt durch die eigenen 10,7 g CO₂e/MJ gegen ein
WTW von 93,1, also **keine Doppelzählung** mit unserem EMEP-Auspuff. Zwei unabhängige interne
Proben gehen exakt auf: Versauerung 0,7·30,8 + 25,9 + 1,88·16,1 = **77,7** (ausgewiesen 77,7),
THG 8.305 + 28·18,3 + 265·6,99 = **10.670** (ausgewiesen 10.705).

**Damit ist das +29 % widerlegt.** Mit beiden Ketten, soweit publizierte Faktoren reichen:

| S1 f120 | Auspuff | + Vorkette | = Diesel | BEV Kraftwerk | |
|---|---|---|---|---|---|
| NOx | 4.620 g | 4.615 g | **9.236 g** | **5.982 g** | **−35 %** |
| PM10 | | | 3.751 g | 1.936 g | −48 % |

S2 und S3 liegen bei −35 % beziehungsweise −35 %. PM10 verbessert sich von −37 % auf −48 %.

⚠️ **Die Bio-Frage trägt den Befund NICHT.** 16 % Bio → 30,8 kg, 37 % Bio → 36,3 kg;
Zwei-Punkt-Extrapolation auf 0 % Bio ergibt 0,0266 g/MJ, weiterhin **292 %** der Schwelle. Die
Vorketten-NOx stammt also überwiegend aus Förderung, Seetransport und Raffinerie — konsistent
mit dem EMEP-Weg, der allein für die Raffinerie schon 72 % erreichte.

⚠️ **Methodische Grenze — nicht mit unserem Faktorensatz mischen.** ProBas/GEMIS rechnet mit
Systemerweiterung und Koppelprodukt-Gutschriften; sein THG von 10,7 g CO₂e/MJ liegt deutlich
unter unseren 18,9, und das ist **nicht nur der Bio-Anteil**: sein rein **fossiles** CO₂ ist
8,3 g/MJ, wo JEC ~15–16 impliziert. Taugt für Richtung und Größenordnung, nicht als Zahl in
derselben Tabelle wie die EMEP/JEC-Werte.

⚠️ **Die Asymmetrie ist jetzt UMGEDREHT, nicht beseitigt.** Dem BEV fehlt weiterhin die
Brennstoffvorkette seiner Kraftwerke (Kohleförderung, Gasgewinnung) — die UBA-Tabelle ist reine
Direkterzeugung. Schwelle dafür, analog gerechnet: sie müsste **54 % des Schornsteins** erreichen,
um den Vorteil zu tilgen.

⚠️ **Unerklärte Auffälligkeit, bewusst stehen gelassen:** der 2030er-Satz nennt 0,226 kg NH₃/TJ
gegen die 16,1 kg hier — Faktor 70 bei *höherem* Bio-Anteil. Die NOx-Größe ist über beide stabil,
die **Zerlegung** in fossile und agrarische Anteile ist aus diesen Daten daher **nicht belastbar**.

⚠️ **Und eine Korrektur an mir selbst:** ich hatte dem Nutzer den Treibhauseffekt (~19.000 kg/TJ)
als Ein-Zahl-Echtheitstest gegeben. Der Verbrennungs-Zweig davon greift korrekt (10.705 statt
93.000), der Bio-Zweig **nicht** — er vermischt Bio-Anteil und Allokationsmethodik und hätte
diesen brauchbaren Datensatz fälschlich verworfen. Ebenso falsch war meine vorherige Vorgabe
„fossiler Diesel **ohne** Bio-Anteil": unser eigener JEC-Faktor ist **B7**, also Marktdiesel mit
Bio-Anteil.

**Abschluss (2): der Nutzer fand auch die Stromseite — `El-mix-DE-2020`**, UUID
**7bdea37b-ecf0-4b13-a204-9dd0bfca662b**, LCI result, je 1 TJ Strom **NOx 102 kg, PM₁₀ 7,13 kg**
(= 0,3672 bzw. 0,02567 g/kWh). Dieser Satz **enthält die Brennstoffvorkette der Kraftwerke** —
damit ist der Vergleich erstmals **symmetrisch aus EINER Quellenfamilie, einem Bezugsjahr und
einer Methodik**. Proben gehen auf: Versauerung 0,7·102 + 53,4 + 1,88·19,8 = 162,0 (ausgewiesen
163,0); THG 103.874 + 28·99,9 + 265·7,52 = 108.664 (ausgewiesen 108.903).

| S1 f120 | Diesel | BEV | |
|---|---|---|---|
| NOx Betrieb *(publiziert)* | 4.620 g | 0 g | −100 % |
| **NOx Vollkette beidseitig** | 9.236 g | 5.873 g | **−36 %** |
| PM₁₀ Betrieb *(publiziert)* | 3.078 g | 1.792 g | **−41,8 %** |
| **PM₁₀ Vollkette beidseitig** | 3.751 g | 2.203 g | **−41,3 %** |

✅ **Tragender Befund: PM₁₀ ist grenzinvariant.** −41,8 % gegen −41,3 % — die publizierte Zahl
überlebt die Vollkettenbehandlung unverändert und ist jetzt **belegt**, nicht nur gehofft.
Mechanismus: gegen den UBA-Direktwert liegt der ProBas-Stromfaktor bei NOx auf Faktor **0,98**
(0,3672 vs 0,3740), bei PM₁₀ auf **2,85** (0,0257 vs 0,0090) — Kohleförderung macht Staub, kaum
NOx. Deshalb heben sich die Vorketten bei PM₁₀ nahezu auf und bei NOx nicht.

⚠️ **Retraktion: meine −48 % für PM₁₀ waren falsch** — derselbe einseitige Schnitt wie beim
+29 % NOx (Diesel mit Vollkette, Strom nur mit Schornstein). Korrekt sind **−41,3 %**. Das ist
*zweimal derselbe Fehler in derselben Sitzung*; das Skript warnt jetzt an der Stelle explizit.

_Annotation 2026-11-18: Der einseitige Schnitt kam ein drittes Mal zurück. Das SOS-Paket
(`analysis/lausitz/paper-figures/emissions-sos/`, gebaut 2026-09-16) rechnete `NOx_WTW` und
`PM10_WTW` der BEV-Seite mit der UBA-Direkterzeugung (0,374 / 0,009 g/kWh) gegen die volle
ProBas-Dieselkette, und diese Zahlen standen im revidierten Paper (Sect. 3.2: PM₁₀ −48,4 %,
1.905,5–1.962,0 g; NOx −35 %). Korrigiert auf `El-mix-DE-2020` (0,3672 / 0,025668 g/kWh) in
`data/params.json`, Tabellen und Board neu gebaut. Am Iso-Service-Punkt (Mittel über 5/5/3
Seeds): NOx 5.869,4 / 5.950,4 / 5.774,9 g (−36,4 / −36,3 / −36,3 %), PM₁₀ 2.204,9 / 2.232,1 /
2.167,7 g (−41,3 / −41,3 / −41,4 %). Geändert haben sich ausschließlich die BEV-Zeilen dieser
beiden Größen; Diesel, CO₂e und PB-Budget sind zellgleich. Tabelle 3 des Papers ist reine
Dieselrechnung und nicht betroffen. Prüfung: `docs/superpowers/notes/2026-11-17-lausitz-audit-probes/emissions/check_wtw_symmetry.py`._

⚠️ `El-mix-DE-2020` ist ein **KS95-Szenario** (IINAS 2019), kein Ist-Mix: 392 g CO₂e/kWh gegen
UBA ~418 direkt (2021). Beim NOx unerheblich (Faktor 0,98), bei CO₂e nicht — **CO₂e behält
deshalb den UBA-Faktor**. Außerdem: 38 % erneuerbarer Primärenergie-Input, **davon die Hälfte
Biomasse** (337.495 von 676.099 MJ) — Biomasseverbrennung emittiert NOx (NH₃ 19,8 kg/TJ als
Indiz). **„Erneuerbar" impliziert also NICHT null**; ein Null-NOx-Szenario muss als
*Wind/Sonne/Wasser ohne Verbrennung* definiert werden. Ungeklärt: ob „Elektrizität" bei ProBas
Erzeugung oder Verbrauch meint (hier auf die netzseitige kWh angewandt).

**Paperseitige Konsequenz:** die −100 % NOx sind nicht haltbar — die symmetrische Antwort ist
rund −36 %. **PM₁₀ dagegen bleibt bei −41,8 % und braucht keine Änderung.** CO₂e (−54,0 %) war
nie betroffen. Die ProBas-Werte gehören als geschlossene Sensitivität ausgewiesen, nicht in
dieselbe Tabelle wie die EMEP/JEC-Hauptwerte.

**Zur Zitierbarkeit der Quelle** (aus der Datei selbst gelesen, 2026-09-14): Urheberin
`kristina.juhrich@uba.de`, Arbeitsmappe zuletzt geändert **2023-07-10**, Blätter „ohne CO2"/
„mit CO2", Jahre 1990/2000/2021. Das PDF-Exportblatt trägt **kein Datum, keine Version, kein
Berichtskürzel** — einzige Herkunftsangabe „Quelle: Umweltbundesamt". Zitierfähig ist daher die
**Webseite mit Abrufdatum**, nicht die Datei. ⚠️ Mein früher notierter „Stand 2024-07-02" ist
durch das Artefakt **nicht gedeckt und zurückgezogen**. Qualitätsgefälle zum CO₂e-Faktor, der mit
UBA CLIMATE CHANGE 16/2026 (Icha & Lauf, DOI 10.60810/openumwelt-8399) eine echte Publikation
hat: für eine Sensitivität trägt die Webtabelle, als Hauptergebnis wäre sie dünn.

**Warum der Faktor NICHT eingerechnet, sondern als Sensitivität ausgewiesen wird** — zwei Gründe,
beide von der Quelle selbst (UBA, *Spezifische Emissionsfaktoren für den deutschen Strommix*,
Arbeitsmappe zuletzt geändert 2023-07-10):
1. Sie ist **nur direkte Erzeugung**: „Emissionen, die in den Vorketten entstehen … sind in dieser
   Auswertung nicht berücksichtigt." Eingerechnet läge NOx damit auf einer **dritten** Grenze
   (Fahrzeug + Schornstein), nicht auf CO₂e's WTW. Die Asymmetrie verschwände nicht, sie wechselte
   die Form — drei Indikatoren, drei Grenzen.
2. Sie existiert **nur für 1990, 2000 und 2021**, unser CO₂e-Faktor ist der Mix **2025**. Die
   Spanne überdeckt den Kohleausstieg, über den das Kraftwerks-NOx steil fiel. Ein 2021er-NOx
   gegen eine 2025er-CO₂e-Basis ist derselbe Fehlertyp wie §2.55, nur mit dem Jahr statt dem
   Grenzzuschnitt als unbelegtem Träger.

Rechenhilfe: `analysis/paper-figures/emissions-services/grid_nox_sensitivity.py --g-per-kwh <x>
--year <y>` liest `spatial_runs.csv` und rechnet je Arm; der Jahresparameter ist Pflicht im
Ausdruck, damit die Zahl das Jahr nicht verliert.

⚠️ **Was das NICHT repariert:** `table_environmental_impacts` ist **vollständig Diesel**. Ein
Strommixfaktor korrigiert dort nichts. Die dortige Asymmetrie wäre das Vorketten-NOx des
**Kraftstoffs** (Raffinerie, Transport) — andere Quelle: JEC WTW v5, aus dem unsere 18,9 g
CO₂e/MJ stammen, führt im Wesentlichen Treibhausgase; Luftschadstoffe der Kraftstoffvorkette
bräuchten ecoinvent oder ProBas, also einen zweiten Faktorensatz mit eigener Grenzendefinition.
**Bewusst nicht gemacht — stattdessen beschriftet.**

**Lehre.** Der Einwand kam aus dem Review, nicht aus dem Code, obwohl er im Code trivial
nachweisbar war (ein `grep` nach Upstream-Faktoren im Supplement). Ich habe drei Tabellen auf
diesem Faktorensatz gebaut und die Grenzenfrage nie gestellt, weil jede einzelne Größe für sich
korrekt gerechnet war. **Dieselbe Blindstelle wie bei den Nennern in §2.70: die Teile stimmten,
die Zusammenstellung suggerierte etwas anderes.** Eine Tabelle mit mehreren Indikatoren braucht
eine explizite Grenzenzeile je Indikator, nicht eine für die Tabelle.

Verwandt: §2.55 (unbelegter Parameter mit Vorzeichen), §2.67 (Kilometerzähler), §2.70 (dieselbe
Art Fehler auf der Nennerseite), §2.69.

### 2.72 Zwei Flottenkurven gegeneinander: bei gleichem Service ist der Emissionsabstand null

`trägt` · Baseline-Flottenfächer abgeschlossen 2026-09-13 21:31 (f130/f140/f150, Seed 1338, je
~11,1 h, Sim). Zusammen mit §2.68 liegen damit **zwei vollständige Kurven** über denselben vier
Flottengrößen vor. Damit entfällt der Punktvergleich, an dem §2.65 die Kalibrierung scheitern sah.

| Flotte | Baseline s1338 | 1c (Mittel) |
|---|---|---|
| 120 | 9.033 · 14.006,0 kg | 7.952,0 · 12.690,6 kg |
| 130 | 9.477 · 14.786,8 kg | 8.537,5 · 13.522,7 kg |
| 140 | 9.965 · 15.386,3 kg | 9.222,6 · 14.301,8 kg |
| 150 | 10.330 · 15.683,7 kg | 9.528,5 · 14.852,9 kg |

**Der tragende Befund.** Auf jedem Serviceniveau, das beide Kurven abdecken, lokal interpoliert:

| Serviceniveau | Baseline | 1c | 1c − Baseline |
|---|---|---|---|
| 9.056 Fahrten | f120,5 · 14.046,8 | f137,6 · 14.112,6 | **+65,8 kg** |
| 9.223 | f124,3 · 14.339,4 | f140,0 · 14.301,8 | **−37,6 kg** |
| 9.477 | f130,0 · 14.786,8 | f148,3 · 14.760,1 | **−26,7 kg** |
| 9.529 | f131,1 · 14.850,1 | f150,0 · 14.852,9 | **+2,8 kg** |

Mittel **+1,1 kg**, Spanne −37,6 bis +65,8, sd 46,4 — gegen ein Laufrauschen von 160,2 kg
(Baseline) und 123,3 kg (1c). **Bei gleichem Service emittieren die beiden Konzepte gleich viel,
über den gesamten vermessenen Bereich.** Kein Trend mit dem Serviceniveau, kein Vorzeichen.

**1c braucht dafür rund 17–18 Fahrzeuge mehr** (f137,6 gegen f120,5 usw.) und stellt dabei
6.037 der 6.052 Pakete zu, die Baseline 6.052 (§2.66). Der Mehrbedarf ist der Preis der
Kapazität, die an die Pakete geht — nicht ein Effizienznachteil.

**Strukturell verschiedene Sättigung, und das trägt über beide Kampagnen:**

| km je Grenzfahrt | 120→130 | 130→140 | 140→150 |
|---|---|---|---|
| Baseline | 6,56 | 4,50 | **3,31** |
| 1c | 5,36 | 4,15 | **7,00** |

Die Baseline wird je zusätzlicher Fahrt **sparsamer**, 1c oberhalb f140 **teurer**. 1c hat seinen
günstigsten Bereich bei 130–140; die Baseline hat ihn am oberen Rand. Das ist kein
Interpolationsartefakt — es sind sechs gemessene Segmente aus zwei getrennten Fächern.

⚠️ **Grenzen.** Die Baseline-Kurve ist n=1 je Punkt, und ihr f120-Anker liegt 122,5 kg unter
dem 5-Seed-Mittel; die Kurve ist damit tendenziell zu tief verankert, was 1c eher schlechter
aussehen lässt als es ist. Korrigieren lässt sich das nicht (§2.68: der Seed-Versatz ist über
Flottengrößen nicht konstant). Die vier Differenzen streuen mit sd 46,4 kg ohnehin weit unter
dem Rauschen beider Arme.

**Zwei Zwischenstände dieser Auswertung sind zurückgezogen** — beide entstanden durch lineare
Interpolation über zu große Flöttenspannen: „1c +206 kg bei 9.529 Fahrten“ (Sehne f120–f150,
verfehlte f140 um 262 kg) und „der Abstand wächst mit dem Serviceniveau“ (aus +72/+206). Mit
allen vier Punkten bleibt weder das eine noch das andere.

Verwandt: §2.65, §2.67 (Emissionskanal), §2.68 (die 1c-Kurve).

**Nachtrag 2026-09-21 — beide Kurven mit n=3 je Punkt, f100–f150.** Die Baseline-Kurve hat jetzt Seeds
1337/1338/1339 an jeder Flottengröße (f120 n=5), gefahren auf VM, Sim und IVS100 mit drei JAR-Ständen —
zulässig, weil die Baseline über vier Codestände bitidentisch reproduziert (`b120rgs_s1338` 9.033 auf drei
Maschinen, `b140rgs` 9.940 auf VM und Dev, jeweils auch CO₂e gleich). Damit **entfällt die Einschränkung
„Baseline n=1, Anker 122,5 kg zu tief“** aus dem Grenzen-Absatz oben.

| Flotte | Baseline (n=3; f120 n=5) | 1c (n=3; f140 n=5) |
|---|---|---|
| 100 | 7.827,7 · 12.489,4 kg | 6.700,7 · 11.007,5 kg ⚠️ unter der Kante |
| 110 | 8.502,3 · 13.410,7 kg | 7.325,0 · 11.899,4 kg |
| 120 | 9.056,2 · 14.128,5 kg | 7.923,7 · 12.679,1 kg |
| 130 | 9.521,7 · 14.748,5 kg | 8.598,0 · 13.567,5 kg |
| 140 | 9.939,3 · 15.264,6 kg | 9.222,6 · 14.301,8 kg |
| 150 | 10.277,7 · 15.706,2 kg | 9.538,7 · 14.826,7 kg |

Lokal interpoliert auf jedes Serviceniveau, das beide Kurven abdecken (Baseline f100–f120 und 1c f130–f150
als Stützstellen):

| Serviceniveau | Baseline | 1c | 1c − Baseline | Flottenabstand |
|---|---|---|---|---|
| 7.828 Fahrten | f100,0 · 12.489,4 | f118,4 · 12.554,1 | **+64,7 kg** | 18,4 |
| 8.502 | f110,0 · 13.410,7 | f128,6 · 13.441,4 | **+30,7 kg** | 18,6 |
| 8.598 | f111,7 · 13.534,7 | f130,0 · 13.567,5 | **+32,8 kg** | 18,3 |
| 9.056 | f120,0 · 14.128,5 | f137,3 · 14.106,2 | **−22,3 kg** | 17,3 |
| 9.223 | f123,6 · 14.350,1 | f140,0 · 14.301,8 | **−48,3 kg** | 16,4 |
| 9.539 | f130,4 · 14.769,5 | f150,0 · 14.826,7 | **+57,2 kg** | 19,6 |

Mittel **+19,1 kg**, Spanne −48,3 bis +64,7, sd 45,0 — gegen ein Laufrauschen von 114,3 kg (Baseline,
14 df) und 111,5 kg (1c, 14 df). **Der tragende Befund steht: bei gleichem Service emittieren beide
Konzepte gleich viel, über den gesamten vermessenen Bereich, kein Trend.** Der Flottenabstand ist mit
**16–20 Fahrzeugen** etwas breiter als die 17–18 bei n=2.

⚠️ **Ein Nebenbefund von oben ist mit n=3 zurückgenommen.** „Die Baseline wird je zusätzlicher Fahrt
sparsamer (6,56 → 4,50 → 3,31 km je Grenzfahrt)“ war die s1338-Einzelkurve. Auf den Mitteln ist die
Baseline **flach**: 5,03 · 4,90 · 4,86 · 4,70 · 4,95 km je Grenzfahrt von f100 bis f150. Was bleibt, ist
die **einseitige** Aussage: 1c sättigt oberhalb f140 (4,34 → 6,37), die Baseline nicht. Der Satz „die
Baseline hat ihren günstigsten Bereich am oberen Rand“ ist damit gegenstandslos.

---

---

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

### 2.74 Seed-Fächer n=3 in allen 18 Zellen: die 1d-Zustellkante liegt bei 120–130, und der Seed-Versatz wechselt auf beiden Achsen das Vorzeichen

⚠️ **Nachtrag v2 (2026-11-24):** „Physisch, nicht regelbedingt“ trägt nur für Verfälle ohne
Angebot. An der Kante f120 hatten im Plateau 46 % der Verfälle ein Fahrzeug, nur zu spät (Audit
MOD-01). Die Kante ist also teils eine Dispositionsregel; v2 ändert sie (§2.90), ein v2-Lauf an der
Kante fehlt.

`trägt` · 14 Arme 18.–20.09.2026 auf Sim, IVS100 und VM (Makespan 53,1 h, Plan
`docs/superpowers/plans/2026-09-18-seed-fan-completion-runplan.md`, Laufliste PAPER-RUNS). Damit hat jede
Zelle Szenario × Flotte (100–150) mindestens drei Seeds bei 250 Iterationen. Nachträge zu den Kurven in
§2.68 und §2.72; hier das Neue.

**1d: f120 stellt in zwei von drei Seeds nicht voll zu.** s1337 6.052/54 Touren · s1338 5.631/50 (421
verfallen) · s3337 5.671/50 (381 verfallen); Quoten 1,000 / 0,930 / 0,937. Die bisherige Aussage „die
Vollzustellung bricht zwischen 110 und 120; ab 120 stellen alle Arme voll zu“ beruhte auf **einem** f120-Arm
(s1337) und ist zurückgezogen (§3.15). **Die Kante liegt zwischen 120 und 130:** f130 stellt in 3/3 Seeds
voll zu, f120 in 1/3, f110 und f100 in 0/3. Der Betriebspunkt f130 ist davon nicht berührt — aber er
liegt **einen Zehnerschritt über der Kante**, nicht zwei. f120 fällt als Emissionspunkt unter die
§2.67-Sperre (weniger Fracht ⇒ Fahrten hoch, Emission runter).

**1d-Flottenkurve mit n=3 (Mittel ± sd):**

| Flotte | voll | Fahrten | CO₂e wtw [kg] | DRT-km | Fahrten/Fzg ab Vorpunkt |
|---|---:|---:|---:|---:|---:|
| 120 ⚠️ | 1/3 | 8.585,7 ± 107,1 | 13.123,7 ± 140,2 | 48.480 | — |
| 130 | 3/3 | 9.192,3 ± 48,2 | 13.892,3 ± 70,7 | 51.337 | 60,7 |
| 140 | 3/3 | 9.665,0 ± 100,2 | 14.491,3 ± 101,7 | 53.550 | 47,3 |
| 150 | 3/3 | 10.090,7 ± 45,0 | 15.081,3 ± 65,1 | 55.793 | 42,6 |

1d-Laufrauschen gepoolt (CO₂e, f120–f150, 8 df): 99,0 kg — dieselbe Größenordnung wie Baseline (114,3)
und 1c (111,5). Auf der Kurve liegt 1d bei jedem Flottenpunkt **unter** der Baseline (f130: 13.892 gegen
14.749; f140: 14.491 gegen 15.265; f150: 15.081 gegen 15.706) und **über** 1c — aber 1d ersetzt die
LMD-Flotte ganz, während die Baseline sie zusätzlich fährt; ein Iso-Service-Vergleich der drei Kurven ist
der nächste Schritt und hier bewusst noch nicht gezogen.

**Der Seed-Versatz wechselt mit dem dritten Seed auch auf der Fahrtenachse das Vorzeichen.** Bei n=2 sah
1d auf der Fahrtenachse „eng und gleichgerichtet“ aus (s1338 − s1337 = +67…+81 an drei Punkten). s1339 −
s1337 ist an denselben Punkten **negativ** (f110 −153, f140 −130, f150 −14). Dasselbe bei 1c (§2.68) und
in der Baseline (f110: s1338 +147, s1339 −8). Zwei Seeds können also einen scheinbar systematischen
Versatz zeigen, der keiner ist. **Konsequenz:** keine Ankerkorrektur, keine Differenz aus Einzelpunkten,
auf keiner Achse — nur Mittel je Zelle, und für Armdifferenzen die gepoolten Streuungen.

**Unterhalb der Kante streut die Fracht mit dem Abstand zur Kante:** s/Mittel der Pakete 4,0 % (f120) →
3,3 % (f110) → 21,2 % (f100), die Pax-Seite bleibt bei 1,2 / 1,5 / 0,3 %. Bei f120 entscheidet der Seed,
ob überhaupt gebrochen wird (vier verfallene Touren oder keine); das ist kein Schwellenparameter, sondern
Kapazität am Rand (§2.64).

**Betrieblich, weil es Zahlen kostet:** der stille KPI-Build-Ausfall auf dem IVS100 traf den **vierten**
Arm (`b130rgs_s1339`, 19.09.) — den **ersten** eines Sweeps. Das Positionsmuster „immer der letzte Arm“
(3 von 4 Schluss-Armen bis 17.09.) ist damit widerlegt, Quote 4 von 17, Ursache offen. Der Arm ist von Hand
gebaut; ein Resume-Guard, der an `kpis_long.csv` klassifiziert, hätte ihn gelöscht (PAPER-RUNS).

**Codestände im Fächer.** Baseline-Arme stammen von drei JAR-Ständen (`101e093` Sim, `7da217b` VM,
`8a3e8bb`-Stand IVS100/Dev); zulässig wegen der bitidentischen Duplikate (§2.72-Nachtrag). 1c ist
durchgehend `101e093`, 1d durchgehend der 06.09.-JAR. Die IVS100-Baseline-Arme tragen in `parcels_handled`
noch den Overlay-Abzug (5.665; Builder-Stand `cbc7378`), Fahrten/CO₂e/km unberührt (§2.66).

Verwandt: §2.64 (θ und die Kapazität am Rand), §2.67 (Sperre für unvollständige Zustellung), §2.68,
§2.72, §3.15.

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

### 2.76 Die Auswertung fand drei Viertel der LMD-Touren in den Events nicht — falscher Fahrzeug-Schlüssel

`trägt` · entdeckt und behoben 2026-09-29. **Defekt der Auswertung, nicht der Simulation.** Betrifft
Board-Grafiken der Baseline, keine Paperzahl.

MATSim benennt einen Carrier-Fahrer `freight_<carrier>_veh_<vehicle>_<n>`, wobei `n` die Touren des
gewählten Plans je Carrier mit 1, 2, … durchzählt (`CarrierAgent.createDriverId`). Die Python-Seite
(`carriers_parse.TourDef.event_vehicle_id`) setzte dort die jsprit-`tourId` ein. Die beiden fallen
nur zusammen, solange die `tourId`s zufällig in Planreihenfolge stehen.

| Lauf | Touren | Treffer `tourId` | Treffer Position |
|---|---|---|---|
| `base10c` (150 it.) | 63 | 63 | 63 |
| `basew21` | 52 | **6** | 52 |
| `b120rgs`, `b140rgs` | 41 | **10** | 41 |

Weil jedes Fahrzeug nur eine Tour fährt, führte der falsche Schlüssel nie zu einer falschen
Zuordnung, immer nur zu „nicht gefunden“. Still fehlten daher: die Tourdaten in `kpi_vehicles.csv`
(b120rgs 585 statt 2.701,5 km), die km je Fahrzeugtyp (`vtype:*`, dieselben 585 km), die
Stundenreihen Pakete und aktive Fahrzeuge je Provider (1.389 statt 6.052 Pakete), die LMD-Touren
und -Stopps der Karte, und der Ausschluss schwach ausgelasteter Touren, soweit es welche gab.

**Nicht betroffen:** Kosten C (Flottenaggregate und Typmix aus den Carriers), die Emissionen (lesen
Fahrzeug und Typ direkt aus `TimeDistance_perVehicle.tsv`), jede Zeile in `kpis_long.csv` — beim
Neubau von b120rgs änderte sich dort kein einziger Wert. Die Test-Fixtures trugen dieselbe falsche
Konvention (0-basiert, aus der Tour-Position), deshalb war die Suite grün; sie sind auf MATSims
Zählung umgestellt, und ein Test mit ungeordneten `tourId`s pinnt den Fall.

Seit wann die `tourId`s ungeordnet sind, ist nicht an REGRET_INSERTION (§2.34) gebunden: `basew21`
mit 52 Touren liegt vor dem Wechsel und trifft trotzdem nur 6. Nicht weiter eingegrenzt.

Verwandt: §2.6 (Kosten), §2.33 (Plan- gegen Ausführungsdistanz).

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

### 2.81 Lausitz-Modell v2: Lesart, Kennzeichnung, Quellen

`trägt` · 2026-11-24 · Branch `lausitz-v2` (Teilpläne A–C, Code-Freeze für die Läufe `1faf9ec`),
nicht gemergt. Spec `docs/superpowers/specs/2026-11-17-lausitz-v2-update-design.md`, Pläne
`docs/superpowers/plans/2026-11-18-lausitz-v2-{A,B,C}-*.md` (beide ungetrackt).

- **Ein Schalter je Baustein.** Jeder Modellbaustein in §2.82–§2.98 (außer der Auswertung §2.95)
  ist ein Runner-Schlüssel mit Default = Vorzustand. Ausgeschaltet reproduziert der v2-Code den v1-Lauf (Gate A22, Gate B:
  ALL EQUAL gegen den Vorzustand; Events nur innerhalb einer Sekunde umsortiert, §2.102).
- **v1 und v2 nie ungekennzeichnet in einer Tabelle.** Fast jede Pax-Zahl verschiebt sich weit
  über den Rauschboden (§2.99). Boards von Läufen ohne `code_commit` in `run_metadata.json`
  (Lausitz, vor A4) erhalten seit C11 beim (Neu-)Bau die Zeile `model_v1` und den Hinweis
  „v1-Modell“. Bisher tragen ihn nur die drei neu gebauten v1-Referenzen (b120rgs, d1c_f140 s1337,
  d1d_f130_d30_th02); die übrigen vorhandenen Boards erst nach einem Neubau.
- **Belege:** Gate-Smokes mit 3 Iterationen je Schalter (aus = bytegleich, an = Wirkung), dazu
  drei volle Verständnisläufe L1–L3 (§2.99). Die Arbeitsprotokolle mit allen Zwischenzahlen liegen
  im Worktree unter `.superpowers/sdd/2026-11-18-lausitz-v2-*/` (gitignored).
- **Offene Arbeiten nach L1–L3 (User 2026-11-24):** Spreetal-Fix (§2.87) und Umweg-Nachrüstung
  (§2.93) sind entschieden, die Umsetzung folgt. Danach werden L1–L3 neu gerechnet; bis dahin sind
  die Zahlen in §2.99–§2.104 Stand vor diesen beiden Fixes.

### 2.82 v2-Baustein Linienbus (Spec §4.1)

`trägt` · Schalter `ptBus=true`.
- **Befund:** v1 filterte den Fahrplan auf Schiene; der ÖV-Anteil lag bei 0,5 %.
- **Entscheidung:** Busrouten mit mindestens einem Halt im Bediengebiet bleiben (315 Routen,
  1.100 Abfahrten/Tag). DRT-Zubringer nur zu Bahnhöfen (7 Halte getaggt, 494 Bushalte enttaggt).
- **Nachweis:** B3-Smoke bytegleich zum Spike `bus_f120_s1337` (Routen, Abfahrten, Einstiege,
  Zubringer-Halte).
- **Zahlen:** Spike: DRT −0,7 % (unter dem Rauschboden), ÖV 0,5 → 3,2 %. In L1: ÖV 3,9 %, Bus
  22.531 Fz-km/Tag (9.741 im Gebiet).

### 2.83 v2-Baustein DRT-Tarif A, Tarif B, ASC (Spec §4.2)

`trägt` · Schalter `drtFare=A` (L1–L3), `drtFare=B` + `drtFareBSurchargeEur=1.0` als Sensitivität,
`drtAscOffset` Default 0.
- **Befund:** v1 bepreiste DRT wie ÖV (VVO-Zone 2,60 €, Tageskappung gilt auch für DRT).
- **Entscheidung:** Tarif A (Thomsen & Liedtke 2026): reine DRT-Wege 3,00 € + 0,40 €/km über
  7,5 km Luftlinie zwischen erster und letzter `drt interaction`, nominal, Buchungszweck
  `drt fare A`, außerhalb der Tageskappung. DRT+ÖV zahlt den ÖV-Tarif. ASC = ÖV-ASC.
- **Nachweis:** B3-Smoke bytegleich zum Spike `fareA_f120_s1337` (1.488 Tarif-A-Buchungen in it.3,
  gleiche Summe je Person und Zeit).
- **Zahlen (L1, it.250):** 3.556 Tarif-A-Buchungen = reine DRT-Wege, 3,16 €/Fahrt. Tarif A trägt
  praktisch die ganze DRT-Halbierung (§2.99): Spike gegen L1 +106 Fahrten, innerhalb des Bodens.
  _Überholt mit beiden Schaltern an: §2.107 (Nachfrage +20–27 %, die Aussage trägt so nicht mehr)._
- Die KPI-Quelle `fare_revenue_drt_or_intermodal_native` sagte bis zur Fix-Welle „nicht trennbar“.
  Unter Tarif A trägt dieser Zweck nur die DRT+ÖV-Wege (L1: 554); seit `8d341a1` sagt der
  Quelltext das auf Tarif-A-Läufen (sonst weiter „nicht trennbar“). Kein Wert betroffen, gilt beim
  nächsten KPI-Neubau.

### 2.84 v2-Baustein Modelltreue zu matsim-lausitz (Audit DRT-02/03/04)

`trägt` · Schalter `incomeDependentMoney`, `rideCongested`, `accessEgressNative`, in L1–L3 alle an
(User 18.11.).
- **Befund:** HAGRID lud die kalibrierten nativen ASCs ohne die drei Bindungen, mit denen sie
  kalibriert wurden.
- **DRT-02:** einkommensabhängiger Grenznutzen des Geldes mit nativer Referenz 1.327,80 € (Mittel
  der positiven Einkommen der geclippten Bevölkerung). Faktor-Quantile p10/p50/p90
  0,665/1,085/1,927 (Spec nannte 0,69/1,08/1,84). Auf LMD-Läufen steht der Metadatenschlüssel auf
  `null` (Schalter dort ohne Wirkung).
- **DRT-03:** `ride` auf den Kfz-Reisezeiten und der Kfz-Widerstandsfunktion.
- **DRT-04:** `accessEgressType = accessEgressModeToLink`. Gate A: Kfz-Wege mit Fußetappen
  0 → 55.875 von 55.875, `ride` 0 → 23.813.
- **Wirkung, ungeprüft zugeordnet:** Gegen v1 verschiebt sich der Modal Split weit (§2.99:
  Rad +6,2 pp, Mitfahrer −7,6 pp). Tarif A und Bus erklären das nicht (Spike-Zerlegung). Kandidaten
  sind DRT-02/DRT-03; **nicht getestet**.

### 2.85 v2-Baustein virtuelle Haltepunkte (Spec §4.3)

`trägt` · Schalter `drtStops=virtual`, `drtPaxMaxWalkM=2216`.
- **Entscheidung:** Kreuzungsmethode (Harmann et al. 2022) + Bushalte + Rasterauffüllung,
  Platzierungsziel 150 m Fußweg. Betriebsschema bleibt `serviceAreaBased`. Pakete bleiben Tür zu Tür
  (§2.89).
- **Abdeckung (B7):** 976 Halte. Von 164.169 Aktivitäten im Gebiet liegen 87,92 % ≤ 150 m und 100 %
  innerhalb des Routerradius R = 2.216 m (Spec-Regel); p50/p95/p99/max 72/213/818/2.166 m. Mit
  R = 1.000 m wären es 99,21 %. User 23.11.: R = 2.216 m für L1–L3.
- **Befund — Walk-Fallback der Fahrgäste:** L1 975, L2 907, L3 970 DRT-Wege je Tag (≈ 24 % der
  DRT-Fahrten) stehen im Plan als reiner Fußweg (Radius überschritten oder Zu- und Abgang am selben
  Halt). Sichtbar nur in den gewählten Plänen; `output_trips` labelt sie `walk`. KPI
  `pax_walk_fallback_trips`.
- **Fußwege (L1, reine DRT-Wege):** Median 95/96 m, > 1 km 2,05/2,33 % (v1 Tür-zu-Tür 0,31/0,40 %).
  35 Etappen über 2.216 m, weil der Radius euklidisch und die Etappe Luftlinie × 1,3 ist.

### 2.86 v2-Baustein Haltezeiten 28 s / 18 s (Spec §4.4)

`trägt` · Schalter `paxStopTimes=harmann`.
- **Entscheidung:** Fahrgast-Einstieg 28 s, -Ausstieg 18 s (Harmann et al. 2025). Paket-Halte und
  χ-Gate behalten 60 s über **einen** Wert (`SharedUse.PARCEL_STOP_FLOOR_S`).
- **Nachweis:** Gate B, Haltezeiten 28/18 s in den Events; χ-Urteile mit der Fahrgastzeit allein
  unverändert.
- **Limitation:** MATSims `ParallelStopTimeCalculator` lässt einen Pickup, der in einen geplanten
  Dropoff-Halt gelegt wird, bei 18 s (~2 % der Pickups).

### 2.87 v2-Baustein Betriebsfenster, Heimfahrt, Rebalancing (Spec §4.5, §7.2)

`trägt` (Fenster, Heimfahrt) · `entschieden, Umsetzung folgt` (Spreetal).
- **Befund v1 (Audit DRT-01):** Die Heimfahrt feuerte einmal um 22:30; 0 von 120 Fahrzeugen standen
  zum Tagesende auf einem Depot-Link; Dienstende doppelt als Literal.
- **Entscheidung:** Anfragen ab 05:00, letzte Abholung 23:00 als Einplanungsgrenze,
  Dienstende = 23:00 + Reisezeitschranke + Heimfahrtreserve. Ziel der Heimfahrt = Depot-Link des
  eigenen Depots. Ein Restweg zum Depot geht in km, Emissionen und Kosten (Datei
  `drt_homing_residual.csv`); RELOCATE ist bezahlte Fahrzeit (§1.6).
- **Zahlen:** Reserve 4.539,9 s, Dienstende 25:54:32 (mit Hintergrundverkehr; ohne 4.420 s /
  25:49:28). Die Reserve nimmt die längste Fahrt über **alle** Gebietslinks (3.032 s), bewusst
  konservativ.
- **L1–L3:** 120/120, 140/140, 130/130 Fahrzeuge am eigenen Depot-Link; Restweg 0 km; 0 Abholungen
  nach 23:00.
- **Rebalancing bei v2-Nachfrage (B8-Diagnose an L1):** Die v1-Pathologie (Kern leer) ist weg:
  Kern 345 / Umland 436 Leer-Fz-h 08–18 h, 229 Tagesumsetzungen (v1 65). **Befund:** Das Depot
  Spreetal liegt außerhalb jeder Rebalancing-Zone (To-Knoten 625 m außerhalb des Gebiets, keine
  2-km-Zelle): 131,6 Leer-Fz-h 08–18 h in L1 (L2 71,6, L3 102,9), 0 Umsetzungen von dort.
  **Entschieden (User 2026-11-24, B8b = A): nur Spreetal sichtbar machen; Umsetzung folgt.**
- α/β: siehe Nachtrag §2.80.
- **Umgesetzt 2026-11-25:** Schalter `rebalancingDepotZones=true`; Wirkung, 1d-Nebenwirkung und
  Limitation C21 in §2.105.

### 2.88 v2-Baustein DRT-Threadzahl fest (Spec §4.6)

`trägt` · `drtThreads=12` steht in der Config, nicht mehr in der ungetrackten `vmargs`-Datei
(§2.59). Gate A22: bytegleich zu einem master-Lauf mit `ActiveProcessorCount=12`.

### 2.89 v2-Baustein Paket-Zugang 1c: Tür zu Tür ohne Walk-Fallback (Spec §4.7, Audit SU-04)

`trägt` · Schalter `drtStops=virtual` mit Paket-Zugangsfinder (`doorAccess`), `parcelFareExempt=true`.
- **Befund v1:** Der Router ignorierte die Generator-Links. 91 Pakete Walk-Fallback (41 Türen
  > 1.000 m vom nächsten Halte-Knoten, 50 mit Zu- und Abgang am selben Knoten), 15 Hoftor-Verwürfe,
  nur 28 % der Segmente an der Tür.
- **Entscheidung:** eigener Zugangsfinder für Paket-Agenten (Depot-Link → Tür-Link, ohne Fußweg),
  Hoftor-Verschiebung auf den nächsten routbaren Nachbarlink ≤ 200 m. Abhol-Link = kürzester
  zulässiger Eingangslink des nächsten Gebietsknotens (B7-Regel; Elsterheide 3.912 → 929 m).
- **Zahlen L2:** 956/956 Segmente an der Tür, 0 Pakete gelaufen, 6.045/6.052 zugestellt. Die 7
  fehlenden sind Stopp 848 (Dörgenhausen): Tür-Link = Depot-Link, kein routbarer Nachbar ≤ 200 m.
  Letzte Zustellung 12:05 (v1 18:26). Paket-Personen zahlen keinen Tarif (0 Geld-Events; v1:
  945 Personen, −2.286 €).
- **1c- und v1-Zahlen sind nicht vergleichbar** (Abgabeorte, Zugangszeiten).
- **Befund (bekannt seit v1, C12):** Paket-Anfragen ignorieren ihr eigenes DRT-Zeitfenster: 300 von
  956 Pickups nach `latestPickupTime` (bis 11.327 s, v1 408). Keine KPI-Wirkung (alle vor 21:00),
  aber die Zeilen `*_incl_parcels` mischen es in die Wartezeit.
- **Befund (unverändert in allen Armen, auch v1):** Die Flotte von Elsterheide startet und kehrt
  heim auf einem Link 3,9 km vom Depot (`getNearestLinkExactly` auf einen 5,7-km-Link).

### 2.90 v2-Baustein 1d-Disposition `modularDispatch=v2` (Spec §4.8/10, Audit MOD-01/02)

`trägt` (Mechanik) · `offen` (Wirkung an der Zustellkante).
- **Befund v1 (MOD-01):** Die Kette Override → Splicer-Absage → Verfall (§2.58) bestand fort: 27–34 %
  aller Verfälle hatten ein Fahrzeug, nur zu spät (f120 im Plateau 46 %).
- **Entscheidung:** Kandidaten nach gerouteter Anfahrt geordnet, Ausweichfahrzeug, Profil lernt aus
  Absagen, Verfall nur über die globale Untergrenze (Kette ab Depot). MOD-02: Budgetzähler zählen
  zugelassene Dispatches, nicht Versuche. Gate B: Mehraufwand −0,7 % je Iteration.
- **`chain_ratio_*` (v2) ≠ v1:** v2 = geroutete Kette **ohne** Anfahrt / Freifluss-Untergrenze der
  Kette; v1 enthielt die Anfahrt (Werte 1,15/1,17). L3: p90 1,0054, max 1,0061. Die KPI-Quelle sagt
  „nicht vergleichbar“. `CHAIN_BOOTSTRAP_FACTOR` 1,15 bleibt (ist auf dem Kern um 14 % vorsichtig).
- **L3 (f130):** alle 54 Touren um 07:16 disponiert, Anfahrt 165 km (v1 575 km), 0 Overrides,
  0 Splicer-Absagen, 0 Verfälle in allen 251 Iterationen, Budget bindet nie.
  **L3 prüft MOD-01 deshalb nicht:** Bei v2-Nachfrage ist die Flotte beim Release nie knapp. Das
  verlangt eine knappe Flotte (f120-Kante oder an v2 bemessene Flotte).
- **Befund (C17):** 15 Frachtstopps in 12 Touren beginnen vor 07:30 (frühester 07:23:06): Release
  07:16 + kurze Anfahrt + 420 s Tausch; der Scheduler hält nicht bis `earliestStart`. v1: 0. Keine
  KPI erfasst das (die Zustellregel prüft nur 21:00).
- **Befund (C18):** Swap-Hof-Kapazität ist nicht modelliert (§2.45): Spitze 15 gleichzeitige Tausche
  an hoy_nord (v1 4), 54 Kapseln um 07:16.
- **Befund (C19):** Der Frachtvergleich 1d gegen Baseline vermischt Pooling und Kapsel: 892
  gepoolte Bezirksstopps in 54 Touren gegen 3.123 providergetrennte Stopps in 41 Van-Touren. Die
  beladenen km fallen 2.356 → 618 überwiegend durch die Bündelung (v1 ebenso, §2.40).

### 2.91 v2-Bausteine LMD-Jitter und Testnetz (Spec §4.8/11, §4.8/12)

`trägt` · ohne Verhaltensänderung. `s` = 15 min explizit (`m` 15, `l` 5); Carrier-Datei bytegleich
(`carriers-golden.sha256`). Testnetz: §2.80 Nachtrag.

### 2.92 v2-Kennzahl Bedienspitze statt „freie Fahrzeuge“ (Spec §4.9)

`trägt` · KPI `service_peak_vehicles`, 5-min-Mittel, Kategorien Fahrgast > Fracht > Rebalancing >
Heimfahrt > Leerlauf > außer Dienst; Summe = Flotte × Simulationsdauer (L1 4.320 h = 120 × 36 h).
- **Zahlen:** v1 (Neubau mit v2-Code) Baseline 109,9 Fz um 15:40, 1c 124,6 um 16:10, 1d 116 um
  16:10. L1 51,5 um 16:35;
  L2 51,7 um 08:10; L3 47,8 um 17:25.
- **Lesart:** Die KPI ist nur die Fahrgastkategorie. Für 1c/1d zählt zur Flottenbemessung die
  Tagesspitze im Einsatz: L2 127,2 von 140 (09:30), L3 97,7 von 130 (08:30), L1 61,6 von 120.

### 2.93 v2-Baustein Umweg-Schranke (Spec §4.12) — wirkt nur auf die eingefügte Anfrage

`trägt` (Befund) · `entschieden: Nachrüstung, Umsetzung folgt` (User 2026-11-24, Variante B).
- **Entscheidung (17.11.):** Fahrgäste `drtMaxDetourAlpha=2`, `drtMaxAbsoluteDetourS=900`
  (Fahrzeit ≤ min(2 × direkt, direkt + 900 s)), eigene Constraint-Menge `passenger`; Pakete
  behalten die alte Menge.
- **Befund:** MATSim prüft `maxRideDuration` nur für die **neu eingefügte** Anfrage
  (`DefaultInsertionCostCalculator.violatesMaxRideDuration`, aus den DRT-Quellen gelesen; das
  2025.0-Release-JAR ist nicht dekompiliert). Fahrgäste schon im Plan schützt nur der Spielraum
  ihrer `latestArrival` (1,5 × direkt + 1.200 s ab Buchung).
- **Zahlen:** Realisiert überschreiten **27 %** der Fahrten ihre eigene `maxRideDuration` (L1
  1.119/4.114, L2 26,3 %, L3 27,8 %), bei der Einplanung nur 22/31/37. Über dem oberen Quartil der
  KombiNom_2-Befragung liegen in L1 26,1 % (v1 b120rgs 26,9 %), in L2 26,0 %, in L3 27,0 %. Das Nachweiskriterium der Spec („höchstens
  wenige Prozent“) ist **nicht erfüllt**. Die KPI-Beschriftung nennt die Schranke
  „Einfügebedingung“.
- **Entschieden:** Die Schranke wird für Fahrgäste an Bord nachgerüstet (eigene Aufgabe nach C11);
  danach werden L1–L3 neu gerechnet.
- **Umgesetzt 2026-11-25:** Schalter `drtEnforceRideCap=true`; Wirkung in L1r–L3r in §2.106.

### 2.94 v2-Bausteine 1c-Mechanik (Audit SU-01, SU-02, SU-03)

`trägt` · Schalter `chiGateForm=marginal`, `depotLoading=additive` (nur L2).
- **SU-01:** Das χ-Gate rechnet den Umweg über die ganze Einfügung, abgezogen wird die tatsächliche
  Änderung der Haltezeiten (§2.35 Nachtrag). Zähler `chi_form_divergence_over_60s`: L2 207
  Exaktstufen-Bewertungen, bei denen Bein- und Summenform > 60 s abweichen (Plateau 208,4).
- **SU-02:** Der Vorfilter zählt nicht mehr. `chi_blocked_insertion_attempts`, Bewertungen und
  `min_detour_s` sind seit A9 **nur Exaktstufe**, also nicht mit v1 vergleichbar (Gate A:
  188.988 → 124 bei gleicher Segmentmenge). `chi_blocked_segments` enthält weiter die
  Vorfilter-Blocks auf Segmentebene.
- **SU-03:** Depotladen additiv über die Segmente, je Segment ≤ 600 s. L2: Ladezeit 50,6 Fz-h
  (v1 37,4), Mindesthaltezeit 60/90/120/150 s für 1–4 Segmente.

### 2.95 v2-Auswertung: Definitionen, die sich gegen v1 ändern (Audit KPI-01..07, EMI-01..05)

`trägt` · nur Python, ändert keine Simulation. Jede geänderte v1-Kennzahl ist mit Alt- und Neuwert
erklärt (A18, 312 Zeilen, 0 unerklärt).
- **RELOCATE = Fahren** in Fahrzeit, Emissionen, Kaltstart, Fahrblock (§1.6).
- **Modal Split** aus `output_trips` ohne Paket-Personen für alle Arme. `modestats` zählt geplante
  Fahrten: b120rgs 6,114 % gegen 6,079 %, Differenz = 107 unvollendete Fahrten von 38
  `stuckAndAbort`-Agenten. Die Iterationsreihe (`extract_iterations`) bleibt `modestats`.
  Daneben die Familie `planned_mode_share_*` (Plateau, inkl. Paket-Personen in 1c).
- **Vier Paketzahlen** angeboten / zugeteilt / zugestellt / fristgerecht zugestellt (Stoppbeginn
  ≤ 21:00, alle Arme). `delivery_rate` = fristgerecht / angeboten. Kosten je Paket je zugestelltem
  Paket. Provider-Zeilen umbenannt: `assignment_rate_plan`, `cost_per_parcel_planned`.
- **Erlöse** aus `personMoney` netto nach Buchungszweck, nur Fahrgäste;
  `fare_revenue_passengers_total` ist die Headline.
- **Bahn-Zubringer:** Nenner nur Wege mit Bahn-Etappe.
- Weitere Labels: Ablehnungsquote mit Fenster-Anteil getrennt, `pax_walk_fallback_trips` aus den
  gewählten Plänen, `retimer_repairs`, `background_traffic`, `drt_off_control`, `model_v1`.

### 2.96 v2-Netzänderung: QSim-Einfrier-Links verlängert

`trägt` · 2026-11-21 · Schalter `fixFreezeLinks=true` (Default aus). **Netzänderung, nicht nur Fix:
jeder v1/v2-Vergleich muss sie nennen.**
- **Befund:** Auf kurzen einspurigen Links fror die QSim (kinematic waves, Kapazität aus dem
  Fundamentaldiagramm) den Zufluss ein; nur die Stuck-Regel (Lücken 31–33 s) ließ Fahrzeuge durch.
  Auf `-259887377#1` (3,94 m) entstand so eine verdeckte Kapazität von ~116 Fz/h und ab 06:17 ein
  Rückstau über mehrere Links (Gate B/C8: ~16.000 Fz-h/Tag Stillstand in frühen Iterationen).
- **Bedingung (am MATSim-2025.0-Quelltext und -Bytecode geprüft):** Ein Link friert ein, wenn
  K · m < c mit K = ⌊L/v_ff⌋ + ⌊L/v_hole⌋ + 2 (Δt = 1 s, v_hole = 15 km/h),
  m = (Spuren / Zellgröße) / (1/v_hole + 1/v_ff), c = PCE / flowEfficiency. Das Defizit hat nach
  unten keine Schranke (`QueueWithBuffer.java:573`). Die erste Diagnose („15 Links, ≥ 4,2 m“)
  ist damit **überholt**: Bei 4,20 m friert der Link nach ~2.000 Pkw wieder ein; jeder einspurige
  Pkw-Link < 4,17 m friert.
- **Änderung:** 279 Pkw-Links beim Laden auf die Mindestlänge aus der Bedingung + 5 cm verlängert
  (für 6,25 m/s: 6,30 m), zusammen +300,9 m; 51 Links werden dadurch 1 s langsamer. 3 reine
  ÖV-Links bleiben unverändert. Liste als Laufausgabe `freeze_links_patched.csv`. In den
  jsprit-Cache-Schlüssel und den DRT-Fingerprint geht der Regelschlüssel (`FreezeLinks.Rule.key()`
  bzw. `fingerprintValue`), nicht die Liste.
- **v1-Läufe trugen die ~116-Fz/h-Decke** auf den benutzten Einfrier-Links in allen finalen
  Iterationen (65 % der Lücken auf `-259887377#1` bei 31–33 s), auch wenn der Stillstand ab ~it.20
  verschwand.
- **Wirkung (L1):** 3.295 statt 1.355 Durchfahrten/Tag auf `-259887377#1`, 31–33-s-Lücken 3,2 %
  (Poisson-Niveau), 0 Stillstände > 1 h außerhalb der ÖV-Links. Smoke it.3: Kfz-tt/ff 07–09 h
  1,30 → 1,03, Frachttouren > 8 h 7 → 0.
- **Rest (akzeptiert, begrenzt):** Lieferwagen mit PCE/0,9 = 1,56–1,67 können einen 6,30-m-Link
  einmal einfrieren; das nächste Fahrzeug wartet ≤ 30 s (Stuck-Regel). Beobachtet: 0 von 11
  Van-Durchfahrten in L1.

### 2.97 v2-Baustein Hintergrundverkehr als Restkapazität (Spec §4.10)

`vorläufig` (Näherung, gegen VSP nicht bestanden) · Schalter `backgroundTraffic=<Datenordner>`,
User-Entscheidung C4 = A (2026-11-20).
- **Verfahren:** Aus den veröffentlichten VSP-Events (`lausitz-v2024.2`, 100 %) wird der Fluss aller
  Auswärtigen (nicht unsere 41.874 Personen; inkl. Lkw/Güterfernverkehr mit VSP-PCU, ohne Rad) je
  Link und Stunde von der `flowCapacity` abgezogen, Untergrenze 10 % der Ursprungskapazität,
  NetworkChangeEvents bis 37:00. 4,6 Mio. Events auf 330.000 Links; Untergrenze greift in
  1.088 Link-Stunden auf 285 Links, keiner im Gebiet; unbekannte Link-IDs 0 %. Auswärtige fahren
  58,2 % der Kfz-km im Gebiet (537.678 von 924.300).
- **Validierung (eingefrorene VSP-Pläne unserer Bewohner auf der Restkapazität):** Fahrten
  144.441/144.441, Durchfahrten je Stunde innerhalb 1,15 %, aber die Gebiets-Fahrzeitquote liegt in
  jeder Stunde 06–20 h um −0,085 bis −0,197 unter VSP (Toleranz nicht erfüllt). Gegen ein Nullmodell
  ohne Hintergrund: Bewohner-Verzögerung 06–20 h VSP / Restkapazität / null = 581,7 / 220,3 /
  105,3 Fz-h, Spitze 15–17 h 211,2 / 102,2 / 31,0. **Die Näherung schließt ~40 % der Lücke in der
  Spitze und ~24 % über den Tag.** Ursache: Stauraum, Rückstau und Spill-back der Auswärtigen fehlen
  (an der Kette `-25971409 → -128990803 → -255974966` wird die Verzögerung um 17 h gesamt
  getroffen, 114,9 gegen 114,7 s, die Schlange sitzt aber stromab).
- **Voller Lauf:** Kfz-tt/ff im Gebiet 15–17 h v1 1,017, L1 1,018, gegen VSP 1,068–1,075. 44
  Link-Stunden über 1,5 × Freifluss (VSP 749). Mit einem Lauf nicht vom Einfrier-Fix (§2.96) zu
  trennen.
- **Kosten:** C8-Smokes +24,5 bis +28,7 % Wandzeit je Iteration (MATSim reiht alle 4,6 Mio. Events
  jede Iteration neu ein; +3,2 GB Heap). Absolut ~+9,5 s je Iteration (≈ 40 min je 250 It.), im
  vollen Lauf kein Grund zum Kürzen (Laufzeit §2.101).
- **Limitation, User-Entscheidung C7 = A:** Clip-Regel bleibt „wohnt im Gebiet“. Auswärtige gibt es
  nur als Restkapazität, **ihre DRT-Nachfrage (Pendler, Besucher) fehlt**: +16.397 Personen
  (+39,2 %) mit mindestens einer Aktivität im Gebiet, +50.912 Wege (+38 %), davon 32.881 mit Pkw.
  Variante B (Auswärtige als Agenten) ist ein Prüfauftrag im BACKLOG.
- Ebenfalls benannt: VSP-Pläne enthalten unsere Bewohner mit anderem Verhalten (ohne DRT); ihr Fluss
  ist herausgerechnet, ihre Wirkung auf die Auswärtigen nicht.

### 2.98 v2-jsprit: feste, staubereinigte Fahrzeiten; Retimer-Prüfung; keine Umplanung im Lauf

`trägt` · feste Fahrzeiten über `backgroundTraffic` (Baseline und 1d; 1c hat keine
LMD-jsprit-Planung); die Retimer-Prüfung läuft **unabhängig vom Schalter** (siehe unten). Ergänzt
§2.77.
- **Entscheidung (User 18.11., Variante B):** jsprit plant auf einer festen Fahrzeit je Link im
  Gebiet (Mittel aller Kfz-Durchfahrten der VSP-Events mit Eintritt 07:30–21:00, nie schneller als
  Länge / min(freespeed, v_max)); Links außerhalb oder mit zu wenigen Beobachtungen nehmen Freifluss.
  2.572 Links. Dateihash und Parameter im Cache-Schlüssel.
- **Zahlen:** Quote zu Freifluss Median 1,052, p95 1,450; > Freifluss auf 100 % der Links, > 1 s
  auf 16,1 %. **Etwa die Hälfte des Median-Aufschlags ist QSim-Diskretisierung** (⌊L/v⌋ + 1 s;
  QSim-Freifluss-Median 1,003), nicht Stau. Die Diskretisierung erleben die Vans in der Simulation
  ebenfalls, deshalb bleibt sie drin (Entscheidung C5-c1). Die Tageszeit des Staus sehen die Touren
  erst in der Simulation.
- **Retimer:** Nach Verschiebung und Neuroutung prüft der Code Routendeckel, Fahrzeugende 21:00 und
  Service-Fenster und sucht sonst in 300-s-Schritten eine zulässige Abfahrt (Abbruch, wenn keine).
  C8 und L1: 0 Reparaturen, 0 Abbrüche. **Die Prüfung hängt nicht an `backgroundTraffic`:** Sie läuft
  bei jeder jsprit-Routung der Baseline-Variante (Vans), auch in Aus-Läufen und im eigenständigen
  `LMD_BASELINE` (`LmdTourRetimer.validateAndRepair` in
  `LausitzFreightPreprocessor.routeWithDurationCap`); 1d hat keinen Retimer. Die Aus-Identität
  (C8 Phase 2) hält, weil dort 0 Reparaturen anfielen. Ein Neulauf mit v1-Config und anderer Ziehung
  kann repariert werden oder abbrechen, wo v1 eine überlange Tour behalten hätte.
- **Bewusst Freifluss:** nur `ModularTourScheduler.minimumChainDurationS` (untere Schranke der
  1d-Kettendauer, so gewollt; Freifluss-Zwilling `ModularTourScheduler.java:132`). Die Kette selbst
  routet der Scheduler mit der modalen DVRP-Reisezeitschätzung (`ModularTourScheduler.java:146`,
  injiziert in `ModularDispatchModule.java:415-418`), nicht auf Freifluss.
- **Keine iterative jsprit-Neuplanung im Lauf** (Spec §4.10; Unterschied zu Hannover, §2.77).
- LMD-Folge in L1: −99 van-km (−3,7 %) gegen v1, systematisch (geänderte Plan-Fahrzeiten und Netz,
  §2.96), 41/41 Touren, 0 verspätet.

### 2.99 Verständnisläufe L1/L2/L3 (v2, je ein Seed): Zahlen, Rauschboden, Confounder

`trägt` (Richtung, Größenordnung) · `vorläufig` (Einzelseeds). Läufe auf dem Sim, je 250 It.,
Seed 1337, alle v2-Schalter an:

`Zahlen überholt` · Zahlen aus L1–L3 (beide Schalter `rebalancingDepotZones`/`drtEnforceRideCap`
aus); Stand mit Schaltern: §2.107. Inhalt unten unverändert.

| Lauf | Arm | Flotte | Ordner | Commit |
|---|---|---|---|---|
| L1 | Baseline | f120 | `DRT_BASELINE_13052025_v2_L1_base_f120_iter250_jsprit100` | `412f31b` |
| L2 | 1c | f140 | `DRT_SHAREDUSE_13052025_v2_L2_1c_f140_iter250_jsprit100` | `412f31b` |
| L3 | 1d | f130 | `DRT_MODULAR_13052025_v2_L3_1d_f130_iter250_jsprit100` | `944c15d` |

Die vollständigen Schalter stehen in `run_metadata.json` jedes Laufs (Code identisch `1faf9ec` +
Startskripte, JAR `50384d05…`), Startreports `.superpowers/sdd/…-C-…/task-L{1,2,3}-launch-report.md`.

**Rauschboden:** sd5 = Stichproben-SD der Plateaumittel der fünf v1-Seeds desselben Arms;
z = Δ / (√2 · sd5); |z| > 2 außerhalb. Nur Plateau-Statistiken haben einen Boden (§2.103).

| Kennzahl (Plateau 226–250) | L1 | v1 b120rgs | z | L2 (pax) | L3 |
|---|---|---|---|---|---|
| DRT-Fahrten | 4.126,6 | 9.181,6 | −34 | 4.021,9 | 4.004,4 |
| Wartezeit Mittel / Median | 511 / 447 s | 708 / 765 s | außerhalb | 537 / 494 s | 518 / 462 s |
| DRT-Fz-km | 25.167 | 50.344 | außerhalb | 29.159 | 25.974 |
| Modal Split Pkw / Mitf. / Rad / Fuß / ÖV (geplant) | 46,6 / 15,7 / 10,3 / 21,0 / 3,9 % | 49,7 / 23,3 / 4,1 / 16,2 / 0,5 % | alle außerhalb | ≈ L1 | ≈ L1 |
| Ablehnungen | 0,16 | 34,1 | außerhalb | 1,48 | 0,08 |

**Befunde (keine Fixes):**
- DRT-Fahrten −55 % gegen v1, **erklärt durch Tarif A** (Spike `fareA` gegen L1: +106 Fahrten,
  innerhalb des Bodens).
- Modal-Split-Verschiebung (Rad +6,2 pp, Mitfahrer −7,6 pp, Fuß +4,7 pp) nicht durch Tarif und
  Bus; **Ursache ungetestet** (Kandidaten §2.84). Hängt an der Kalibrierdrift §2.54.
- Überdimensionierte Baseline-Flotte (§2.104).
- Umweg-Schranke: 27 % über der eigenen `maxRideDuration` (§2.93).
- Spreetal außerhalb jeder Rebalancing-Zone (§2.87).
- Paket-Anfragen ignorieren ihr Zeitfenster (§2.89, C12); 1d-Frachtstopps vor 07:30 (§2.90, C17);
  Swap-Hof-Kapazität fehlt (§2.90, C18); Pooling gegen Kapsel konfundiert (§2.90, C19).
- Nachfrage-Drift: DRT-Fahrten fallen von it.50 bis it.225 um 13–15 % und beim Abschalten der
  Innovation (0,9) noch einmal um 10–11 %; das Plateau ist stabil (CV 0,4–0,5 %), sein Niveau hängt
  am Abschaltpunkt.

**Confounder (alle zugleich geschaltet, ein Seed je Arm trennt sie nicht):** Einfrier-Fix, Tarif A,
Bus, Betriebsfenster + Heimfahrt, virtuelle Halte, Umweg-Schranke, Haltezeiten 28/18 s, DRT-02/03/04,
Hintergrundverkehr; in L2 zusätzlich χ-Summenform, additives Laden, Paket-Tür-Zugang und
Tarifbefreiung; in L3 `modularDispatch=v2` und der neu gelöste jsprit-Plan. Dazu die Flottengrößen:
L2 f140 und L3 f130 gegen L1 f120 (L2 +596 km, L3 +437 km Rebalancing + Heimfahrt allein durch die
größere Flotte).

### 2.100 Fahrleistungsanteile: was die „5,2 %“ sind, und die v2-Werte

`trägt` · Definitionen für Paper und Pitch. Quelle: Events it.250 (`entered link` × Länge) und
Plateau-KPIs; Prüfsummen gegen `drt_vehicle_stats` und `pkm_modestats` exakt.

`Zahlen überholt` · v2-Zahlen aus L1–L3 (beide Schalter aus); Stand mit Schaltern (Anteile, Paare
1c/1d gegen Baseline): §2.107. Definitionen unten gelten weiter, Inhalt unverändert.
- **Die „5,2 %“ (CL27, „dedicated LMD vehicles accounted for only 5.2 % of total vehicle mileage“)
  sind LMD / (DRT + LMD) Flotten-km**, kein Anteil an der gesamten Fahrleistung. CIRP27 archiviert
  `lmd_km_share` = 0,0517 (S1 f120, n = 5).
- **Fracht-Anteil an den Flotten-km (Frame des Users: Pax-km fallen relativ zur Fracht).** Fracht =
  Vans (Baseline), reine Paketfahrten + Leerfahrten zu Paketdepots (1c), Anfahrt + beladen +
  Rückfahrt (1d); it.250:

| Arm | v2 | v1 s1337 |
|---|---|---|
| Baseline | 9,35 % | 5,10 % (n = 5: 5,17 %) |
| 1c | 12,0 % (13,5 % inkl. gemischter km) | 5,8 % |
| 1d | 3,6 % | 2,6 % (n = 5: 2,55 %) |

  Der Anstieg kommt von halbierten DRT-km (Tarif A), nicht von mehr Fracht-km (L1: LMD −3,7 %).
- **Anteil an der gesamten Straßen-Kfz-Fahrleistung** (Pkw + DRT + LMD + Bus), it.250: (DRT + LMD)
  Baseline 6,71 % (v1) → 3,80 % (v2), im Gebiet 11,94 → 6,84 %; 1c 3,99 %, 1d 3,57 %. Fracht allein:
  0,355 / 0,478 / 0,129 % (v2 Baseline/1c/1d).
- **Absolute Flotten-km gegen die Baseline (v2, Plateau):** 1c **+5,0 %** (29.159 gegen 27.769 km,
  z 2,1); 1d **−6,5 %** (25.974 km, z −2,9; z mit den v1-Seed-Böden n = 5 als Näherung). Mechanismus 1c: Die Paketlast kostet die DRT-Flotte
  1,34 × die ersetzten Van-km (1.921 km reine Paketfahrt + 1.568 km leer zu Depots), weil die
  Flotte bei v2-Nachfrage leer steht. 1d: 0,36 × (eine Depotfahrt je Tour statt je Segment).
  v1 zum Vergleich: 1c n = 5 +1,3 %, 1d n = 5 −1,7 %.
- **Ein Seed je Arm trennt die Confounder nicht** (§2.99: Flottengröße, Pooling §2.90 C19,
  Dispatch). Pitch-Sätze müssen das Paar und die Definition nennen; „9,4 % Anteil“ ist keine
  Einsparung.

### 2.101 Laufzeit v2 gegen v1: Maschinenzustand, kein Code- oder Modelleffekt

`trägt` · Iterationsspanne BEGIN it.0 → END it.250 auf dem Sim: L1 3,50 h, L2 3,70 h, L3 3,89 h
gegen v1 `b120rgs` 9,11 h.
- Der Unterschied ist **schon in it.0 mit identischen Startplänen** da: Mobsim v1 53 s, alle
  v2-Smokes 24–31 s (auch `gB_base_off` mit allen Schaltern aus, Events = v1), L1 41 s (mit
  Hintergrundverkehr). Gleiche JVM, gleiche Maschine, gleiche MATSim-Version, Config bis auf Pfade
  gleich. Er verteilt sich proportional über alle Betriebsstunden. Die hbus-Spikes mit Code aus der
  v1-Zeit (12.–17.11., nacheinander auf derselben Maschine) brauchten in it.0 dagegen 86–94 s: Die
  Streuung je Maschinenzustand ist also groß.
- **Laufzeittest 2026-11-24 (Sim, back-to-back, 3 It. je Arm):** der exakte `b120rgs`-JAR (v1,
  Klon 101e093) und der v2-Code mit allen Schaltern aus laufen heute gleich schnell: Mobsim it.0
  30 s in beiden Armen; derselbe JAR brauchte im September für dieselbe it.0 53 s (Scores it.0 und
  QSim-Fahrzeugprofil je Stunde identisch mit `b120rgs`). v1 und v2-aus sind heute in it.0–3
  in jeder gedruckten Ziffer gleich.
- **Folge:** Der Unterschied ist **Maschinenzustand**, weder Code noch Modell. Der Sim war im
  September und 12.–17.11. etwa 1,7-mal langsamer, seit ~18.11. schnell; die Ursache ist unbekannt.
  „v2 3,5 h gegen v1 9,1 h“ ist keine Aussage über v2; Laufzeiten nur back-to-back vergleichen.
- **Betrieb L1r–L3r (§2.107):** zwei native JVM-Abstürze am identischen PC `jvm.dll+0x8ddfef` in
  einem ZGC-Worker (L1r it.223, L2r it.62; seit dem Windows-Update 26H2, davor bei `+0xc520`,
  §2.102), je einmal von der Startkette wiederholt; Ergebnisse unberührt, keine GC-Entscheidung bisher.
  L3r-Laufzeit nicht vergleichbar: it.0–69 liefen über Windows-EcoQoS der fensterlosen Aufgabe auf
  E-Kernen (~158 s/It.), danach ~61 s/It.

**Nebenbefund Reproduzierbarkeit (C23):** Der Wiederholungslauf mit dem `b120rgs`-JAR reproduziert
`b120rgs` nur bis it.0; ab it.1 weicht er ab (avg_executed 73,26 heute gegen 76,04). Mögliche
Ursachen: Thread-Nichtdeterminismus unter Last (vgl. §2.102) oder eine Eingabe außerhalb der
Config, die sich seit September geändert hat (nicht geprüft). Für v1-Läufe gilt damit keine
Behauptung „exakt reproduzierbar“; Vergleiche über Statistiken und den Seed-Boden.

### 2.102 Determinismus: gleicher Seed ist nicht bytegleich

`trägt` · 2026-11-23 (C13). L2 stürzte bei it.125 nativ ab (ZGC-Worker, bekannter Maschinendefekt
des Sim, ~1 von 8 Läufen) und lief unverändert neu.
- **Vergleich it.0–124:** alle Statistikdateien gleich außer it.48: eine Etappe 1 s länger, ein
  Score +0,005 utils bei einer Person; ab it.49 wieder alles gleich.
- **Events:** Die Reihenfolge innerhalb einer Sekunde unterscheidet sich (12-Thread-QSim); die Menge
  der Events je Zeitschritt ist gleich.
- **Folge:** Auf dem Sim keine Behauptungen „bytegleiche Events“; verglichen werden Statistiken oder
  Event-Mengen je Zeitschritt. Die Startketten wiederholen einen Lauf nach nativem Absturz einmal
  automatisch.

### 2.103 Plateau gegen letzte Iteration

`trägt` · Plateau = It. 226–250 (Innovation ab 0,9 aus). Jede KPI-Zeile trägt ihre Basis
(`coverage`: `plateau` 226–250 oder `final_iteration` 250).
- Nur die Iterationsstatistiken (Fahrten, Wartezeit, Fz-km, Modal Split geplant, Score) sind
  Plateaumittel und haben einen Seed-Boden (§2.99).
- **Event-basierte Kennzahlen gelten nur für it.250 und haben keinen gemessenen Seed-Boden**:
  Kern/Umland-Wartezeit, Fußwege, Umwege, Bedienspitze, Fahrleistungsklassen, Depotzustand,
  `stuckAndAbort`. Kosten rechnen konsistent auf `*_final_iteration`.
- Letzte Iteration und Plateaumittel nie mischen.

### 2.104 Flottengröße v2: überdimensioniert, nicht neu bemessen

`vorläufig` · Limitation (User 2026-11-24: Variante A jetzt; Flottenraster/Rekalibrierung später,
wenn das Grundmodell fertig ist).

`Zahlen überholt` · Zahlen aus L1–L3 (beide Schalter aus); Stand mit Schaltern: §2.107 und die
Kernaussagen am Ende dieses Abschnitts. Inhalt sonst unverändert.
- Die Flotten sind die v1-Betriebspunkte (f120/f140/f130), bemessen auf v1-Nachfrage (~9.200
  Fahrten). Bei v2-Nachfrage (~4.100) stehen in L1 zur Spitze 51,5 Fz im Fahrgastbetrieb gegen
  63,8 im Leerlauf (1.790 Leer-Fz-h/Tag).
- Folgen: Wartezeiten, Leerfahrtanteil und alle Kennzahlen je Fahrzeug oder km sind gegen v1 durch
  die Flotte mitbestimmt; die Fracht findet immer ein freies Fahrzeug (L3: Budget bindet nie).
- 1c ist anders: Die morgendliche Paketwelle nutzt bis zu 127 von 140 Fahrzeugen.
- **Kernaussagen mit beiden Schaltern (L1r–L3r, it.250, §2.107):**
  - „Baseline überdimensioniert“ **gilt weiter**: Nachfrage ~5.100 statt ~4.100 Fahrten (Plateau
    5.077,3); Spitze 65,6 Fz im Fahrgastbetrieb um 15:10 bei 54,4 leer, Minimum leer 08–18 h 42,9;
    1.600,9 Leer-Fz-h/Tag.
  - „Die Fracht findet immer ein freies Fahrzeug (1d)“ **gilt weiter**, mit halber Reserve: Budget
    bindet nie, Minimum leer 07–12 h 15,3 statt 32,3 (L3r-Bericht C28).
  - „1c: bis zu 127 von 140“ **überholt**: 133,5 von 140 um 08:00, Minimum leer 6,5 (L2r-Bericht
    C23); „überdimensioniert“ gilt für 1c nur noch nachmittags (Fahrgastspitze 64,9 um 15:45).

### 2.105 v2-Baustein Spreetal-Depotzone im Rebalancing (B8b)

`trägt` · 2026-11-25 · Schalter `rebalancingDepotZones=true` (Default `false`), Commit `fce7223`;
in L1r–L3r an. Umsetzung von §2.87 (User 2026-11-24, B8b = A).
- **Mechanik:** Die Rebalancing-Zonen bleiben MATSims Quadratraster; der Zellfilter lautet jetzt
  „schneidet das Bediengebiet **oder** enthält den To-Knoten eines Flotten-Startlinks“. Auf
  v2-Daten liegt nur `-180240646` (Spreetal: Flottendepot, 1d-Swap-Hof, 1c-Tür-Abhollink) in keiner
  Zone; hinzu kommt genau Zelle 87 (47 → 48 Zonen), die Gebietszonen behalten Id und Links. Eine
  reine Depotzelle hat keine Abfahrten, also Ziel 0: ihre leeren Fahrzeuge sind Überschuss, Nachfrage
  wird nicht erfunden. Anfragegebiet, Halte, Depotort, Flottendatei und `DepotHomingStrategy`
  unverändert. Alle Zonen-Konsumenten (Zielrechner, Strategie, Tick-Recorder, 1c-Pax-Schätzer,
  `DrtZoneTargetLinkSelector`, `PreviousIterationDrtDemandEstimator`) lesen dieselbe erweiterte
  Zonenmenge; 1d nutzt die modale Strategie der Baseline.
- **Aus = bytegleich** (37/37 Dateien; 1d nur Reihenfolge gleichsekündiger `personMoney`-Events,
  §2.102). Laufzeitschalter ohne Wirkung auf `DrtInputsFingerprint` und jsprit-Cache-Schlüssel;
  `run_metadata.json` `rebalancing_depot_zones`. Startlog: `rebalancingDepotZones: 7 depot links,
  1 of them in no service-area zone [-180240646]; zones 47 -> 48, added depot-only cells [87]`.
- **Smoke S4 (it.3, beide Schalter an):** 0 `outside`-Zeilen in den Ticks (L-Smokes 41); 17 / 20 /
  20 Umsetzungen aus Zone 87 (Baseline/1c/1d), alle am 06:30-Tick; Spreetal-Leer-Fz-h 08–18 h
  0 / 0 / 1,5 (L1-Smoke 159,5, L2-Smoke 73,0, L3 it.3 126,5).
- **Volle Läufe (it.250, Ereignisse, kein Boden):**

| | L1 → L1r | L2 → L2r | L3 → L3r |
|---|---|---|---|
| Spreetal-Leer-Fz-h am Depot 08–18 h | 131,6 → 0,0 | 71,6 → 0,0 | 102,9 → 0,3 |
| Tick-Zeilen `outside` / Zone 87 | 41 / 0 → 0 / 8 | 41 / 0 → 0 / 8 | 41 / 0 → 0 / 11 |
| Umsetzungen aus Zone 87 um 05:30 / 06:00 / 06:30 (nur Lr) | 4 / 5 / 7 | 2 / 1 / 16 | 1 / 2 / 13 |
| Spreetal-Fz, die das Depot verlassen; Median erste Abfahrt | 10 von 17, 15:42 → 17 von 17, 06:00 | 16 von 20, 09:16 → 20 von 20, 06:30 | 11 von 18, 08:15 → 18 von 18, 06:30 |
| Fahrgastfahrten der Spreetal-Fz (Tag) | 266 → 720 | 425 → 714 | 379 → 641 |

  Im vollen Lauf verteilt sich die Freigabe auf drei Ticks (Smoke: alle um 06:30); je ein Fahrzeug
  verlässt das Depot vorher mit einer Fahrgastfahrt (L1r 05:19, L2r 05:23). Rückkehr nur über die
  Heimfahrt ab 23:00. L3r: zwei weitere Umsetzungen (09:30, 10:00) sind die Fahrzeuge, die nach
  `spreetal_t1`/`spreetal_t0` am Spreetal-Hof zurücktauschten; in L3 standen sie außerhalb jeder Zone.
- **Was das nicht belegt:** Welche Fahrten die Spreetal-Fahrzeuge bedienen, ist kein Gegenfaktum;
  bei nicht bindender Flotte hätte ein anderes leeres Fahrzeug sie genommen. Wartezeit- und
  Nachfrageänderung sind mit §2.106 konfundiert (§2.107).
- **Limitation Spreetal-Umfeld (L1r-Bericht C3):** B8b macht die Spreetal-Fahrzeuge zu
  Kernkapazität, nicht zu Spreetal-Kapazität. Fahrgastfahrten mit Start oder Ziel in den Zonen
  77/78/87, Wartezeit-Mittel: L1r 430 → 514 s (n 68 → 52), L2r 449 → 627 s (n 41 → 33), L3r 472 →
  583 s (n 50 → 58). Eine Iteration, kleines n, kein Boden.
- **1d-Nebenwirkung (L3r-Bericht C27):** Die freigesetzten Spreetal-Fahrzeuge stehen zum Release 07:16 im Kern
  und fahren 11 der 54 Kapseltouren (L3: 2), davon 8 der 13 an hoy_nord. Touren ohne Anfahrt 8 → 2;
  Anfahrt 165,0 → 187,5 km (+22,5 km, +13,6 %), beladen und Rückfahrt unverändert. Zustellung
  unberührt: 6.052/6.052, letzte Tour fertig 10:55:38, erster Stopp je Tour Median +7 s. Bei vier
  der sechs Touren mit neuer Anfahrt (nicht Spreetal) ist die Ursache (mehr Morgennachfrage oder
  B8b) nicht trennbar.

**Limitation C21 (L2r-Bericht; 1c): Das Spreetal-Paketdepot verliert seine Fahrzeuge**

`Limitation` · User 2026-11-25, Variante A: B8b bleibt, kein Mindestbestand in Spreetal; kein Neulauf.
- **Befund (L2r gegen L2, it.250):** Keines der 27 Spreetal-Paketsegmente wird von
  Spreetal-Fahrzeugen abgeholt (L2: 20), weil B8b sie 05:30–06:30 umsetzt. Abholverzug Mittel
  396 → 4.234 s, max 975 → 29.209 s; 17 von 27 verspätet, 10 um mehr als 1 h; größte Verspätung
  gegen `latestPickupTime` 28.009 s (**7,8 h** Verspätung gegen die Frist, nicht der Abholverzug:
  der größte Abholverzug ist 29.209 s = 8,1 h; `parcel_spreetal_652`, angefragt 09:30, eingeplant
  17:20). Letzte Abholung 09:52 → 17:37, letzte Zustellung 12:05 → 17:48. Die Segmente warten
  uneingeplant mit je einer χ-Bewertung (L2: 9–14): Kandidatenmangel, keine χ-Schleife; der Schritt
  in der Kandidatensuche ist erschlossen, nicht im Code verfolgt.
- **Keine KPI zeigt es:** Zustellquote unverändert 0,998843 (alle vor 21:00); die mittlere Zeit bis
  zur Zustellung fällt sogar (2.197 → 1.935 s), weil die übrigen fünf Depots gewinnen. Unter einer
  späteren Frist oder einem engeren Paketfenster würde es scheitern.
- **Begründung des Users (sinngemäß):** Das Spreetal-Depot ist ohnehin synthetisch; dass es sich
  leert, ist optimierter Betrieb und kein unrealistisches Artefakt. 1c durch einen künstlichen Fix
  (Mindestbestand) zu schwächen, ist nicht sinnvoll.
- Paket-Gegenstück zur Spreetal-Umfeld-Limitation oben; zusammen mit C12 (§2.89) lesen.

### 2.106 v2-Baustein Fahrzeitschranke für Mitfahrende (`drtEnforceRideCap`)

`trägt` · 2026-11-25 · Schalter `drtEnforceRideCap=true` (Default `false`), Commit `e0f71ea`; in
L1r–L3r an. Umsetzung von §2.93 (User 2026-11-24, Variante B).
- **Änderung gegen §2.93:** MATSim (drt 2025.0) prüft `maxRideDuration` nur für die eingefügte
  Anfrage (`CostCalculationStrategy.RejectSoftConstraintViolations.calcCost`; der in §2.93 genannte
  Name `violatesMaxRideDuration` existiert in 2025.0 nicht). Angenommene Fahrgäste schützte nur der
  Slack aus `latestArrival` = min(latestStart + maxRide, Buchung + 1,5 × direkt + 1.200 s)
  (`DefaultOfferAcceptor`); eine spätere Einfügung durfte eine Fahrt um bis zu maxWaitTime = 1.200 s
  über ihre Schranke strecken (L1 max +1.133 s). **Jetzt** ist jede Einfügung unzulässig, die einen
  eingeplanten, am Halt stehenden oder an Bord befindlichen Fahrgast über seine eigene
  `maxRideDuration` hebt (Budget max(0, maxRide − geplante Fahrt)).
- **Umsetzung:** je DRT-Modus zwei QSim-Overrides (`RideCapEntryFactory`,
  `RideCapCostCalculationStrategy` um die native Strategie; die Wahl unter zulässigen Einfügungen
  bleibt nativ), wirksam in Baseline, 1c (auch im χ-Vorfilter) und 1d; Haltezeiten aus dem modalen
  `StopTimeCalculator`. Aus = bytegleich (70/72 Event-Dateien, 2 1d-Dateien sortiert gleich,
  §2.102). Kein Fingerprint-/jsprit-Effekt; `run_metadata.json` `drt_enforce_ride_cap`. KPI-Zeilen
  (it.250): `ride_cap_rides`, `ride_over_cap_share_scheduled`, `ride_over_cap_share_realized`,
  `ride_over_cap_over_60s_share_realized`, `ride_over_cap_over_300s_share_realized`,
  `ride_over_cap_max_excess_s_realized`.
- **Pakete nicht gedeckelt:** `parcel_`-Personen (1c) und 1d-Frachtmodule fallen nicht unter die
  Schranke. Eine 1c-Paketeinfügung wird aber abgelehnt, wenn sie einen Fahrgast über seine Schranke
  streckt. L2r: 0 von 956 Segmenten über Schranke, Paket-Fahrzeit Mittel 526 → 536 s (der Art nach
  unverändert); 1d-Frachtfahrten tragen keinen Fahrgast.
- **Smoke S4 (it.3):** realisiert über Schranke 0,74 / 1,12 / 1,17 % (Baseline/1c/1d), > 300 s 0,
  max +44,5 / +56,5 / +64,7 s; ohne Schranke L1-Smoke 21,2 %, L2-Smoke 21,8 %.
- **Volle Läufe (it.250, Fahrgäste mit endlicher Schranke, kein Boden):**

| | L1 → L1r | L2 → L2r | L3 → L3r |
|---|---|---|---|
| Fahrten mit Schranke | 4.114 → 5.081 | 3.998 → 4.841 | 3.993 → 5.057 |
| realisiert über Schranke | 1.119 (27,2 %) → 64 (1,26 %) | 1.051 (26,3 %) → 65 (1,34 %) | 1.111 (27,8 %) → 64 (1,27 %) |
| davon > 60 s / > 300 s | 967 / 534 → 1 / 0 | 912 / 431 → 0 / 0 | 946 / 488 → 1 / 0 |
| größte Überschreitung | +1.133,4 → +64,9 s | +1.154,8 → +51,3 s | +1.096,1 → +62,8 s |
| bei Einplanung über Schranke | 22 → 24 | 31 → 36 (max +541 s, L2r-Bericht C24) | 37 → 27 |
| Fahrten > 2 × ungeteilte Fahrzeit | 921 → 39 | 839 → 41 | 919 → 34 |
| über oberem Befragungsquartil, alle Klassen | 26,1 → 6,4 % | 26,0 → 6,0 % | 27,0 → 6,5 % |
| dto., 10-min-Klasse | 25,9 → 10,1 % | 23,7 → 9,7 % | 28,5 → 11,2 % |

- **Rest ~1,3 % unter ~65 s:** Ausstiegszeit (die Einfügeprüfung misst Halt-Abfahrt bis
  Halt-Ankunft, die Events enthalten den Ausstieg) plus Abstand zwischen Router- und QSim-Fahrzeiten;
  kein Leck. L1r: 64 Fahrten, zusammen 676 s auf 53 Fahrzeugen.
- **Befragungskriterium (Spec §4.12):** „höchstens wenige Prozent über dem oberen Quartil“ ist über
  alle Klassen erfüllt (6,0–6,5 %). Die 10-min-Klasse (9,7–11,2 %) lässt die Schranke selbst zu
  (α = 2: bei 7,5–12,5 min direkt bis 12,5 min Verlängerung, Quartil 10 min), Parameterwahl, kein
  Defekt. Ob „wenige Prozent“ je Klasse gelten muss, ist eine offene User-Frage (L1r-Bericht C5).
- **Durch Mechanismus der Schranke zurechenbar** (B8b kann Fahrten nicht über die Schranke hinaus
  kürzen), Plateau: Fahrzeit im Fahrzeug −151 / −155 / −159 s, Fahrtweite −1,28 / −1,33 / −1,39 km
  bei gleicher Direktweite (L1r), Teilungsfaktor −0,54 / −0,39 / −0,58. Die Schranke senkt das
  Pooling (L1r-Bericht C4): km je Fahrt +2,9 % (L1r), Pooling-Rate unverändert.
- **Review-DC-Beobachtung 6 (Budget 0 friert Einfügungen ein):** kein Hinweis über volle Läufe.
  Ablehnungen je Iteration folgen L1/L2/L3 (Laufsummen 2.811 gegen 2.511, 3.159 gegen 3.216, 2.792
  gegen 2.436, jeweils bei mehr Fahrten), Plateau 0,08 / 0,40 / 0,16.
- **Hinweis χ-Gate:** Die Schranke ändert die χ-Blockzähler nicht (das χ-Gate entscheidet vorher).
  In 1c zählen Paketeinfügungen, die die Schranke danach ablehnt, aber als χ-Bewertung und
  Wiederholung: `chi_detour_evaluations_total` S4 9.171 gegen 7.930 (+16 %), L2r it.250 5.869
  gegen 5.366 (+9,4 %; ohne Spreetal +15,1 %), Wiederholungen +11,4 %; im vollen Lauf mit +20 %
  Fahrgästen konfundiert. Die Verteilung „kleinster erreichbarer Umweg je Segment“ enthält damit
  auch schrankenunzulässige Kandidaten; 1c-Vergleiche an/aus sind dort nicht gleichartig. **In 1d
  (L3r-Bericht C29)** gibt es keinen χ-Zähler, und von der Schranke abgelehnte Einfügungen werden nirgends
  geloggt; Stellvertreter sind nur Ablehnungen und das Wartezeitprofil.
- **Lesehinweis C24:** `ride_over_cap_share_scheduled` enthält in 1c die Paket-Haltezeit. Das
  Scheduled-Event setzt `pickupTime` auf den Stoppbeginn; steigt ein Fahrgast an einem Halt mit
  Paketabgabe zu (Haltezeit bis 600 s), zählt die Wartezeit am Halt mit (L2r max +541 s; Fall
  `drt_652`: realisierte Fahrt 1.591 s < Schranke 1.635 s). Kein Leck. In 1d tritt es nicht auf
  (max +17,6 s).

### 2.107 Verständnisläufe L1r/L2r/L3r (beide Schalter an)

`trägt` (Richtung, Größenordnung) · `vorläufig` (Einzelseeds, geborgter Boden). Läufe auf dem Sim
2026-11-24/25, je 250 It., Seed 1337; Schalter wie L1–L3 (§2.99) plus
`rebalancingDepotZones=true,drtEnforceRideCap=true`. Ersetzt §2.99, §2.100 und §2.104 für jede
Aussage über den aktuellen v2-Stand.

| Lauf | Arm | Flotte | Ordner | Commit / JAR | Versuch |
|---|---|---|---|---|---|
| L1r | Baseline | f120 | `DRT_BASELINE_13052025_v2_L1r_base_f120_iter250_jsprit100` | `ecb54ae` / `78a6bcf4…` | 2 (1: nativer Absturz it.223) |
| L2r | 1c | f140 | `DRT_SHAREDUSE_13052025_v2_L2r_1c_f140_iter250_jsprit100` | `ecb54ae` / `78a6bcf4…` | 2 (1: nativer Absturz it.62) |
| L3r | 1d | f130 | `DRT_MODULAR_13052025_v2_L3r_1d_f130_iter250_jsprit100` | `d76d766` / `78a6bcf4…` | Neustart (1. Lauf bei it.216 mit `STATUS_CONTROL_C_EXIT` beendet) |

`78a6bcf4…` ist der Code-Fingerprint in `run_metadata.json` (JAR-SHA-256 `0C1264C0…` = S4-JAR);
`d76d766` ist nur die neue Startkette, der Java-Code ist seit `ecb54ae` unverändert. jsprit: L1r
HIT, L3r HIT `modular-65c220c99bbdf629` (Plan strukturgleich zu L3: 54 Touren, 0 mit anderer
Stopp- oder Paketzahl); 1c ohne jsprit. Abgebrochene Versuche (`*_CRASH1`, `*_ABORT1`) nicht
ausgewertet. Auswerteberichte `.superpowers/sdd/…-C-…/task-L{1,2,3}r-eval-report.md`.

**Rauschboden** wie §2.99: sd5 der fünf v1-Seeds desselben Arms, z = Δ / (√2 · sd5); Paare zwischen
Armen z = Δ / √(sd5_a² + sd5_b²). Geborgt (v1 bei ~9.200 Fahrten, kein v2-Seed-Fächer): z nahe 2 ist
schwach, der ÖV-Boden (v1-Anteil 0,5 %) nicht repräsentativ.

**Drei Arme mit beiden Schaltern:**

| Kennzahl | Basis | L1r Baseline f120 | L2r 1c f140 | L3r 1d f130 |
|---|---|---|---|---|
| Flotten-km DRT (+ LMD) | Plateau (DRT) + fester Plan (LMD) | 34.453,8 | 34.397,0 | 33.196,5 |
| DRT-Fz-km | Plateau | 31.851,4 | 34.397,0 | 33.196,5 |
| LMD-Van-km | it.250 (fester Plan) | 2.602,4 | 0 | 0 |
| Fahrgast-DRT-Fahrten | Plateau | 5.077,3 | 4.821,7 | 5.069,8 |
| Ablehnungen | Plateau | 0,08 | 0,40 (inkl. Pakete) | 0,16 |
| Wartezeit Mittel / Median | Plateau | 490,3 / 413,7 s | 510,9 / 450,2 s | 497,2 / 426,2 s |
| Walk-Fallback-Wege | it.250 | 939 | 935 | 975 |
| Pakete zugestellt / angeboten | it.250 | 6.052 / 6.052 (Vans) | 6.045 / 6.052 (Stopp 848) | 6.052 / 6.052 |
| Fracht / (DRT + LMD) Flotten-km (§2.100) | it.250 | 7,52 % | 10,3 % (11,2 % inkl. gemischter km) | 2,87 % |
| Fracht-km / ersetzte Van-km | it.250 | 1 | 1,36 × | 0,37 × |

**Gegen L1/L2/L3 (Δ = Lr − L, gleicher Seed):**

| Kennzahl | Basis | L1 → L1r | L2 → L2r | L3 → L3r |
|---|---|---|---|---|
| Fahrgast-DRT-Fahrten | Plateau | 4.126,6 → 5.077,3 (+23,0 %, z 6,4) | 4.021,9 → 4.821,7 (+19,9 %, z 8,4) | 4.004,4 → 5.069,8 (+26,6 %, z 11,8) |
| Wartezeit Mittel | Plateau | 511,4 → 490,3 s (−4,1 %, z −4,2) | 536,9 → 510,9 s (−4,8 %, z −5,0) | 518,3 → 497,2 s (−4,1 %, z −7,0) |
| Fahrzeit im Fahrzeug | Plateau | 1.343,3 → 1.192,1 s (z −21) | 1.345,1 → 1.190,2 s (z −20,5) | 1.350,9 → 1.191,8 s (z −20,7) |
| DRT-Fz-km | Plateau | 25.167 → 31.851 (+26,6 %, z 8,2) | 29.159 → 34.397 (+18,0 %, z 12,1) | 25.974 → 33.197 (+27,8 %, z 21,3) |
| Leerfahrtanteil | Plateau | 17,16 → 15,80 % (z −8,8) | 22,6 → 20,0 % (z −7,5) | 21,8 → 18,9 % (z −8,3) |
| DRT-Anteil geplant | Plateau | 2,47 → 3,12 % (z 6,3) | 3,02 → 3,58 % (z 8,5) | 2,35 → 3,12 % (z 14,9) |
| Score avg_executed | Plateau | +0,06 (z 2,1) | +0,06 (z 1,4) | +0,10 (z 3,9) |
| Bedienspitze Fahrgast | it.250 | 51,5 → 65,6 Fz | 51,7 → 64,9 Fz | 47,8 → 69,6 Fz |
| Fracht-Anteil (§2.100) | it.250 | 9,35 → 7,52 % | 12,0 → 10,3 % | 3,62 → 2,87 % |

- **Der km-Zuwachs ist überwiegend Nachfrageantwort:** DRT-km = Fahrten × km je Fahrt, L1r
  1,230 × 1,029, L2r 1,161 × 1,016 (je Fahrt inkl. Pakete), L3r 1,266 × 1,0095. In it.0 (identische
  Pläne) lag km je Fahrt +7–8 % / +2,8 % / +6,6 % höher.
- **Der Wartezeitgewinn schrumpft** vom Smoke (S4 it.3: −14 bis −18 %) auf −4 bis −5 % im Plateau,
  weil die Nachfrage in die frei gewordene Kapazität wächst.
- **Fracht-Anteile fallen**, weil die DRT-km steigen, nicht weil sich Fracht-km ändern (Baseline
  LMD-Plan identisch; 1d Anfahrt +22,5 km, §2.105).

**Paare gegen die Baseline (Flotten-km DRT + LMD):**

| Paar | alt: L − L1 (Plateau) | neu: Lr − L1r (Plateau) | neu: it.250 |
|---|---|---|---|
| 1c − Baseline | +1.390 km (+5,0 %, z 2,1) | −56,8 km (−0,16 %, z −0,09) | −435,7 km (−1,26 %, z −0,54) |
| 1d − Baseline | −1.795 km (−6,5 %, z −2,9) | −1.257,3 km (−3,65 %, z −2,0) | −1.184,4 km (−3,42 %, z −1,9) |

- **1c gegen Baseline: Vorzeichen kippt, Differenz im Boden.** Die Frachtseite ist unverändert
  (1,36 × die ersetzten Van-km; L2 1,34 ×). Gekippt haben zwei Dinge: (1) L2r trägt 5,0 % weniger
  Fahrgastfahrten als L1r (−255,6, z −2,1; alt −2,5 %, z −0,8), Fz-km in Fahrgast- und gemischten
  Fahrten −1.352,7 (it.250; alt −219); (2) der Flottengrößen-Confounder ist weg: Rebalancing +
  Heimfahrt +21,8 km (alt +596), weil B8b in L1r 577 km zusätzliches Rebalancing erzeugt, während
  die Spreetal-Fahrzeuge in 1c schon vorher Pakete fuhren. km je Leistung (Fahrgastfahrten + Pakete)
  weiter +2,2 % (alt +6,2 %). **Weder als Einsparung noch als Mehrfahrleistung darstellen:** Die
  gleichen Flotten-km kommen aus weniger Fahrgästen, nicht aus billigerer Fracht. Ein Seed je Arm.
- **1d gegen Baseline: Vorzeichen hält, Größe −30 %, am Rand des Bodens (L3r-Bericht C26).** Frachtseite
  unverändert: 0,37 × Van-km (alt 0,36 ×), −1.642,6 km (alt −1.665). Geändert hat sich die
  Fahrgastseite: L3 trug 3,0 % weniger Fahrgastfahrten als L1, L3r gleich viele wie L1r (−7,6;
  −0,15 %, z −0,1); Fz-km mit Fahrgast an Bord +372,0 (alt −760); Rebalancing + Heimfahrt −61,3 km
  (alt +437). Lesart: 1d fährt 3,65 % weniger Flotten-km als die Baseline (Plateau, z −2,0, auf
  geborgtem Boden kein robustes „außerhalb“); die Einsparung ist die Frachtseite.
- **L3r gegen L2r:** Fahrgastfahrten +248 (+5,2 %, z 2,7), Wartezeit −13,7 s (z −3,2), DRT-km −1.200
  (−3,5 %, z −3,1).

**Nachfrage +20–27 % mit beiden Schaltern:**
- Die Aussage aus §2.83/§2.99 „Tarif A trägt die ganze DRT-Halbierung, die übrigen v2-Schalter
  bewegen keine DRT-Zahl“ **gilt so nicht mehr**: L1r liegt 1.056,5 Fahrten über dem Spike `fareA`
  (4.020,8). Gegen v1 b120rgs (9.181,6) fehlen mit beiden Schaltern 44,7 % statt 55 %.
- Welcher Schalter die Nachfrage treibt, trennen die Läufe nicht (je ein Seed, kein
  Ein-Schalter-Arm). Die Fahrzeit im Fahrzeug sinkt in Sekunden 6- bis 7,5-mal so stark wie die
  Wartezeit, was die Schranke zum plausibleren Treiber macht; das ist ein Größenordnungsschluss,
  Nutzengewichte ungeprüft, nichts getestet.
- Aufbau: it.0 (nahezu) identisch, danach wachsend, bei it.200–224 +17–22 %, im Plateau +20–27 %. Die
  Nachfrage-Drift ist der Art nach unverändert (Spitze um it.50–99, Abfall bis it.225 und beim
  Abschalten der Innovation); das Plateau-Niveau hängt am Abschaltpunkt (§2.99).

**Morgenreserve (it.250):**
- 1c (L2r-Bericht C23): 133,5 von 140 Fahrzeugen im Einsatz um 08:00 (Fahrgast 56,5, Fracht 71,0,
  Rebalancing 6,1), Minimum leer 07–12 h 6,5, zehn 5-min-Slots unter 10 leer (L2: 127,2 um 09:30,
  Minimum 12,8). In der Paketwelle ist die Flotte fast erschöpft.
- 1d (C28): 114,7 von 130 um 08:00, Minimum leer 07–12 h 15,3 (L3: 97,7 um 08:30, Minimum 32,3).
  Das Budget bindet weiter nie (0 blockiert, 0 Dringlichkeit, 0 Overrides); die Verfallkette
  (§2.90, MOD-01) bleibt ungeprüft.
- Baseline: Minimum leer 08–18 h 42,9 (L1 59,7); weiter überdimensioniert (§2.104).

**Weitere Befunde (it.250, ohne Boden):**
- Spreetal-Umfeld und Spreetal-Pakete: §2.105.
- 1d-Umland verliert (C30): Umland-Wartezeit 7,27 → 7,63 min, Kern 9,62 → 9,40 min; 8 von 19
  Zonen schlechter; Ursache nicht trennbar. L1r: Kern und Umland besser (−0,46 / −0,34 min); L2r:
  Umland flach (−0,05 min).
- Alle Fahrzeuge enden am eigenen Depot-Link, Restweg 0 km; Plateau-CV der Fahrten 0,13 / 0,19 /
  0,16 %. L2r it.0: einmalig 1 Segment (9 Pakete) verfallen (L2r-Bericht C25), ab it.1 sauber.

**Confounder:** wie §2.99, dazu beide neuen Schalter gleichzeitig. Mechanistisch zurechenbar sind
nur die Schranken-Größen (§2.106) und die Spreetal-Leerstunden (§2.105); Wartezeit, Nachfrage,
χ-Anstieg, Anfahrt-Plus in 1d und Morgenreserve sind konfundiert.

---

### 2.108 1c: Aufzeichnung je angenommener Paket-Einfügung

`trägt` (Definitionen, durch Tests belegt) · `vorläufig` (Befund Andocken: ein Mini-Lauf und der
MATSim-Quelltext, Häufigkeit in echten Läufen ungemessen). Code 2026-11-26, Branch
`dashboard-v2-fixes`: `AcceptedInsertionLog`, `RecordingRequestInsertionScheduler`,
`ScheduleSnapshot`; verhaltensneutral (der Fahrplan wird nur gelesen; gemessen, siehe „Erster Lauf“).

Datei `<prefix>.shareduse_accepted_insertions.csv`, letzte Iteration, eine Zeile je Segment, das
der Dispatcher auf ein Fahrzeug nimmt. Geschrieben dort, wo die Einfügung in den Fahrplan kommt
(`RequestInsertionScheduler`), nicht im Kostenrechner, der jeden Kandidaten sieht.

| Spalte | Bedeutung | Quelle |
|---|---|---|
| `vehicle_extra_s` | Zeit, die die Einfügesuche dem Fahrzeug zurechnet, inkl. Lade- und Haustürzeit des Segments | `DetourTimeInfo.getTotalTimeLoss()` |
| `vehicle_detour_s` | Wert, den das χ-Gate mit χ vergleicht (Fahrzeit, je `chiGateForm`) | `ChiGateInsertionCostCalculator.gateSeconds` |
| `vehicle_busy_until_shift_s` | um wie viel später der letzte geplante Halt des Fahrzeugs endet | Fahrplan vor/nach der Einfügung |
| `pax_aboard`, `pax_aboard_delay_s` | Fahrgäste im Fahrzeug, Summe ihrer Ankunftsverzögerungen | Beginn des Ausstiegshalts vor/nach |
| `pax_scheduled`, `pax_scheduled_delay_s`, `pax_scheduled_wait_delay_s` | eingeplante, noch nicht abgeholte Fahrgäste: Ankunftsverzögerung, davon spätere Abholung | wie oben, zusätzlich Beginn des Einstiegshalts |
| `segments_other`, `segments_other_delay_s` | Paket-Segmente, die schon im Fahrplan stehen | wie oben |
| `stops_ahead` | Halte vor der Einfügung; 0 = Fahrzeug ohne Plan, niemand kann verzögert werden | Fahrplan vorher |

- **„An Bord“** ist jede Anfrage mit einem Ausstieg voraus, deren Einstieg nicht in einem noch
  nicht begonnenen Halt liegt, also auch ein Fahrgast, der am laufenden Halt gerade einsteigt.
  Wer am laufenden Halt aussteigt, zählt nicht mehr.
- **Verzögerung ist geplante Verzögerung** zum Zeitpunkt der Einfügung. Eine spätere Einfügung in
  dasselbe Fahrzeug verschiebt dieselben Fahrgäste erneut und ist eine eigene Zeile. Die Summe ist
  kein Vergleich mit einem Lauf ohne Pakete.
- **Gegenprobe** (`AcceptedInsertionRecordingTest`): ein Fahrzeug, ein Fahrgast, ein Segment mit
  3 Paketen auf dem Weg des Fahrgasts; derselbe Lauf ohne Segment. Aufgezeichnet 361 s, im Mobsim
  kommt der Fahrgast 361 s später an (29.440 gegen 29.079 s).
- **Befund Andocken:** Im selben Mini-Lauf schätzt die Suche 391 s, der Fahrplan wächst um 361 s.
  Das Segment dockt an den geplanten Einstiegshalt des Fahrgasts an (90 s Ladezeit gegen 60 s
  Halt). Die Suche verlängert den Halt ab Haltbeginn (`InsertionDetourTimeCalculator`), der
  Scheduler ab dem Einfügezeitpunkt (`DefaultRequestInsertionScheduler`:
  `updateEndTimeForPickup(…, now, …)`, drt 2025.0). Liegt der Halt weit genug in der Zukunft,
  verlängert das Beladen ihn nicht: Der Halt dauert im Mobsim 60 s. Größe im echten Lauf:
  Summe `vehicle_extra_s − vehicle_busy_until_shift_s` (Board-Kennzahl
  `insertion_estimate_gap_s_sum`). Für `depotLoading=additive` nicht geprüft.

**Erster Lauf (2026-11-26):** `v2_L2rec_1c_f140` (Sim, 250 It., Spec = L2r, Commit `a257d5d`,
Code-Fingerprint `76bb61e2…`; Versuch 2, Versuch 1 nativer Absturz it.32). Aufzeichnung it.250:

| Größe | Wert |
|---|---|
| Zeilen / Segmente / Pakete | 956 / 956 / 6.045 (= zugestellt), 07:30–11:50 Uhr |
| Fahrzeugzeit (`vehicle_busy_until_shift_s`) | 298,5 h; je Segment Mittel 1.124 s, Median 1.102 s; je Paket 177,8 s |
| Einfügungen auf ein Fahrzeug ohne Halt voraus | 315 (32,9 %), dort 142,0 h |
| Einfügungen mit Fahrgast im Fahrplan / mit Verzögerung > 0 | 242 (25,3 %) / 85 (8,9 %) |
| Fahrgast-Begegnungen an Bord / eingeplant | 400 / 65 |
| Verzögerung an Bord / eingeplant (davon spätere Abholung) | 3,94 h / 4,54 h (0,38 h); zusammen 8,47 h, je Paket 5,05 s |
| je verzögernder Einfügung (Summe über ihre Fahrgäste) | Median 258 s, P90 801 s, Max 1.388 s |
| andere Segmente im Fahrplan | 600 Begegnungen, 20,1 h |
| χ-Wert der angenommenen Einfügungen (`vehicle_detour_s`) | Median 413 s, P90 740 s, Max 897 s (χ = 900) |
| Schätzung − Fahrplan (`insertion_estimate_gap_s_sum`) | −3.541 s; gleich (≤ 1 s) in 907 Zeilen (94,9 %) |

- **Andocken im echten Lauf vernachlässigbar:** Die Suche schätzt in 7 von 956 Einfügungen mehr,
  als der Fahrplan wächst, zusammen 907 s. Gilt für `depotLoading=additive`.
- Umgekehrt wächst der Fahrplan in 42 Einfügungen stärker als geschätzt (−4.456 s, Median −87 s):
  23 auf Fahrzeugen ohne Halt voraus (−3.309 s), 19 mit Halt voraus (−1.147 s). Wahrscheinliche
  Ursache der ersten Gruppe (Review 2026-11-27, aus dem Code, nicht an den Zeilen geprüft): Für
  ein Fahrzeug ohne Halt zählt die Aufzeichnung ab dem Einfügezeitpunkt, die Suche ab dem
  Startpunkt des Fahrzeugs; fährt es gerade (Rebalancing), ist das das Ende des laufenden Links,
  und die Differenz ist der Rest dieses Links. Für die 19 Zeilen mit Halt voraus gibt es keine
  Erklärung.
- Die Segmente werden per Modellsetzung 07:30–10:00 Uhr eingereicht; 65 % der Fahrzeugzeit fällt
  auf Einfügungen zwischen 08 und 10 Uhr (192,7 von 298,5 h).
- **Verhaltensneutral, gemessen:** 3-It.-Smoke mit den Klassen von `7ba728f` (Stand vor der
  Aufzeichnung) vor dem Sim-JAR im Klassenpfad (`v2_Spre_1c_f140`) gegen `v2_Srec_1c_f140`
  (`a257d5d`, sonst gleich): `drt_customer_stats`, `drt_vehicle_stats`, `scorestats`, `modestats`
  und `shareduse_channel_stats_iterations` in allen vier Iterationen gleich.
- L2rec ist trotzdem nicht „L2r plus Datei“: Die beiden Läufe unterscheiden sich ab it.1 (§2.111).
- Board: Kachel „Fahrgast-Verzögerung je Paket“ in Sekunden (`a8c4100`).

### 2.109 1d: Die Tourenzahl liegt an der harten Dauergrenze, nicht am Optimierer

`vorläufig` (ein v1-Lauf, `DRT_MODULAR_13052025_d1d_f130_d30_th02`, Seed 1337, it.250; L3r hat
dieselbe Grenze und laut §2.107 ebenfalls 54 Touren, seine Events liegen lokal nicht vor). Quelle:
`modularTour`-Events über `kpi_modular_tours.csv` (Board, `modular_tours.py`); Prüfsummen gegen
`modular_tour_stats.csv` exakt (54 Touren, 6.052 Pakete, 892 Stopps, 727,4 / 604,6 km; Summe der
Tourdauern 178,31 h = `freight_vehicle_hours`).

Grenze: `maxTourDurationSeconds` = 10.800 s (`run_metadata.json`; Default wäre 12.600 s), hart als
`MaxRouteDurationConstraint` auf der jsprit-Plandauer (ohne Anfahrt und Kapsel-Tausche).

| Depot | Touren | geplante Dauer Summe | kürzeste Tour | Untergrenze Touren bei 3,0 h | bei 3,5 h | bei 4,0 h |
|---|---|---|---|---|---|---|
| hoy_nord | 15 | 43,0 h | 1,97 h | 15 | 13 | 11 |
| hoy_sued | 12 | 33,5 h | 2,21 h | 12 | 10 | 9 |
| doergenhausen | 11 | 31,3 h | 2,56 h | 11 | 9 | 8 |
| wittichenau | 8 | 20,9 h | 0,10 h | 7 | 6 | 6 |
| lauta | 4 | 11,3 h | 2,59 h | 4 | 4 | 3 |
| elsterheide | 2 | 5,7 h | 2,67 h | 2 | 2 | 2 |
| spreetal | 2 | 3,7 h | 1,55 h | 2 | 2 | 1 |
| Summe | 54 | 149,4 h | | 53 | 46 | 40 |

Untergrenze = ⌈geplante Dauer / Grenze⌉ je Depot; sie unterstellt, dass sich die Arbeit beliebig
teilen lässt und beim Zusammenlegen keine Fahrzeit entfällt oder dazukommt.

- **jsprit liegt mit 54 Touren eine über der Untergrenze** (wittichenau, Tour `t5`: 1 Stopp,
  3 Pakete, 23 min). Die kurzen Touren (spreetal 2,16 h + 1,55 h für 89 Pakete) erzwingt die
  Grenze: zusammen 3,7 h geplant.
- **Je Tour 0,54 h, die jsprit nicht sieht:** tatsächliche Dauer 178,3 h gegen 149,4 h geplant.
  Das sind die Anfahrt zum Depot und zwei Kapsel-Tausche zu je 420 s; die Rückfahrt ist in der
  Plandauer enthalten.
- **Größenordnung des Hebels:** 8 Touren weniger (3,5 h) wären bis zu 4,3 h von 178,3 h (2,4 %),
  14 Touren weniger (4,0 h) bis zu 7,5 h (4,2 %). Nicht gerechnet, nur aus der Untergrenze.
- **Was dagegen steht, sieht jsprit nicht:** Die Tourdauer ist die Zeit, die das Fahrzeug dem
  Fahrgastbetrieb fehlt; längere Touren passen schlechter in freie Fenster (Splice, Budget,
  21 Uhr). Das zeigt erst ein Lauf.

### 2.110 1d: Vier Tourdauer-Regeln geplant (harte Grenze 3,0 / 3,5 / 4,0 h, Falten)

`vorläufig` (je Regel ein jsprit-Solve, Seed 1337, 100 Iterationen; Ausführung nur Iteration 1,
kein Plateau). L3r-Spec (v2, Flotte 130), nur die Dauerregel variiert; lokal gerechnet
(`C:\hjs`, JAR am Commit `56d3d69`). Auswertung der Pläne:
`analysis/lausitz/tour-cap-probe/analyze_plans.py`; Ausführung: `modular_tour_stats.csv`.

Falten (`-Dhagrid.jsprit.foldCeilingS=14400`, `TourFolding`): nach dem normalen Solve je Depot
mit einem Fahrzeug weniger neu planen; 3,0 h bleibt Ziel, 4,0 h ist hart, jede Sekunde über dem
Ziel kostet Fixkosten / 3.600 s. Übernommen wird nur, wenn alle Stopps bedient bleiben und die
Kosten sinken. Das Budget von 3.600 s je eingesparter Tour ist eine Setzung, kein Messwert.

| | hart 3,0 h | Falten | hart 3,5 h | hart 4,0 h |
|---|---|---|---|---|
| Touren | 54 | 51 | 48 | 42 |
| geplante Dauer Summe | 150,7 h | 150,6 h | 149,0 h | 148,0 h |
| längste Tour (Plan) | 3,00 h | 3,47 h | 3,50 h | 4,00 h |
| Touren über 3,0 h | 0 | 17 | 37 | 36 |
| Summe über 3,0 h | 0 | 1,6 h | 14,7 h | 27,8 h |
| kürzeste Tour (Plan) | 1,48 h | 2,28 h | 0,10 h | 1,50 h |
| km im Plan | 721,5 | 715,4 | 666,8 | 632,0 |
| `freight_vehicle_hours` (it.1) | 166,9 | 165,8 | 163,5 | 160,5 |
| gegen hart 3,0 h | | −0,7 % | −2,0 % | −3,8 % |
| Leer- + Service-km (it.1) | 855,5 | 838,1 | 782,3 | 731,1 |
| gegen hart 3,0 h | | −2,0 % | −8,6 % | −14,6 % |
| Kapsel-Tausche | 108 | 102 | 96 | 84 |
| verspätete Touren, unbediente Pakete | 0 | 0 | 0 | 0 |

Touren je Depot (hart 3,0 / Falten / hart 3,5 / hart 4,0): hoy_nord 15 / 15 / 13 / 12,
hoy_sued 12 / 11 / 11 / 10, doergenhausen 11 / 11 / 10 / 8, wittichenau 8 / 7 / 7 / 6,
lauta 4 / 4 / 4 / 3, elsterheide 2 / 2 / 2 / 2, spreetal 2 / 1 / 1 / 1.

- **Die geplante Arbeit ändert sich kaum** (150,7 → 148,0 h). Gespart wird der Aufwand je Tour
  (zwei Tausche, Anfahrt) und Fahrstrecke zum und vom Depot.
- **Eine höhere harte Grenze verlängert fast alle Touren** (37 von 48 über 3,0 h) und lässt
  trotzdem Resttouren stehen: bei 3,5 h in wittichenau 1 Stopp / 3 Pakete / 6 min, in lauta
  28 Pakete / 1,17 h. Falten nimmt nur die Resttouren weg (spreetal, wittichenau, hoy_sued) und
  lässt vier Depots unverändert.
- **Falten abgelehnt:** hoy_nord 15 → 14 (6.617 s über Ziel), doergenhausen 11 → 10 (5.245 s),
  lauta 4 → 3 (8.230 s), elsterheide 2 → 1 (Stopps unbedient). Mit einem Budget von 2 h je Tour
  würden hoy_nord und doergenhausen angenommen (49 Touren); nicht gerechnet.
- **Aufwand je Tour: 0,30 h in Iteration 1, 0,54 h im v1-Plateau (§2.109).** 0,23 h sind die
  zwei Tausche. Der Unterschied ist nicht aufgeklärt (anderer Modellstand, andere Iteration);
  mit 0,54 h je Tour wären es −1,0 % / −2,7 % / −5,1 % statt −0,7 % / −2,0 % / −3,8 %.
- **Nicht gemessen:** die Wirkung auf die Fahrgäste. Längere Touren entziehen ein Fahrzeug länger
  am Stück; das zeigt erst ein Lauf bis zum Plateau.
- jsprit-Zeit: 289 s (hart 3,0 h), 371 s (Falten).
- **Entscheidung (User, 2026-11-26):** Falten gehört zur v2-Grundkonfiguration von 1d. Schlüssel
  `tourFoldCeilingS` (harte Obergrenze eines gefalteten Plans, 0 = aus = Code-Default) und
  `tourFoldBudgetS` (Default 3.600); `maxTourDuration` ist mit Falten das Ziel, nicht mehr die
  Grenze. In `run_metadata.json`: `tour_fold_ceiling_s`, `tour_fold_budget_s`. 1d-Specs ab jetzt:
  `maxTourDuration=10800,tourFoldCeilingS=14400`. L3r lief ohne Falten und bleibt mit
  `tourFoldCeilingS=0` reproduzierbar. Die Tourlänge (Ziel 3,0 / 3,5 / 4,0 h) und der volle
  1d-Lauf folgen nach Abschluss von v2 mit den Kalibrierungsläufen.
- Die Probe lief über System-Properties (`-Dhagrid.jsprit.foldCeilingS`, Commit `56d3d69`); die
  gibt es seit der Umstellung auf die Schlüssel nicht mehr.
- **Nach dem Review (2026-11-27):** Falten, das verlangt ist, aber nicht laufen kann (mehr als ein
  Fahrzeug je Carrier, Fahrzeugtyp ohne Fixkosten), bricht ab, statt den Plan still ungefaltet zu
  lassen: Metadaten und Cache-Schlüssel würden sonst „gefaltet“ sagen. Ein gefalteter Plan wird
  nur angenommen, wenn seine längste Tour die Obergrenze einhält (zusätzlich zu jsprits eigener
  Schranke). Ein Depot, dessen normaler Plan schon Stopps offen lässt, wird nie gefaltet. Der
  Weg der Schlüssel vom Lauf zur Tourenplanung hat jetzt einen Test
  (`SimulationRunnerUtils.modularInputs`).

### 2.111 Gleicher Seed, anderer Lauf seit `e208556` (frühes Lesen der Hintergrund-Tabelle)

`trägt` (Ursache und Fix, durch Smokes belegt) · `vorläufig` (Mechanismus, Größe bei 250 It. aus
einem Paar) · 2026-11-27. Anlass: `v2_L2rec_1c_f140` (§2.108) weicht bei gleicher Spec und gleichem
Seed ab it.1 von L2r ab; `output_config.xml` beider Läufe ist bis auf den Tag gleich.

**Ursache:** `HAGRIDSimulationConfig.backgroundTrafficContentProblems` (`e208556`, Abschlussprüfung
C3, „fail early“) ruft bei der Eingabeprüfung `BackgroundTraffic.profileMaxLinkTimes`. Das ist
dateiseitig ein reiner Lesezugriff, legt aber über `Id.createLinkId` alle Link-Ids der Tabelle
an, bevor das Netz geladen ist. Vermuteter Mechanismus (nicht einzeln nachgewiesen): MATSim
vergibt den Id-Index in Erzeugungsreihenfolge, `Id.hashCode()` ist dieser Index; damit ändern sich
Iterationsreihenfolgen und Gleichstände. it.0 bleibt gleich, ab it.1 nicht mehr.

**Beleg** (1c, 3 It., Spec des Smokes `v2_Srec_1c_f140`, Seed 1337, alle auf dem Sim; verglichen
`drt_customer_stats`, `drt_vehicle_stats`, `scorestats`, `modestats`,
`shareduse_channel_stats_iterations` je Iteration):

| Paar | Unterschied im Code | Ergebnis |
|---|---|---|
| `S4` (`ecb54ae`) gegen `HS` (`0f2f61a`) | Hygiene-Welle | gleich |
| L2r Versuch 1 gegen L2r; L2rec Versuch 1 gegen L2rec | keiner (selbes JAR) | gleich (62 bzw. 32 It.) |
| `HS` gegen `Srec` (`a257d5d`) | `e208556`, `ccc6c17`, Kommentare, Aufzeichnung | verschieden ab it.1 |
| `Spre` (Klassen `7ba728f`) gegen `Srec` | nur die Aufzeichnung | gleich |
| `Spre2` (Klassen `7ba728f` ohne die eine Zeile `profileMaxLinkTimes(dir)`) gegen `HS` | `ccc6c17`, Kommentare, Pfadauflösung | gleich |
| `Spre2` gegen `Srec` | die eine Zeile (+ Aufzeichnung) | verschieden ab it.1 |
| `Sfix` (Branch-Stand mit Fix) gegen `HS` | alles seit `0f2f61a`, Prüfung ohne `Id`-Erzeugung | gleich |

`Spre`/`Spre2`: Projektklassen als dünnes JAR vor dem Sim-JAR (`FE68E981…`) im Klassenpfad; die
Abhängigkeiten im alten (`6BC02594…`, Stand `0f2f61a`) und neuen Sim-JAR sind CRC-gleich,
nur `hagrid/`-Klassen unterscheiden sich.

**Größe bei 250 It. (L2rec − L2r, ein Paar):**

| Kennzahl | Basis | L2r | L2rec | Δ | z (Boden §2.107) |
|---|---|---|---|---|---|
| Fahrgast-DRT-Fahrten | Plateau | 4.821,7 | 4.962,0 | +140,3 (+2,9 %) | 1,5 |
| DRT-Fz-km | Plateau | 34.397,0 | 35.015,7 | +618,7 (+1,8 %) | 1,4 |
| Fahrgast-DRT-Fahrten | it.250 | 4.841 | 4.951 | +110 (+2,3 %) | – |
| DRT-Fz-km | it.250 | 34.190,0 | 34.966,7 | +776,7 (+2,3 %) | – |
| Wartezeit Mittel (Fahrgäste) | it.250 | 513,5 s | 515,8 s | +2,3 s | – |
| Pakete zugestellt | it.250 | 6.045 | 6.045 | 0 | – |

- Die Abweichung hat die Größe eines Seed-Wechsels (z 1,4–1,5 auf geborgtem Boden; √2 · sd5 aus
  den z-Werten in §2.107 zurückgerechnet: 95,2 Fahrten, 432,9 km).
- **Folge:** Läufe mit Hintergrundverkehr und Betriebsfenster ab `e208556` bis zum Fix (also
  `master` `7ba728f`) sind mit L1r–L3r (JAR `78a6bcf4…`) nicht bei gleichem Seed vergleichbar;
  Differenzen zwischen beiden Ständen nur gegen den Seed-Boden lesen. Baseline und 1d sind nicht
  gemessen; die Zeile läuft dort ebenso.
- Keiner der beiden Stände ist der richtige; es sind zwei gleich gültige Reihenfolgen.
- **Behoben (User 2026-11-27: „Entschärfen“), Branch `dashboard-v2-fixes`:** Die Eingabeprüfung ruft
  `BackgroundTraffic.checkProfileTables`; das liest beide Tabellen mit denselben Prüfungen als Text
  und legt keine `Id` an. `profileMaxLinkTimes` (der Leser des Laufs) liefert dasselbe wie vorher.
  Test `BackgroundTrafficTest.validationCreatesNoLinkIds` (`Id.getNumberOfIds(Link.class)` vor und
  nach der Prüfung, mit Link-Namen, die sonst niemand anlegt; fünf Mutationsproben rot).
- **Nachweis:** Smoke `v2_Sfix_1c_f140` (Klassen des Branch-Stands mit Fix, Aufzeichnung und
  Falt-Schlüsseln) gleicht `HS` in allen fünf Statistikdateien über alle vier Iterationen und
  schreibt die Aufzeichnungsdatei. Der Branch-Stand reproduziert damit den Stand von L1r–L3r;
  für Baseline und 1d ist das nicht eigens gemessen (dieselbe Prüfung, derselbe Fix).
- **Nachweis am ausgelieferten JAR (2026-11-27):** `master` `525aa68`, auf dem Sim gebaut (JAR
  `AD737051…`, Code-Fingerprint `edbabb32…`): Smoke `v2_Smaster_1c_f140` gleicht `HS` ebenfalls in
  allen fünf Statistikdateien über alle vier Iterationen.
- **Betroffen bleiben** nur Läufe mit einem JAR zwischen `e208556` und dem Fix, mit
  Hintergrundverkehr und Betriebsfenster: `v2_L2rec_1c_f140` (§2.108) und alles, was sonst von
  `master` `7ba728f` gebaut lief.

### 2.112 Board-Kennzahlen des Dashboard-Pakets: Definitionen

`trägt` (Definitionen, durch Tests und Gegenproben belegt) · 2026-11-27. Alle aus der letzten
Iteration (Events, `output_drt_legs`, `run_metadata.json`), ohne Seed-Boden (§2.103). Code: `analysis/lausitz/kpi`.

| Kennzahl | Definition | Gegenprobe |
|---|---|---|
| `vehicle_km_<Klasse>` | km der DRT-Flotte nach Nutzung des Fahrzeugs beim Betreten des Links; Klassen exklusiv, die erste zutreffende gewinnt: `mixed` (Fahrgast und Paket an Bord), `passenger`, `parcel_only`, `freight_task` (1d-Frachtaufgabe), `empty_to_parcel`, `empty_to_passenger`, `rebalancing`, `homing`, `empty_other`. Rohe Event-km | Summe der Klassen = Event-km der Flotte |
| `fleet_km_freight`, `fleet_km_freight_share` | Fracht-km = `parcel_only` + `freight_task` + `empty_to_parcel`, auf die DRT-km aus `drt_vehicle_stats` (it.250) skaliert, plus Van-km der Baseline; Anteil an DRT-km + Van-km. Das ist die Definition aus §2.100. Die Event-km liegen ~2 % unter `drt_vehicle_stats`, der Skalierungsfaktor steht in der Quelle der Zeile | v1 s1337: 5,1 / 5,7 / 2,6 % gegen §2.100 5,10 / 5,8 / 2,6 % |
| `fleet_km_freight_share_incl_mixed` | wie oben, zusätzlich die `mixed`-km im Zähler | L2r: 11,2 % (§2.107) |
| `vehicle_hours_use_<Klasse>` | Fahrzeugstunden auf denselben Klassen; der Rest ist `idle` (im Betriebsfenster) oder `off_duty` | Summe = Fahrzeuge × Horizont (v1 1c: 3.360 h = 140 × 24) |
| `service_peak_vehicles` | Maximum über 5-min-Intervalle der mittleren Zahl Fahrzeuge im Fahrgastbetrieb; Kachel „Bedienspitze (Fahrgast)“ | – |
| `fleet_in_use_peak_vehicles`, `_time_s` | wie oben, aber Fahrgast + Fracht + Rebalancing; ohne Heimfahrt, weil zum Betriebsende die ganze Flotte gleichzeitig heimfährt (L2r: 110,5 Fz um 23:00) | L2r: 133,5 Fz um 08:00 = §2.107 |
| `parcel_depot_wait_*` | Wartezeit eines Paket-Segments am Depot, Einreichung bis Abholung (1c) | – |
| `tour_duration_target_s`, `tour_fold_ceiling_s` | Tourregel des 1d-Plans aus `run_metadata.json` (§2.110); Kachel „Tourdauer im Plan“ | – |
| `insertion_*` | Aufzeichnung je angenommener Paket-Einfügung (1c), §2.108 | dort |
| `modular_tour_hours_gap_h` (meta) | nur wenn ungleich 0: Summe der Dauern der abgeschlossenen Touren (Events) minus `freight_vehicle_hours` (`modular_tour_stats.csv`). Beides zählt dieselben Touren; eine Lücke heißt, dass Events und Statistikdatei nicht zum selben Tag gehören. Sichtbarer Hinweis im Kapsel-Tausch-Tab | L3r, v1 `d1d_f130_d30_th02`: keine Zeile (169,803 / 178,309 h auf beiden Wegen) |

- **Erster Schnitt des Fracht-Anteils war falsch:** nach den Stundenkategorien des Bedienprofils
  gezählt ergab 1c 4,9 % statt 5,8 %, weil dort die Anfahrt zu einem Fahrgast mit Paket an Bord
  als Fahrgastbetrieb zählt. Deshalb Klassen nach Belegung.
- **Karte der Kapsel-Touren (1d):** Weg des Fahrzeugs von der Disposition bis zum Absetzen der
  Kapsel, geschnitten an „Kapsel an Bord“ und „letzter Stopp bedient“ (Abschnitte wie in der
  Tourtabelle); Stopps auf der Mitte ihres Links. Gegenprobe v1 `d1d_f130_d30_th02`: 54 Touren,
  892 von 892 Stopps gezeichnet.
- **Fracht-km auf kurzen Läufen (Review 2026-11-27):** Die Skalierung auf die DRT-km nimmt den
  Wert der letzten Iteration: den Zwilling `drt_vehicle_km_final_iteration`, oder bei Läufen, die
  das Plateaufenster nie erreichen (Smokes, 150 Iterationen), `drt_vehicle_km` selbst. Vorher
  fielen solche Läufe still auf unskalierte Event-km zurück (~2 % niedriger).
- **Laufübersicht (Review 2026-11-27):** Läufe, deren `kpis_long.csv` noch keine Basis-Spalten
  hat, tragen die Marke „KPI alt“; gemischt mit aktuellen gibt es eine Warnung. Ein Lauf, der auf
  der Basis „letzte Iteration“ keinen Wert hat, wird unter dem Diagramm genannt statt still zu fehlen.
- **Neubau ändert keine alten Werte:** L2r mit dem Branch-Code auf dem Sim neu gebaut: 267 von 267
  bisherigen Zeilen wertgleich, 32 neue, keine entfällt.
- **Konfigurations-Abgleich:** Der Ort des Klons wird am repo-internen Verzeichnis
  (`hagrid/simulation`, `parcel-demand-2-matsim-pipeline`) erkannt, nicht mehr nur am Namen
  `HAGRID`; L2r gegen L2rec: 307 Parameterpfade, 0 Unterschiede.

### 2.113 Kurztests an L1r–L3r: Paket-Wiederholungsschleife und Zusage-Treue

`trägt` (letzte Iteration, ein Seed je Arm) · 2026-11-26 · ohne neuen Lauf, aus den Ausgaben von
L1r/L2r/L3r (§2.107). Skript `analysis/lausitz/kurztests/kt_retry_promise.py`.

- **Wiederholungsschleife 1c (L2r):** kein Laufzeithebel.

| Größe | Wert |
|---|---|
| Paketsegmente / Pakete | 956 / 6.045 |
| beim ersten Angebot eingeplant | 747 (78,1 %) |
| Wiederholungen (aus der Wartezeit abgeleitet, Raster 300 s) | 1.790 = 23,6 % der Einfügesuchen |
| davon mit Wegesuche (obere Schranke) | ≤ 364 = ≤ 6,1 % der Wegesuch-Runden |
| Pakete je Segment: erstes Angebot / wiederholt | 4,8 / 11,9 (41 % der Pakete) |
| Anteil wiederholter Segmente nach Abgabezeit | 5 % (07:30) → 33 % (09:30) |

  Die Wiederholungen scheitern fast immer schon im Vorfilter. Die Schleife sendet kein Event; die
  Versuchszahl ist aus der Zeit bis zur Einplanung abgeleitet (Kontrolle: Rest modulo 300 s am
  Rasterversatz).
- **Zusage-Treue (Fahrgäste):** Die Reisezeitschätzung des Dispatchers ist unter Hintergrundverkehr
  nicht merklich zu optimistisch.

| Größe | Spanne über L1r / L2r / L3r |
|---|---|
| Abholung nach `latestDepartureTime` | 0,25–0,33 % der Fahrten |
| Ankunft nach `latestArrivalTime` | 0,52–0,65 % |
| größte Überschreitung | 42–74 s |
| Abholung > 60 s später als bei Einplanung geschätzt | 11,3–11,5 % |
| dto. > 300 s | ~2 % |

  Gilt für f120–f140; bei knappen Flotten neu zu messen.

### 2.114 1c: Einreich-Reihenfolge der Paketsegmente (`parcelSubmitOrder`)

`trägt` (Richtung) · `vorläufig` (Größe: 12 kalte Iterationen, zwei Seeds) · 2026-11-27 · Schalter
`parcelSubmitOrder=sweep` (Code-Default `random` = Stand vor dem Schlüssel), Commit `6b6f0d8`.
**User 2026-11-27: `sweep` ist Teil der v2-Grundkonfiguration von 1c.** L2r lief mit `random` und
bleibt so reproduzierbar.

- **Mechanik:** Die Abgabezeit je Segment war gleichverteilt zufällig in 07:30–10:00. Mit `sweep`
  werden die Segmente je Depot nach dem Winkel ihres Ziels um das Depot geordnet und gleichmäßig
  über dasselbe Fenster verteilt. Die Randverteilung der Abgabezeiten bleibt, nur die Zuordnung
  ändert sich; Personen, Lasten und Zufallszüge bleiben gleich. Der Schlüssel wirkt im
  Vorbereitungsschritt: `sweep` steht im Eingaben-Fingerprint (`random` schreibt keinen neuen
  Schlüssel, alte Fingerprints bleiben gültig) und in `run_metadata.json` (`parcel_submit_order`), auf dem Board als Meta-Zeile
  `parcel_submit_order_sweep` (1/0).
- **Kurztest:** L2r-Spec, 12 kalte Iterationen, Sim-PC, hintereinander; Mittel der Iterationen 8–12,
  Fahrgäste und Pakete getrennt aus den Leg-Tabellen. Differenz zur Referenz desselben Seeds:

| Kennzahl | Referenz s1337 / s1338 | Seed-Spanne | `sweep` s1337 / s1338 | Segmentgrenze 8 s1337 / s1338 |
|---|---|---|---|---|
| Fahrgast-Wartezeit, Mittel [s] | 448,5 / 444,6 | 3,9 | −3,5 / +0,6 | +35,9 / +28,8 |
| Fahrgast-Wartezeit, p95 [s] | 1.117 / 1.119 | 1,9 | −1,5 / +1,4 | +20,7 / +15,9 |
| Flotten-km | 25.879 / 26.012 | 132 | −363 / −506 | +1.011 / +576 |
| Paket-Wartezeit am Depot [s] | 1.151 / 1.124 | 27 | −38 / −31 | +779 / +874 |
| Ablehnungen (alle Anfragen) | 25,6 / 22,2 | 3,4 | +0,8 / +3,0 | +8,0 / +7,0 |

- **Lesart:** `sweep` senkt die Flotten-km um rund 1,5 % (in 25 von 26 Iterationen unter der
  Referenz, einmal gleich), die Fahrgäste merken nichts. Die Größenordnung entspricht dem
  1c-Paareffekt aus L1r/L2r (≈ 0, §2.107); am Plateau zu bestätigen mit dem nächsten 1c-Lauf.
- **Verworfen:** Segmente auf höchstens 8 statt 20 Pakete begrenzen (aus 956 werden 1.265
  Segmente, mehr Depotanfahrten); in jeder Kennzahl schlechter, der Schalter ist entfernt.
- **Kontrollen:** Wiederholung mit gleichem Seed bytegleich; alle Arme stellen 6.045 von 6.045
  Paketen zu. Neuer JAR mit `sweep` gegen den Kurztest-Arm (alter JAR, Testschalter): alle 13
  Iterations-Leg-Tabellen bytegleich; ohne Schlüssel gegen die Referenz ebenso.
- **Grenzen:** kein Plateau (Fahrgast-Fahrten fallen in It. 11–12 in allen Armen); zwei Seeds sind
  ein Sieb, kein Test; Anteil „beim ersten Angebot eingeplant“ nicht ausgewertet.
- Auswertung `analysis/lausitz/kurztests/kt_order_eval.py`, Ausgabe und Schlangen-Log in
  `analysis/lausitz/kurztests/results/`.

### 2.115 Laufzeit: Wegesuche der DRT-Einfügung ohne netzweites Rücksetzen

`trägt` · 2026-11-27 · Commit `d67efe1`, in jedem DRT-Arm aktiv, kein Schlüssel (ergebnisgleich).
`-Dhagrid.drt.nativePathSearch=true` hält die native Suche für Vergleichsläufe;
`run_metadata.json` `drt_path_search` = `sparse` / `native`, auf dem Board Meta-Zeile
`drt_path_search_sparse` (1/0).

- **Befund:** Ein `SpeedyGraph` ist über die globalen Id-Zähler dimensioniert, nicht über das Netz,
  aus dem er gebaut wird: 264.184 Knoten- und 474.453 Link-Plätze bei einem DRT-Netz von 1.315
  Knoten. Je Wegesuche der Einfügung (vier je Anfrage) legte MATSim (drt/dvrp/matsim 2025.0) eine
  `IdMap` über alle Link-Ids für eine Handvoll Ziel-Links an und setzte den Suchbaum über alle
  Plätze zurück. Flight Recorder, v2, 12 Iterationen: `IdMap$DataIterator.findNext` 17,8 % +
  `Arrays.fill` 19,1 % = 36,9 % aller Stichproben.
- **Umsetzung:** HAGRID-Klassen in den MATSim-Paketen (die nativen sind package-private),
  Anweisung für Anweisung gespiegelt: `SparseResetLeastCostPathTree` setzt nur zurück, was die
  letzte Suche berührt hat; `SparseDetourPathCalculator` liefert die Ziel-Links in der nativen
  Reihenfolge aus einer kleinen Tabelle. Kein MATSim-Fork, MATSim-Version unverändert. Bei
  Abbiegeverboten im DRT-Netz fällt die Suche auf die native zurück.
- **Nachweis gleicher Ergebnisse:** Suchbaum (alle Felder und beide Pfad-Iteratoren) über 600
  Suchen, Wegdaten über 400 Suchen gegen die nativen Klassen; QSim-Lauf je Arm (Baseline, 1c, 1d)
  mit denselben Ereignissen; vier Mutationsproben schlagen an; `MatsimUpgradeGuardTest` hält die
  fünf gespiegelten Klassendateien fest. Am Szenario (1c, L2r-Spec mit `sweep`, 12 Iterationen,
  Seed 1337, Sim-PC, hintereinander): alle 13 Iterations-Leg-Tabellen (55.748 Zeilen) und die
  Lauf-Tabellen bytegleich zwischen nativer und neuer Suche.
- **Laufzeit (derselbe JAR, hintereinander):**

| | native Suche | neue Suche | Änderung |
|---|---|---|---|
| Mobsim je Iteration, It. 8–12 [s] | 40,8 | 23,8 | −42 % |
| Mobsim, 13 Iterationen [s] | 483 | 301 | −38 % |
| Iterationen gesamt [s] | 590 | 400 | −32 % |
| Lauf ohne Vorbereitung [s] | 704 | 510 | −28 % |

  Mit der neuen Suche hängt die Mobsim-Zeit kaum noch an der Fahrtenzahl (21–22 s in It. 1–11).
  Im Profil stehen danach `Arrays.binarySearch0` (7,8 %) und `TreeMap.put` (6,3 %) oben, nicht
  untersucht. Für volle Läufe (250 Iterationen) nicht gemessen.
- **Reichweite:** 1c am Szenario gemessen; Baseline und 1d nur über die Tests (ihr erster Lauf mit
  neuem JAR zahlt den jsprit-Cache-Miss). Vergleich `analysis/lausitz/kurztests/kt_identity.py`,
  Ausgaben in `analysis/lausitz/kurztests/results/`.

## 3 · Zurückgezogene Befunde

Chronologisch nach Zurückziehung. Format: **was geglaubt wurde → was gemessen wurde → was bleibt.**

### 3.1 „Nichtlinearität = Flächendegression, gemessen in Fahrzeug-km"

`zurückgezogen` · 2026-07-28

**Geglaubt** (erste Bandmessung, 2026-07-27): −18,1 % Pakete ⇒ −11,2 % Fahrzeug-km,
Elastizität 0,62, km/Paket +8,3 % → sublineare Reaktion, Ursache Flächendegression, gemessen in
Kilometern.
**Gemessen** (2026-07-28): der Rauschboden auf km ist **6,5 %** (§2.1). Der Befund liegt bei
1,3–1,7× darüber — nicht belastbar. Zusätzlich ist `km je Paket` über die drei Arme **nicht
monoton** (Central ist lokales Minimum, 1,039; beide Nachbarn höher), was als Dichteeffekt
unmöglich ist. Zerlegung je Carrier zeigt reines Heuristikrauschen: amazon fährt bei 10 % *mehr*
Paketen 74 % *mehr* km/Paket; gls und ups schwanken ±50 % in beide Richtungen; ups-Touren wobbeln
6→4→6. Nur dpd und fedex sind monoton. Gleiches Muster wie die frühere c=100-Diagnose.
**Es bleibt:** der Effekt selbst — **€ je Paket steigt bei weniger Nachfrage** (+5,2 % damals,
+5,7 % jetzt, gegen 0,8 % Rauschen = 6–7×). Aber der Mechanismus läuft über den
**Fahrzeugzahl-Kanal**: 81 % der Kosten sind Fixkosten je Fahrzeug, die Fahrzeugzahl sinkt mit
Elastizität 0,62, weil jedes Fahrzeug zeit-/dwell-gebunden ist und die Fläche trotzdem abgedeckt
werden muss. **Inhaltlich weiter Flächendegression — aber in Fahrzeugen gemessen, nicht in
Kilometern.**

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

### 3.3 „1c Task 4 braucht `drt-extensions` / den MOIA-Fork"

`zurückgezogen` · 2026-07-24 · Verwechslung von Core und Extension. Das 2D-Kapazitäts-Plumbing
ist nativ im `dvrp`-Core `2025.0` (§1.1). Was `drt-extensions/reconfiguration` wirklich ist:
dynamischer Laufzeit-Umbau der Fahrzeugkapazität (`CapacityReconfigurationEngine` +
`logic/{,Default,Noop}CapacityReconfigurationLogic` + `run/CapacityReconfiguration{,QSim}Module`)
— ein **1d**-Thema, keine 1c-Abkürzung. Die Extension ist im `2025.0`-Release enthalten
(zwischen PR3552 und 2025.0 hinzugefügt); HAGRIDs `.m2` hat lokal nur das veraltete PR3552 ohne sie.

### 3.4 „1d Kapsel-Tausch braucht `drt-extensions:2025.0` als Dependency"

`zurückgezogen` · 2026-07-27 · Der Tausch ist nativer drt-Core (§1.1). `services` ist nur eine
Abschreib-Vorlage, `reconfiguration` läuft nur in `onPrepareSim` — für den *laufenden* Tausch
beide ungeeignet.

### 3.5 „Der MATSim-Emissions-Contrib ist der richtige Weg"

`zurückgezogen` · 2026-07-28 · Die Recherche 2026-07-27 war korrekt in der Sache: `matsim-lausitz`
bringt die Verkabelung mit (`LausitzScenario.setEmissionsConfigs()`,
`prepareVehicleTypesForEmissionAnalysis()`, `AirPollutionAnalysis`-Dashboard), Berechnung läuft
offline auf den Events, keine Re-Runs. Sie fiel trotzdem, weil die **Anforderung** wegfiel: ohne
Emissionskarten bleiben von den Contrib-Vorteilen nur Dinge, die die Python-Pipeline selbst kann
(§1.4). Mit ihr fiel die **HBEFA-Lizenzfrage** (Standard 350 € / Studentenversion 70 €,
VSP-Passwort `MATSIM_DECRYPTION_PASSWORD` gegen Lizenznachweis) — **wird nicht angestoßen**.
Reaktivieren nur, falls doch link-aufgelöste Karten gebraucht werden; dann ist auch der
Zwischenweg wieder aktuell (EMEP/EEA-Faktoren an den repräsentativen Geschwindigkeiten der
HBEFA-Verkehrssituationen auswerten → Pseudo-HBEFA-Tabellen, die Contrib prüft nur das CSV-Schema).
Erhalten geblieben ist aus dieser Linie die Identifikation der **Alt**-Faktorquelle des
Python-Modells: **CE Delft STREAM** (Kommentar `config.py:158`; Klassen/Segmente/Min-Max passen
exakt) — öffentlich und zitierfähig, wird aber durch EMEP/EEA ersetzt.

### 3.6 „Die LMD-Karte bleibt leer bei einem DRT-losen Run"

`zurückgezogen` · 2026-07-28

**Geglaubt** (Plan-D-maps Whole-Branch-Review, 2026-07-17): `build_kpis.py` gated den
Netzwerk-Geometrie-Block auf `drt_cache is not None`, also fiele bei einem reinen Freight-/LMD-Run
`link_geo=None` → alle LMD-Touren `runs:[]`, Stopps gedroppt, Heat leer, Karte nur Controls. Vor
dem ersten LMD-only-Szenario zu fixen.

**Gemessen** (2026-07-28): `events_cache.ensure_caches` gibt **beide** Cache-Pfade
bedingungslos zurück — bei einem DRT-losen Run ist der DRT-Cache eine **leere Datei**, nicht
`None` (nachgemessen: `drt is None = False`, 0 Bytes, Freight-Cache 922 Bytes). Der Block läuft
also, `reconstruct_drt_paths` liefert `({}, set())`, und `link_geo` wird aus `freight_used`
geladen — genau das, was die LMD-Layer brauchen. Ein Lauf ohne jede DRT-Zeile in den Events
produziert eine nicht-leere Heat-Ebene. `drt_cache is None` tritt nur bei `--no-events` oder
fehlender Events-Datei ein, und beide überspringen die Karten ohnehin komplett (eine Zeile
weiter unten).

**Es bleibt:** die *Prämisse*, dass `drt_cache` ein DRT-Indikator ist, war falsch — es ist ein
Events-vorhanden-Indikator. Das ist jetzt als Kommentar an der Bedingung und als Regressionstest
(`test_drt_less_run_still_gets_lmd_link_geometry`) festgenagelt, damit der Befund nicht ein
zweites Mal aufgeschrieben wird. Der eigentliche Grund, warum `tours`/`stops` bei so einem Lauf
leer aussehen können, ist ein **anderer**: ohne `output_carriers.xml.gz` gibt es kein
Carrier-Match, und ungematchte Fahrzeuge werden bewusst weggelassen.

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

### 3.9 „Die Emissionszurechnung Fracht ↔ Pax lässt sich über die Verbunddifferenz gegen einen Pax-only-Zwillingslauf lösen"

Zurückgezogen 2026-07-31, **am selben Tag wie vorgeschlagen** (vorgeschlagen in `a685f7f` als
Option A samt Shapley-Aufbau B, verworfen nach Messung).

**Was behauptet war:** einen Lauf ohne Fracht bei identischem Seed fahren; die Differenz der
DRT-Fahrzeug-km *ist* der frachtverursachte Mehraufwand — exakt, ohne Aufteilungsannahme, ohne
Java-Eingriff. Darauf aufbauend eine Zwei-Spieler-Shapley-Aufteilung aus `v(beide)`, `v(pax)`,
`v(fracht)`, die sich exakt auf die Systemsumme summiert.

**Was die Messung zeigt** (`drt_vehicle_stats_drt.csv`, Iteration 150, Tabelle in §2.25):

1. **Falsches Vorzeichen.** Die DRT-Gesamtdistanz *sinkt* mit steigender Frachtmenge — `m1d010`
   (5.894 Pakete) liegt 3,6 % **unter** `ctrl1d` (0 Pakete). Fracht fahren kostet km; eine
   Differenz mit negativem Vorzeichen kann kein Mehraufwand sein.
2. **Die Differenz liegt im Rauschband.** `m1d050` stellt **ein** Paket zu und liegt trotzdem
   3,4 % unter `ctrl1d`. Das Rauschband auf der Gesamtdistanz ist damit mindestens ±3,5 % — die
   −3,6 % von `m1d010` sind vollständig darin. Die Differenz zweier Läufe misst hier den
   Replanning-Drift, nicht den Effekt.
3. **Die Spieler sind nicht fest.** Ursache von (1) und (2) ist die Pax-Verdrängung (§2.25):
   `m1d010` bedient 15,4 % weniger Pax-Distanz als `ctrl1d`. Shapley setzt feste Spieler voraus;
   wenn „Pax" zwischen `v(pax)` und `v(beide)` um 15 % schrumpft, ist es nicht derselbe Spieler.
   B rechnet dann, ohne etwas zu bedeuten.

**Was bleibt:** die Kostenkritik an A war *nicht* der Grund — sie war sogar unbegründet. Das
Kontrafaktum „gar keine Fracht" hängt nicht am Frachtparameter, `ctrl1d` deckt den ganzen 1d-Sweep
ab und der χ<0-Pfad (`ChiGateInsertionCostCalculator`, „hard-closed mode") den ganzen 1c-Sweep;
Zusatzkosten wären null gewesen. A scheitert an der Auflösung, nicht am Preis.

**Lehre:** eine Differenz zweier Simulationsläufe braucht vor der Empfehlung einen Abgleich gegen
das Rauschband — und in einem Lauf mit Replanning ist „alles außer dem Behandlungsparameter bleibt
gleich" keine Annahme, die man kostenlos haben kann. Verallgemeinert für diesen Stack: **direkt
gemessene Größen (Regimesplit, Anteile je Link, marginale Insertion) sind Differenzen zweier Läufe
vorzuziehen**, weil letztere den kompletten Replanning-Drift erben. Der 1d-Regimesplit (§1.4) war
von Anfang an die bessere Wahl; meine inkrementelle Alternative war ein Rückschritt.

### 3.10 „Das engere Baseline-Fenster (08–20 Uhr) drückte die Zustellquote — ein Teil des Integrationsvorteils wäre ein Fenster-Artefakt"

**Geglaubt** (2026-07-30, Begründung der Fenster-Vereinheitlichung, §1.2): weniger Zustellzeit ⇒
systematisch niedrigere Baseline-Zustellquote ⇒ die Vereinheitlichung korrigiere einen realen
Bias zu Lasten der Baseline.
**Gemessen** (2026-07-31): base10c (08–20 Uhr) 93,47 % vs. basew21 (07:30–21 Uhr) 93,61 % —
+0,14 pp, innerhalb der 0,53-%-Demand-Drift (§2.30); `unassignedParcels=0` in **beiden**
Läufen. Das alte Fenster hat jsprit **nie gebunden** — die Baseline-Zustellquote besteht
vollständig aus dem kosmetischen Not-at-home-Overlay (M10), das vom Fenster unabhängig ist.
**Was bleibt:** die 21:00-Vereinheitlichung selbst (§1.2) — als Design-Hygiene und
Versprechens-Vergleichbarkeit (drei Lieferversprechen → eines, §2.21), nicht als
Bias-Korrektur. Formulierungen wie „verzerrte den Zustellquoten-Vergleich zu Lasten der
Baseline" sind zurückgezogen; alte Baseline-Läufe sind wegen des Fensters *nicht* falsch,
wohl aber wegen Versprechens-Vergleichbarkeit und Demand-Stand neu zu fahren gewesen.

---

### 3.11 „Das χ-Gate ist die Ursache der nicht zugestellten Pakete in 1c" (drei Fassungen)

**Geglaubt** (2026-08-27, im Lauf eines einzigen Tages dreimal umformuliert):
1. *„χ=600 ist nahezu inert"* — aus der Erstordnungs-Tabelle der Detour-Minima (dort ~1 % der
   Pakete oberhalb 600 s).
2. *„Bei der Iso-Service-Flotte hat χ keinen brauchbaren Betriebsbereich"* — allein auf den
   χ=300-Punkt gestützt.
3. *„Der DRT-Kostenrechner sieht 1.500 s Standzeit und zieht praktisch immer etwas anderes vor"*
   — als Erklärung, warum die großen Segmente nie eingefügt werden.

**Gemessen** (2026-08-27): (1) χ=600 sperrt 5,6 % der Pakete, nicht ~1 % — die Erstordnungs-Kurve
liegt bei χ=300 um Faktor 7,4 daneben, und das Verhältnis gemessen/vorhergesagt springt über die
Punkte auf 1,56 / 7,4 / 5,6, es gibt also **keine Korrekturregel**. (2) Es gibt einen
Betriebsbereich mit scharfem Knick genau bei χ≈600: 27 Pax-Fahrten je pp Zustellung zwischen 600
und ∞, aber nur 6,9 zwischen 300 und 600. (3) `InsertionCostCalculator` rankt Einfügungen **für
einen** Request, nicht Requests gegeneinander — eine teure aber zulässige Einfügung würde genommen;
Verletzungen werden ohnehin bepreist, nicht abgelehnt (`DiscourageSoftConstraintViolations`). Die
Ursache war die Segmentaufteilung (§2.46), nicht der Gate: die Opfer lagen in *jedem* Arm unter dem
Gate, und ihr Ergebnis ist nicht monoton in χ.

**Was bleibt:** die Detour-Minima aus §2.31 taugen zur **Platzierung** von Sweep-Punkten
(Reihenfolge, Größenordnung), nicht zur Vorhersage — als quantitatives Instrument sind sie
zurückgezogen. Und: χ ist ein **Stressor** des Wettlaufs um paketleere Fahrzeuge, kein direkter
Verursacher der Ausfälle. Die Lehre für die Methodik ist die Fehlersuche selbst — die Ursache war
erst durch Verfolgen derselben Segment-IDs über vier Arme sichtbar, aus keinem einzelnen Lauf.

### 3.12 „Die geometrische Reichweitenschranke ist bindend, DRT ist nicht reichweitenfrei elektrifizierbar"

**Geglaubt** (2026-08-26, BACKLOG-DONE „Ladefenster-Analyse", `data/README.md`): der längste
Fahrblock von 445,5 km (1d) bzw. 566,2 km (Baseline) übersteigt die maximal angenommene
Reichweite von 250 km selbst im großzügigsten 20-min-Fenster — die Schranke sei damit
**bindend** und die Flotte in der jetzigen Disposition nicht reichweitenfrei elektrifizierbar.

**Gemessen** (2026-09-03, nach §2.56): die Aussage hing an den 250 km, und die entsprachen bei
unserem eigenen Verbrauch **62 kWh** nutzbarer Batterie — weit unter Markt. Mit einem real
existierenden 113-kWh-Fahrzeug reißen im 20-min-Fenster **9 von 135 Fahrzeugtagen (6,7 %)**
die Reichweite, nicht 31,1 %. Die Baseline liegt bei 21 von 120 (17,5 %), 1c bei 5,4 %
[2,1–9,3] über fünf Seeds. (Die erste Fassung dieses Eintrags nannte 3 von 135 — das war ohne
die Nebenverbraucher aus §2.63, die die Reichweite von 456 auf 396,4 km drücken. Der Tail ist
damit dreimal so groß wie zuerst gerechnet.)

**Was bleibt:** der längste Einzelblock (500,4 km im 1d-Arm) liegt weiter über 456 km, die
Schranke ist also nicht verschwunden — sie ist von einem **Flottenproblem zu einem
Randproblem** geworden. Nicht mehr belastbar ist jede Formulierung, die „nicht
elektrifizierbar" oder „Schranke bindend" enthält.

⚠️ **Nachtrag desselben Tages, eigene Überdehnung korrigiert.** Hier stand zuerst „97,8 % der
Fahrzeugtage sind fahrbar". Das ist zu stark: `drive_block_exceed` unterstellt, dass jede
STAY-Phase ≥ Fensterbreite das Fahrzeug **voll** nachlädt, und das sind bei 113 kWh im
20-min-Fenster **339 kW** je Halt (170 kW bei 40 min, 113 kW bei 60 min). Eine reale
Depot-Wallbox liefert in 20 min 3,67 kWh bei 11 kW bzw. 7,33 kWh bei 22 kW — 15 bzw. 30 km.
Die Kennzahl ist also nicht ladeannahmefrei, sondern trägt die optimistischste Ladeannahme,
die es gibt. Wer sie ohne diesen Satz zitiert, verkauft eine Obergrenze als Machbarkeit —
derselbe Fehlertyp wie die zurückgezogene Fassung darüber, nur mit umgekehrtem Vorzeichen.

**Die annahmefreie Gegenkennzahl** ist der Energiebedarf je Fahrzeugtag gegen die
Batteriekapazität — sie sagt, wie viele Fahrzeugtage *mindestens einmal* zwischenladen müssen,
egal wie der Tag angeordnet ist:

| Batterie | 1d f135 (n=135) | Baseline (n=120) | 1c (n=140, 5 Seeds) |
|---|---|---|---|
| Ford 70 kWh | 117 (86,7 %), max 2,21 × | 112 (93,3 %), max 2,36 × | 97,0 [94,3–97,9] % |
| VW ID.Buzz 86 kWh | 99 (73,3 %), max 1,80 × | 107 (89,2 %), max 1,92 × | 87,1 [85,0–89,3] % |
| Mercedes eSprinter 113 kWh | **57 (42,2 %)**, max 1,37 × | 87 (72,5 %), max 1,46 × | 42,7 [37,9–46,4] % |

Median-Fahrzeugtag (kWh, inkl. Nebenverbraucher): 1d 107,9 · Baseline 123,1 · 1c 109,9
[106,7–111,4]. p95 144,2 / 150,8 / 134,7. Max 154,9 / 164,9 / 148,0. Alle drei Arme gemessen
auf dem it250-Stand; 1c mit Seed-Fächer (§2.62).

**Belastbare Fassung, beide Zahlen als Klammer** (113-kWh-Fahrzeug): *42,2 % der Fahrzeugtage
brauchen mindestens eine Zwischenladung (Untergrenze, annahmefrei); 6,7 % stranden selbst bei
idealisiertem Vollnachladen an jedem 20-min-Halt (Obergrenze der Machbarkeit).* Baseline
72,5 % / 17,5 %, 1c 42,7 % / 5,4 %. Keine der beiden Zahlen ist
allein die Antwort — die Antwort liegt dazwischen und braucht ein energetisches Lademodell
(BACKLOG `[H]`, CHECKLIST B-1/B-2).

**Lehre — dieselbe wie §2.55, am selben Tag zweimal:** ein Parameter ohne Quelle trug ein
Vorzeichen. Bei der Netzintensität war es der Grenzzuschnitt, hier die Batteriegröße. Beide
Male sah die Kette in sich konsistent aus, weil die unbelegte Zahl nie gegen den *eigenen*
Verbrauchskanal des Modells geprüft worden war — der die Antwort schon enthielt.

**Konsequenz:** die Begründung des BACKLOG-Punkts `[H]` Energetisches Lademodell zitiert die
zurückgezogene Fassung und ist nachgezogen. Das Arbeitspaket bleibt sinnvoll, aber seine Frage
lautet jetzt „wie teuer ist der Ausläufer" und nicht mehr „ist es überhaupt möglich".

Verwandt: §2.56 (die neuen Schwellen und die externe Gegenprobe), §2.55 (derselbe Fehlertyp
auf der Netzintensität).

⚠️ **Nachtrag 2026-09-13 (§2.69).** Die Tabelle oben steht auf **1d f135**; der Iso-Service-
Punkt des Papers ist **f130**, und dort ist der Befund deutlich härter: **55,6 % statt 42,2 %**
brauchen eine Zwischenladung, **12,1 % statt 6,7 %** stranden im 20-min-Fenster. Ein Teil davon ist
die kleinere Flotte, 3,8 pp sind ein Zählfehler der ausgelieferten KPI (Regime-Split, §2.69). Die
Baseline-Zahlen 72,5 % / 17,5 % reproduzieren dagegen exakt. **Für das Paper gelten die Werte aus §2.69**, nicht die hier.

---

### 3.13 „Scharfer Knick bei χ≈600: 27 Pax-Fahrten je pp Zustellung“

`zurückgezogen` · 2026-09-03, durch die beiden Seed-Fächer (§2.52, §2.53). Vierte Rücknahme auf
dieser Achse — siehe §3.11 für die ersten drei.

**Geglaubt.** §3.11 hielt als „was bleibt“ fest, es gebe einen Betriebsbereich mit scharfem Knick
genau bei χ≈600: 27 Pax-Fahrten je Prozentpunkt Zustellung zwischen 600 und ∞, aber nur 6,9
zwischen 300 und 600. Das war die Begründung, χ=600 als Betriebspunkt zu wählen.

**Gemessen.** Der Quotient ist **Rauschen geteilt durch einen kleinen Nenner**. Der Zähler oberhalb
600 sind 181 Fahrten — 1,4 sd bei einer gemessenen Streuung von sd 130 (§2.52). Der Nenner sind
6,5 pp, weil oberhalb 600 fast keine Pakete mehr dazukommen; unter 600 sind es 34,9 pp. Der
„Knick“ misst also nicht die Steilheit eines Tauschs, sondern nur, dass χ oberhalb 600 die
Paketlast kaum noch bewegt (5.551 → 5.946, +7 %). Mit n=5 auf beiden Punkten trennen sich die
Pax-Mittel nicht (t=1,06).

**Was bleibt.** Der Tausch Pakete gegen Fahrgäste ist real, aber am **unteren** χ-Ende, nicht am
oberen: 9.695 Fahrten bei χ=150 gegen 9.163 bei χ=450 sind −532 bei einer Paketlast von +110 %,
also rund 4 sd. Die Vorzeichen-Logik — mehr einfügbare Pakete, mehr Standzeit, im Gleichgewicht
weniger Fahrgäste — trägt; sie ist nur dort sichtbar, wo χ die Paketlast wirklich bewegt. Und die
Richtung der Betriebspunkt-Wahl kehrt sich um: nicht χ=600, sondern χ=900 (§2.57).

⚠️ **Ebenfalls zu eng gefasst war meine eigene Zwischenaussage** „die Fahrgast-Servicequalität ist
über das ganze χ-Raster festgenagelt“. Sie stimmt als Beobachtung (Wartezeit ⌀ 688–702 s bei
verdreifachter Paketlast), trägt aber keine Null: die Spanne über das **ganze** Raster beträgt
14,6 s bei je n=1, die Spanne über fünf Seeds bei **einem** χ dagegen 21,3 s. Die Flachheit
**begrenzt** den Serviceeffekt, sie beweist ihn nicht als abwesend. Ebenso ungetrennt bleibt, ob
die Flachheit vom Mode-Choice-Gleichgewicht oder von 19 % Flottenauslastung kommt — dafür bräuchte
es einen Lauf ohne Mode Choice oder mit deutlich kleinerer Flotte.

### 3.14 „Der Iterationseffekt der Baseline beträgt +170 Fahrten“

`zurückgezogen` · 2026-09-06, durch das saubere Paar b120rgs.

**Geglaubt.** basew21 8.973 (150) → 9.143 (250) = **+170**. Die Zahl stand als Begründung
dafür, dass sich die Baseline beim Übergang auf den 250er-Goldstandard (§2.47) messbar
bewegt, und war das Maß, gegen das der 1c-Iterationseffekt gehalten werden sollte.

**Gemessen.** Das Paar änderte **zwei** Dinge: die Iterationszahl *und* die DRT-Threadzahl
(14 bei der 150er-Hälfte, 12 bei der 250er — §2.59). Das saubere Paar, bei dem außer
`lastIteration` nichts abweicht, ist b120rgs auf dem Sim: 9.076 → 9.143 = **+67**.

**Was bleibt.** Die Richtung und der 250er-Standard selbst; nur die Größe war um den Faktor
2,5 zu hoch. Bemerkenswert bleibt die Rangfolge: der **Nebeneffekt der Threadzahl (−103) ist
größer als der Effekt, den zu messen der ganze 250er-Aufwand dient (+67)**.

⚠️ **Ebenfalls falsch war meine eigene Diagnose des basew21-Defekts.** Ich hatte ihn der
Population zugeschrieben und daraufhin den POPHASH-Check gebaut. Die Populationen aller drei
Dev-Läufe sind byteidentisch (`f76fe8a8…`, dieselbe, die auch das Sim-Paar meldet) — **der
POPHASH-Check hätte diesen Fehler nicht gefangen**. Die Absicherung eines Paarvergleichs muss
ein vollständiger Config-Diff sein, nicht ein Hash über die Eingangspopulation. Im BACKLOG.

### 3.15 „Die 1d-Vollzustellung bricht zwischen 110 und 120 Fahrzeugen; ab 120 stellen alle Arme voll zu“

`zurückgezogen` · 2026-09-21, durch den dritten Seed bei f120 (§2.74).

**Geglaubt.** Stand 13.09.: f110 bricht bei beiden Seeds (0,817 / 0,841), f120 stellt voll zu — aber f120
war **ein** Arm (s1337). Daraus wurde „ab 120 stellen alle neun Arme 6.052/6.052 zu“ (PAPER-RUNS) und die
Kante „zwischen 110 und 120“.

**Gemessen.** `d1d_f120_d30_s3337` (Dev, fertig 13.09., in PAPER-RUNS bis 18.09. als „läuft“ geführt):
5.671/6.052, 50/54 Touren. `d1d_f120_d30_s1338` (IVS100, 18.09.): 5.631/6.052, 50/54. Quoten 0,937 und
0,930. Nur s1337 liefert 6.052.

**Was bleibt.** Die Kante liegt **zwischen 120 und 130** und ist bei f120 seedabhängig; f130 (3/3 voll)
bleibt Betriebspunkt, steht aber einen Schritt über der Kante statt zwei. f120 ist als Emissionspunkt
gesperrt. Die Lehre ist dieselbe wie in §3.14: ein Einzelarm an einer Kante ist kein Befund über die
Kante — dort entscheidet der Seed.

## 4 · Bewusst ausgeklammert

- **4.1 Passenger-Parcel Compensation (PPC)** — Profit-Redistribution nach Calabro et al. 2026:
  Fahrgäste, die paketbedingte Umwege tolerieren, werden aus dem Netto-Gewinn der
  Paketintegration per Fahrpreis-Rabatt entschädigt
  (PPC = (Netto-Gewinn − aggregierter Fahrgast-Diskomfort) / Fahrgastzahl). Adressiert
  **Nutzerakzeptanz** — eine der zwei Standing-Barrieren für Passenger-Freight-Integration (die
  andere: Regulierung). Synthetisches Fallbeispiel: ≈ 0,11–0,24 €/Fahrgast bei 100 Paketen/Tag
  (500 Fahrgastanfragen/Tag); bei 200 Paketen/Tag ≈ 0,21–0,28 €, aber Zustellerfolgsquote fällt
  auf 70–76 %. Autoren empfehlen öffentliche statt Operator-Finanzierung.
  HAGRID misst bislang nur operative Machbarkeit, keine Fahrgast-Kompensation. Fare-Kanal ist
  aktuell ohnehin tot. **Prüfen vor der Evaluation** (BACKLOG). _(2026-07-15)_

- **4.2 DOF-Kontrollarm (M12)** — „Dedicated Online Freight" = Shared-Use-Dispatch + Fahrzeug,
  nur Pakete, keine Pax. Würde den **reinen** Integrationseffekt (Shared-Use vs. DOF) vom
  Tooling-/Fahrzeug-Effekt (DOF vs. offline-Baseline) isolieren und eine faktorielle Zerlegung
  vervollständigen (Pax-allein = χ=0-Lauf / Fracht-allein = DOF / beide = Shared-Use).
  Priorität liegt auf Systemebene → aufgreifen, wenn fürs Paper eine mechanistische
  Zusatzaussage gebraucht wird. _(2026-07-20)_

- **4.3 Vollsimultaner nativer `CargoRequest`-Fork (Option C)** — die architektonisch saubere
  Alternative zu Option A (§1.1), **zurückgestellt wegen Aufwand**, nicht wegen Fehlern.
  Der DRT-Request-Lebenszyklus ist durchgängig personengebunden (`DrtRequest implements
  PassengerRequest`, `DefaultPassengerEngine`, `DrtStopActivity`/Passenger-Handler; eine leere
  Passenger-ID-Liste wird per `Preconditions` abgelehnt, eine künstliche ID ohne Agent crasht beim
  Pickup). Ein eigener `CargoRequest`-Typ, der *gleichzeitig* mit Pax auf demselben Fahrzeug
  fährt, erfordert die Generalisierung von `InsertionGenerator` / `VehicleEntry` / `StopWaypoint`
  / Occupancy — ein **tiefer Fork des drt/dvrp-Contribs** (verliert Upstream-Wartung,
  Forschungs-Softwareaufwand von Monaten). Die native `drt-extensions/services`-Vorlage deckt nur
  die **exklusive** Phase ab → gehört zu 1d, nicht zu Co-Riding.
  Quelle des Vorschlags: externes Dokument „3.2 Fracht-Requests nicht als Dummy-Passagiere
  modellieren" (`Research/Paper/City Logistics/Dummy_Chat.txt`) — technisch korrekt, adressiert
  aber den exklusiven Fall, nicht Co-Riding (§3.2.7 dort räumt das selbst ein).
  **Reaktivieren, falls** die Event-/KPI-Kontamination in der Evaluation trotz gehärtetem D10
  untragbar wird (§2.4). _(2026-07-20)_

- **4.4 Volle Multi-Boundary-AESA / volle LCA** — Scope für 6 Seiten: Climate-Boundary
  quantitativ (CO₂e-Budget-Downscaling), Aerosole (PM) + Novel Entities (Reifen-Mikroplastik)
  qualitativ. Der SOS-Layer ist Methodik-, nicht Code-Aufwand: Downscaling globaler Grenzen auf
  Region/Sektor (AESA-Literatur: Bjørn & Hauschild, Ryberg et al., Richardson et al. 2023) — die
  **Allokationswahl ändert Ergebnisse um Größenordnungen**, muss also begründet und als
  Bandbreite gezeigt werden. Cradle-to-Grave nur qualitativ (§1.4). _(2026-07-28)_

- **4.5 Phase-2-Deferrals** — Packstationen/Locker (braucht Standortdaten, → §2.10),
  Ride-and-Collect, mobile Packstation, verschiedene Van-Größen als eigene Dimension.
  Alle bewusst aufgeschoben. _(2026-07-14)_

- **4.6 Case-Study-Area bleibt Hoyerswerda** — die Erweiterung zum zusammenhängenden
  Hoyerswerda↔Ruhland-Korridor (DRT als Bahn-Zubringer = natives Lausitz-Konzept) ist erst
  **~2027** ein Thema, konkret wenn es um die Simulation konkreter Policies geht. Muss **vor**
  einem finalen Headline-Run entschieden sein (Vergleichbarkeit). Folge: der
  „Bahn-Zubringer"-Kartenlayer ist 2026-07-20 entfernt worden (BACKLOG trägt die
  Wieder-Einbau-Notiz). _(User-Entscheidung 2026-07-20)_
