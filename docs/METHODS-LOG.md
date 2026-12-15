# HAGRID Methods-Log — Entscheidungen, Limitations, zurückgezogene Befunde

> Split 2026-12-02: Die Lausitz-Studie läuft in TUBS-IVS/LUPIN weiter, mit eigenem Methods-Log
> unter denselben Nummern. Fehlende Nummern hier sind Lausitz-Einträge; das vollständige
> gemeinsame Log steht am Tag `lausitz-split`.

Sammlung der **methodischen Substanz** der HAGRID-Arbeit: Hannover-Kapazitätsstudie und der
gemeinsame Kern (`hagrid.core`: jsprit-Setup, Scoring, Java-Dashboard). Hier steht, was
entschieden wurde und warum, welche Kennzahlen wie belastbar sind und was sich als nicht haltbar
erwiesen hat.

**Konsument ist das Paper** (Methods · Limitations · Discussion), nicht die Tagesplanung.
Deshalb gliedert dieses Dokument nach Zweck, nicht nach Szenario oder Datum.

**Abgrenzung zu den Nachbardokumenten:**

| Dokument | Inhalt | Lebenszyklus |
|---|---|---|
| [BACKLOG.md](BACKLOG.md) | was noch **zu tun** ist | stirbt beim Erledigen |
| **METHODS-LOG.md** (hier) | was wir **wissen/entschieden** haben und was davon nicht trägt | wird annotiert; Lausitz-Anteile nach LUPIN |
| [BACKLOG-DONE.md](BACKLOG-DONE.md) | was **erledigt** wurde, mit Nachweis/Commit | Archiv |

BACKLOG und BACKLOG-DONE sind seit 2026-11-03 lokale Arbeitsdateien (nicht versioniert).
Verweise dorthin lösen nur in einem Arbeits-Checkout auf, nicht im öffentlichen Repo.

**Status-Marken:** `trägt` = gemessen/belegt und über dem Rauschen · `vorläufig` = gesetzt, aber
noch nicht belegt · `zurückgezogen` = war ein Befund, ist keiner mehr · `offen` = Entscheidung
steht aus.

**Pflege:** Jeder Eintrag trägt Datum, Status und, wo es einen gibt, den Reproduktionspfad.
_Zuletzt aktualisiert: 2026-12-15._

**Durchsicht 2026-12-15** (Code-Verweise gegen `ce3bad0` geprüft, Zeilennummern nachgezogen):

| Was | Wohin |
|---|---|
| §1.3, §2.9, §3.2, §3.7 (PANDA-Nachfragemodell; es liefert nur die Lausitz-Nachfrage) | entfernt, vollständig in LUPIN |
| Lausitz-Anteile in §1.5 (jsprit-Cache, Berichtsregel Paketausfälle), §2.5, §2.6, §2.30, §2.33 (1c/1d), §2.34, §2.51, §2.73, §2.80 | entfernt bzw. auf einen Verweis gekürzt, vollständig in LUPIN |
| Code, der mit dem Split ging (Kostenmodell C, `JspritConstructionHeuristicTest`, DRT-Pfadabbruch) | im jeweiligen Eintrag als Stand 2026-12-15 vermerkt |

---

## 1 · Methodische Entscheidungen

### 1.5 Reproduzierbarkeit

- **jsprit-Seed ist steuerbar: `-Dhagrid.jsprit.seed`** — `trägt` · 2026-07-28, Commit `06c2707`
  (`HAGRIDRouterUtils.JSPRIT_SEED_PROPERTY`).
  **Gotcha für jeden, der das nachbaut:** jsprits globales `RandomNumberGeneration.setSeed()`
  wirkt **nicht** — `Jsprit.Builder` holt seinen RNG über `newInstance()`, das immer den festen
  `DEFAULT_SEED` nimmt. Tragender Hook ist `Builder.setRandom()` vor `buildAlgorithm()`.

- **MATSim-Seed ist CLI-Key, nicht globaler Default** — `trägt` · 2026-07-27
  Vorher globaler Default → Runs waren nicht per Punkt reproduzierbar. Enabler für Fehlerbänder.

- **Berichtsregel für km-basierte KPIs: ≥10 Sim-Runs, Mittelwert + Min/Max** — `trägt` · 2026-07-28
  Ersetzt die frühere 3–5-Seed-Empfehlung. Begründung: §2.1 (Rauschboden) + §2.2 (mehr
  jsprit-Iterationen helfen nicht).

---

## 2 · Limitations & Rauschböden

### 2.1 jsprit-Rauschboden auf der Fahrleistung: 6,5 %

`trägt` (gemessen, nicht geschätzt) · 2026-07-28 · gemessen an den Lausitz-LMD-Carriern
(identischer Stand, 100 Iterationen, nur anderer `-Dhagrid.jsprit.seed`). Der Mechanismus hängt an
der Kostenfunktion der Vantypen und gilt damit für jede Planung mit `configureAlgorithm` (§2.33).

Pakete und verpasste Pakete bitgleich, aber: **Fahrzeug-km −6,5 %** · km/Paket −6,5 % ·
Tour-Stunden −3,2 % · Touren −1,6 % · **Gesamtkosten nur −0,8 %**. Je Carrier bis **±30,6 %** km,
Tourenzahlen kippen mit.

| Kennzahl | Signal/Rauschen | Verdikt |
|---|---|---|
| Gesamtkosten | 6× / 14× | **trägt** |
| Touren | 4× | **trägt** |
| Tour-Stunden | 2,4× / 3,4× | knapp |
| km/Paket | **0,5×** | **im Rauschen** |

Der Alternativ-Seed findet die *bessere* Lösung (−6,5 % km bei −0,8 % Kosten): Der Lauf mit
Default-Seed 4711 ist **beliebig, nicht gut**. Distanzen sind bei 100 Iterationen unkonvergiert und
pessimistisch verzerrt, Kosten praktisch ausoptimiert.

**Mechanismus (präzisiert 2026-08-11, → §2.33):** Die Zielfunktion ist fixkostendominiert, und
**Zeit ist gar kein Term** (`costsPerSecond = 0` in allen `ct_cep_*`-Vantypen; der Fixsatz hängt an
der Tour, nicht an ihrer Dauer). jsprit optimiert die Fahrzeugzahl und hat kein Signal, eine Tour
zu verkürzen. **Fahrzeugzahl konvergiert, Tourengeometrie nicht.** Der Fixkostenanteil ist
basisabhängig, keine Modellkonstante: 81,4 % / 72,2 % auf zwei Lausitz-Ständen, 88,3 % auf dem
Hannover-Lauf `230v2`.

**Bestätigt bei `jspritIter=1000` (2026-07-30, §2.2):** ein Carrier, 3 Seeds, **7,61 % km-Spanne
bei 0,00 % Tourenspanne**, ~0,7 % Kostenspanne. Zusätzlich instabil ist der **Flottenmix** bei
fester Tourenzahl (Touren je Van-Typ `_s`/`_m`/`_l`: 6/13/0 · 8/10/1 · 6/12/1, Σ jeweils 19).
Jede KPI, die an der Fahrzeuggröße hängt (z. B. größenklassenabhängige Emissionsfaktoren), erbt
diesen zweiten Rauschkanal.

### 2.2 `jspritIter=100` genügt nicht für km-basierte KPIs — und mehr Iterationen helfen nicht

`trägt` · 2026-07-28, korrigiert 2026-07-30 · gemessen an den Lausitz-LMD-Carriern.
Ausreichend für Flotten- und Kostenaussagen, nicht für Fahrleistung, km/Paket oder
distanzbasierte Emissionen.

**Laufzeit skaliert mit `jobs^1,4`** (über drei Carrier-Paare stabil: 1,38 / 1,38 / 1,40),
superlinear, aber nicht quadratisch. Sieben Carrier mit 143–824 Jobs brauchten bei 100 Iterationen
zusammen 64 min (der größte 22,3 min).

Die Iterationsgeduld wächst mit: `calculateNoImprovementThreshold` =
`min(iters/4, round(14·ln iters))` → **25** bei 100, **97** bei 1000
(`HAGRIDRouterUtils:232-237`). Eine ×10-Hochrechnung ist deshalb zu niedrig: Gemessen braucht der
größte Carrier (875 Services) bei 1000 Iterationen **~5,0 h** auf dem Dev-PC statt hochgerechneter
3,7 h. Eine Hochrechnung auf einen ganzen Arm wird bewusst nicht gemacht (→ §3.8).

**Sonde `jspritIter=1000`, größter Carrier, 3 Seeds:**

| Seed | Plan-km | Touren |
|---|---|---|
| 4711 | 586,2 | 19 |
| 1234 | 576,0 | 19 |
| 9876 | 542,9 | 19 |

km-Spanne (max−min)/Mittel **7,61 %**, also nicht kleiner als der 6,5-%-Rauschboden bei 100
Iterationen. ⇒ **Der Iterations-Hochlauf ist verworfen, weil er nicht wirkt, nicht weil er teuer
ist; der Multi-Seed-Fächer (§1.5) ist die Antwort.** Vorbehalte: n=3 (Spannweite, keine
Streuungsschätzung), ein Carrier statt Arm, andere Maschine. Die Sonde lief über den
Lausitz-Vorlauf (`-Dhagrid.jsprit.onlyCarrier`), der jetzt in LUPIN liegt.

### 2.5 Berichtete Zustellquote: die Regel unterscheidet sich je Gebiet

`trägt` · entdeckt 2026-07-27 (Lausitz: −14 % verpasste Pakete gegen das Soll), Mechanismus
2026-11-03 mit `analysis/common/delivery-rate/` (`measure_all.py`, `decompose.py`).

| Region | Regel im Code | Folge |
|---|---|---|
| Hannover | `CarrierGenerator.adjustDeliveryRatesConsideringB2B` (`:253`) rechnet so zurück, dass die **Gesamtquote** trifft; Ausnahme UPS/FedEx behalten das Soll als B2C-Quote (`:290-297`). Ziehung in `determineMissedParcels` (`:1050`), Sollwerte `HagridConfig.java:209-227` | fünf Provider in allen 28 Provider-Läufen innerhalb ±2,3 σ der Code-Erwartung; UPS/FedEx erwartet 97,2/97,8 %, berichtet 96,9–97,9 % (B2B-Anteil 82/88 %, gezählt über die Attribute `b2b`/`b2c`, weil verschmolzene Services `MIXED` sind) |
| Lausitz | Soll direkt als **B2C-Quote** | Gesamtquote liegt systematisch über dem Soll; Zerlegung in LUPIN §2.5 |

**Folge für Hannover:** Die berichteten Quoten treffen im Erwartungswert das konfigurierte Soll, bei UPS/FedEx liegt
die Gesamtquote planmäßig darüber. Die Regeln wurden bewusst **nicht** vereinheitlicht
(User 2026-11-03).

### 2.6 Kostenfunktion: Hannover hat nur die Legacy-Sätze

`vorläufig` · Stand 2026-12-15, am Code geprüft.

- Die einzige €-Quelle in HAGRID ist das Java-Dashboard mit den jsprit-Sätzen der Vantypen
  (Tagespauschale je Tour, `costsPerSecond = 0`). Zerlegung und Defekte: §2.33. Die Paperzahl
  `cost_eur` = `costFix + costDist + costOT` (`analysis/hannover/sweep/build_paper_analysis.py`).
- Das Python-Platzhaltermodell (25 €/Fzg-Schicht-h, `_placeholder`-Zeilen) und das Lausitz-Kostenmodell
  C (direkte Betriebskosten) lagen im KPI-Paket `analysis/lausitz/kpi` und sind mit der Studie nach
  LUPIN gegangen (dort §1.6/§2.6).
- **Alle €-Zahlen aus HAGRID stehen unter dem Vorbehalt aus §2.33.** Die *Richtung* von
  Kostenvergleichen ist robust, das Niveau nicht.

### 2.30 Demand-Input-Drift Dev-PC ↔ Sim-PC (Lausitz-Eintrag)

`trägt` · 2026-07-31, Sync erledigt 2026-08-25. Betrifft die PANDA-Nachfrage der Lausitz;
Volltext in LUPIN §2.30. Der Eintrag bleibt hier stehen, weil
`analysis/hannover/sweep/provenance/README.md` für den v4-Stand darauf verweist: Der Sim-PC fuhr
bis zum 25.08. den Nachfragestand `BC86ECC5…` (`level_ctrsnap_central`), seither `FDAC2435…`
(`level_central`). Beide Hashes bezeichnen die Lausitz-Shapefile-Nachfrage.

### 2.33 Die LMD-Kostenfunktion bepreist keine Zeit — der Tagesfixsatz je Tour ist der ganze Personalkanal

`trägt` (gemessen, nicht geschätzt) · 2026-08-11, Code-Stand geprüft 2026-12-15 · betrifft
**alle** €-Zahlen des Java-Dashboards; gebunden über `ScoringFunctions`
(`HAGRIDSimulationModule:68`).

**Was in die berichtete Summe eingeht** (`DashboardGenerator:1398-1427`) — gemessen auf
`BASECASE_13052025_230v2` (663 Zustelltouren, 97.528 Pakete, 30.282 km, 4.449 Tour-h):

| Term | Formel | Wert | Anteil |
|---|---|---|---|
| Fixkosten | 663 Touren × 189,15 €/Tag | **125.406,3 €** | **88,3 %** |
| Distanz | Linklängen × 3,864e-4 €/m | 11.180,0 € | 7,9 % |
| Overtime | 5 € pauschal je Aktivität > 7,5 h | 5.425,0 € | 3,8 % |
| Zeit | Fahrzeit × `costsPerSecond` = **0** | **0,0 €** | 0 % |
| **Σ** | | **142.011,4 €** | |

**Getrackt, in Euro ausgewiesen und aus der Summe geworfen:** `costActivity` 93.904,9 €
(Standzeit × **0,008 €/s**, hardcoded `ScoringFunctions:139`) und `costTimeWindowPenalty`
31.005,0 € (Verspätung × 5 €/s ≙ 18.000 €/h — ein Scoring-Gerät, kein Preis). Beide werden im
Dashboard als Balken *gezeichnet*.

**1. Es gibt keinen zeitproportionalen Kostenterm.** `costsPerSecond="0.0"` steht explizit in allen
`ct_cep_*`-Vantypen (`HAGRID_vehicleTypes2.0.xml`), während `ct_car` (0,00628) und `ct_bus` (8e-4)
Werte tragen — die Null ist eine Typentscheidung, kein Default. Der einzige echte Zeitterm
(`costActivity`) ist aus der Summe genommen. **Kein Bug, eine Setzung — aber eine, die das Modell
blind macht für alles, was Zeit kostet.**

**2. Der Fixsatz ist eine Tagespauschale je _Tour_, unabhängig von der Dauer.** Auf 230v2 (Median
7,35 h, Mittel 6,71 h) liegen **32 % der Touren unter 7 h**, 7 % unter 3 h; die kürzeste (0,72 h)
zahlt 189,15 € ≙ **263 €/h**, die längste (12,64 h) ≙ 15 €/h. Für jsprit heißt das: Touren
zusammenlegen lohnt, Touren *verkürzen* nie. Das ist der Mechanismus hinter §2.1/§2.2.

**3. Dass im Fixsatz ein Fahrer steckt, ist Inferenz, kein Beleg.** Eine Quelle für 171,78/189,15 €
existiert im Repo nicht, `ct_cep_size_s` (154,41 €) ist aus den beiden anderen linear interpoliert.
Indizien für den Fahrer: 189 €/Tag ist für Kapital+Wartung+Versicherung eines Transporters zu hoch
(real 30–60 €), und 125.406 € / 4.449 Tour-h = **28,2 €/h implizit** — praktisch die 28,8 €/h, die
das Activity-Scoring separat ansetzt. Gegen-Indiz: 189,15 € lassen sich nicht in ein plausibles
Fahrzeug *plus* einen vollkostenrechnenden Fahrer zerlegen (25–30 €/h über 7 h wären schon
175–210 €). Der Satz ist also zusätzlich zu niedrig, vermutlich Netto-Lohnbasis.

**4. Zwei echte Defekte im Scoring** (Stand 2026-12-15 unverändert im Code):
- `costFix` im Carrier-Attribut ist **immer 0** — `CostAttributeWriter.finish()`
  (`ScoringFunctions:100-103`) schreibt, bevor `VehicleEmploymentScoring.getScore()` die Fixkosten
  akkumuliert (`:256`; `SumScoringFunction` ruft erst alle `finish()`). Folge: das Java-Attribut
  `costTotal` (230v2: 148.635,6 €) ist `dist+activity+overtime+twPen` **ohne** Fix, die
  Board-Summe ist `dist+fix+overtime` **ohne** activity/twPen. **Zwei Totale mit disjunkten
  Auslassungen, keins davon sind die Kosten.** Das Board umgeht den Defekt, weil es die Fixkosten
  selbst aus den Fahrzeugtypen nachschlägt (`lookupFixedCost`); wer das Carrier-Attribut liest,
  nicht.
- Overtime: `isExceedingWorkTime` wird deklariert und **nie auf `true` gesetzt**
  (`ScoringFunctions:146,184`) → 5 € feuern je Aktivität statt einmal je Tour; Bezugspunkt ist
  zudem die erste Aktivität des **Carriers**, nicht der Tour. Der Term ist damit
  fensterabhängig statt arbeitszeitabhängig, und mit ihm verschiebt sich der Fixkostenanteil
  (§2.1).

**5. Zwei Distanzmaße im selben Blob, systematisch 4,6 % auseinander.** `distKm` × `costPerKm`
ergibt konsistent mehr als `costDist`: Verhältnis **0,950–0,958 über alle 14 lokal vorliegenden
Hannover-Boards**. Nicht die Low-Util-Re-Allokation (230v2: keine Tour unter der 5-%-Schwelle).
**Mechanismus ungeklärt.** Für €-Summen irrelevant (4,6 % auf einen 7,9-%-Posten = 0,4 % der
Gesamtkosten), für jede €/km- oder km-Kennzahl nicht.

Code gelesen 2026-11-03 (nichts gemessen):

| Größe | Quelle heute | Zählweise |
|---|---|---|
| `distKm` | **eventbasiert**, nicht der Plan: `DashboardGenerator.precomputeEventMaps:177-186` | Σ Linklängen der Link-Leave-Events je Fahrzeug |
| `costDist` | `ScoringFunctions.handleLeg:307-324` → Attribut `costDistance` | je Leg Startlink + Zwischenlinks + Ziellink ⇒ jeder Stopp-Link doppelt |
| jsprit-Distanz | `ZoneBasedTransportCosts.computeAndCacheTransportData:1105-1108` | Startlink + Zwischenlinks, ohne Ziellink; geht in keine der beiden Größen ein |

Das Vorzeichen widerspricht: Die Doppelzählung macht `costDist` *länger*, gemessen wurde es
*kürzer*. Entweder wirkt ein zweiter Effekt, oder die Messung vom 2026-08-11 stand noch auf dem
planbasierten `distKm`. Ein Fix in `ScoringFunctions` wurde am 2026-11-03 gestoppt (er hätte
damals auch Lausitz-Zahlen verschoben) und ist nicht wieder aufgenommen; Hannover ist seit
2026-11-25 zurückgestellt.

**Konsequenz für die Kapazitäts-Sensitivität.** Die Kostenkurve folgt der **Tourenzahl** (−81 %
von cap 30→280), nicht den **Tourstunden** (−37 %). Probeweise nachgerechnet mit einem
Zwei-Term-Modell (F_Fzg 40 €/Tag + w 21,31 €/h, niveauverankert auf 189,15 € bei 7 h, Distanz und
Overtime unverändert):

| cap | Touren | Tour-h | alt € | neu € | Δ |
|---|---|---|---|---|---|
| 30 | 3.357 | 7.095 | 672.391 | 322.864 | **−52,0 %** |
| 100 | 1.077 | 4.723 | 227.670 | 167.671 | −26,4 % |
| 190 | 671 | 4.468 | 141.558 | 136.672 | −3,5 % |
| 280 | 652 | 4.451 | 142.329 | 139.923 | −1,7 % |

Fast reiner Low-Cap-Effekt. Vorzeichen und Monotonie bleiben, die **Stärke** nicht: die Ersparnis
cap 30 → 280 fällt von **−78,8 % auf −56,7 %**. Das Kostenminimum wandert von cap 240 auf 190,
liegt aber in einem Plateau von 2,4 % Spanne — daraus ist keine Optimum-Aussage zu bauen.
**Ausdrücklich unberührt:** der Arbeitszeit-/Kapazitäts-Crossover bei ~170 (§2.79). `classify()`
(`extract_sweep.py:125-135`) prüft nur `durH > 7.0` und `parcels > 0.9·cap`; da geht kein Euro ein.

**Beschlossene Korrekturregel für den Hannover-Sweep** (Entscheidungen 2026-08-11):

- **Regel = „Zwei-Term-Rekonstruktion"** — `F_Fzg + w × durH` statt der Tagespauschale,
  niveauverankert über `F_Fzg + w × 7 h = 189,15 €`. Strukturell identisch mit einem späteren echten
  Fix. `max(0, durH − 7) × w × Zuschlag` ersetzt die kaputte 5-€-Overtime-Pauschale, und der
  Lohnterm über `durH` **subsumiert** `costActivity` (nicht zusätzlich draufrechnen).
  `costTimeWindowPenalty` bleibt draußen.
- **Kalibrierung `F_Fzg ≈ 40 €/Tag` → `w = 21,31 €/h`** (User-Vorentscheidung). Bewusst akzeptiert:
  das liegt unter Arbeitgeber-Vollkosten (25–30 €/h) und unterzeichnet die Personalkosten um ~⅓ —
  jetzt aber **sichtbar an einer Zahl**. Die Niveaukorrektur gehört in den echten Fix.
- **Darstellung: beide Kurven zeigen**, Konventionswechsel explizit, kein stiller Tausch.
- **Distanzkosten nicht neu rechnen** — `costDist` aus `CARRIER_DETAIL` unverändert übernehmen.
- **Stand 2026-12-15:** v2–v4 sind vollständig (114 Läufe, §2.79), angewandt ist die Korrektur
  nicht: `build_paper_analysis.py` beschreibt sie im Vorbehalt, rechnet aber die Legacy-Summe.

**Reproduktion:** Zerlegung aus den `COSTS` / `SUMMARY` / `CARRIER_DETAIL`-JSON-Blobs der
Java-Dashboards (`hagrid-matsim-output/*/analysis/HAGRID_Dashboard_*.html`); Carrier-Attribute
gegengelesen aus `*.output_carriers.xml.gz`. Sweep-Nachrechnung auf
`analysis/hannover/sweep/sweep_kpis.csv`.

### 2.34 `BEST_INSERTION` als Konstruktionsheuristik: ~21 % zu viele Touren — behoben, trifft Hannover nur in der Startlösung

`trägt` (gemessen; Ursache behoben 2026-08-11) · betrifft `HAGRIDRouterUtils#configureAlgorithm`.

`configureAlgorithm` setzte `Jsprit.Parameter.CONSTRUCTION` auf `BEST_INSERTION` und überschrieb
damit jsprits Default `REGRET_INSERTION`, ohne Quelle oder Begründung. Seit 2026-08-11 steht dort
`REGRET_INSERTION` (`HAGRIDRouterUtils:170`).

**Mechanismus.** `BEST_INSERTION` ist greedy je Job. Eine frische Route zu eröffnen kostet dabei nur
die Depot-Stichfahrt, weil die **Fixkosten während der Insertion unsichtbar** sind (jsprit 1.8:
`FIXED_COST_PARAM` per Default 0, Fixkosten-Zweig in `JobInsertionCostsCalculatorBuilder.build()`
auskommentiert). Ruin-and-Recreate heilt den Anfangsfehler nicht: Eine halb geleerte Tour zahlt
ihre volle Tagespauschale weiter (§2.33 Punkt 2).

**Messung** (Lausitz-LMD, 7 Carrier, 3.123 Zustellungen, `jspritIter=100`, identische Inputs):
Touren **52 → 41 (−21,2 %)**, Plan-Distanz −33,9 %, Kosten (Fix + Distanz) −17,9 %, Arbeitsstunden
−9,1 %; Pakete und Stops je Carrier identisch, `unassignedJobs = 0`. Das ist Bias, nicht Rauschen:
Die Fahrzeugzahl konvergierte stabil, nur auf einen zu hohen Wert. Laufzeit +9,2 % (gepaarte
Messung). Ausgeschlossen als Ursache (Zehn-Arm-Probe auf einem Carrier): Fahrzeugkosten,
`FIXED_COST_PARAM`, Ruin-Größe.

**Hannover (Nachtrag 2026-09-30, → §2.77):** `configureAlgorithm` baut dort nur die
Step-A-Startlösung (`jsprit=1`). Die gefahrenen Touren des Sweeps plant `CarrierVehicleReRouter`
mit jsprits Default `REGRET_INSERTION` neu (an `160v2` belegt). Der Sweep trägt den Bias also nicht,
der ~170-Crossover ist nicht neu zu vermessen. Folgen für Lausitz-Läufe: LUPIN §2.34.

⚠️ **Stand 2026-12-15:** Der Regressionstest `JspritConstructionHeuristicTest` lag im
Lausitz-Paket und ist mit dem Split gegangen (`151e46f`). Der Kommentar an
`HAGRIDRouterUtils:169` verweist noch auf ihn; in HAGRID pinnt derzeit kein Test die
Konstruktionsheuristik.

**Offen:** Seed-Fächer auf dem Fix; `FAST_REGRET` steht weiter auf `false` (= jsprit-Default).

### 2.49 Stem % im Java-Dashboard: nur der Hinweg, und Zähler/Nenner auf verschiedenen Basen

`trägt` · entdeckt 2026-08-28 beim Gegenlesen eines Papersatzes. Betrifft die Spalte **Stem %**
der Routing-Efficiency-Tabelle in `DashboardGenerator` — also die Zahl, aus der die
Hannover-Kapazitätsstudie ihre Anfahrtsanteile zitiert.

**Zwei Defekte in einer Kennzahl.**

1. **Nur das erste Leg.** Gezählt wurde `t.legs().getFirst()`, also Depot → erster Stopp. Der
   Rückweg vom letzten Stopp zum Depot fiel raus. Der Spalten-Tooltip nannte die Zahl trotzdem
   „dead mileage" — als Leerfahrtanteil war sie damit zu niedrig, als Anfahrtsanteil korrekt.
2. **Gemischte Distanzbasis.** Der Zähler kam aus den *geplanten* Routen-Links des Carrier-Plans,
   der Nenner (`evtTourKm`) aus den *gefahrenen* Link-Leave-Events, mit der Lücke aus §2.33
   Punkt 5.

**Behoben 2026-08-28** (User-Entscheidung): beide Depot-Legs, Zähler *und* Nenner aus denselben
Event-Visits und denselben Netzwerk-Linklängen, berechnet in `precomputeEventMaps()`, sodass
Provider-Tabelle, TOTAL-Zeile und Fahrzeug-Blob dieselbe Zahl benutzen.

**Einschränkung, bewusst in Kauf genommen.** Bereits gefahrene Runs werden **nicht** neu erzeugt —
alle vorhandenen Dashboards tragen weiter die alte Definition. Alte und neue Boards sind
maschinell unterscheidbar: der `ROUT_EFF`-Blob eines neuen Boards führt zusätzlich `stemInPct` und
`stemOutPct`, ein alter nicht. `extract_sweep.py` weist die Definition je Board aus (`stem_def`)
und bricht bei einer Serie ab, die beide mischt.

**Was unter der alten Definition gemessen ist** (v2/v3/v4, je 38 Caps, Σ stem km / Σ km):

| | c = 30 | c = 400 |
|---|---|---|
| netzwerkweit | **37,3 %** (37,1–37,4) | 24,3 % (24,1–24,6) |
| Provider-Maximum (amazon) | **42,1 %** (42,0–42,2) | 28,1 % (27,9–28,2) |

Die im Paperentwurf zitierten **35,0 % / 40,0 %** sind damit zurückgezogen: sie stammen aus der
Zeile **c = 40** des alten Provider-Exports (dort netzwerkweit 34,96 %, amazon 40,0 %), nicht aus
dem niedrigsten Cap. Wer die Zahl als Anfahrtsanteil zitiert, nimmt die Tabelle oben.

**Gemessen 2026-09-29, ohne neue Simulation.** `HAGRIDAnalysisRunner` baut das Board aus Events,
Carriers und Netz eines fertigen Laufs neu. Die 14 v2-Läufe Cap 160–290 (identische km und
Fahrzeugzahlen alt/neu, Unterschied allein die Definition; netzwerkweit):

| | alt (nur Hinweg, Plan/Event) | neu: Hinweg | neu: Rückweg | neu: gesamt |
|---|---|---|---|---|
| Spanne über 14 Caps | 24,2–25,8 % | 25,3–27,0 % | 21,9–24,1 % | **47,2–51,0 %** |
| Mittel | 24,7 % | 25,8 % | 22,6 % | 48,4 % |

Die gemeinsame Event-Basis hebt den Hinweg um **+1,1 bis +1,3 pp**, der Rückweg bringt fast noch
einmal so viel (46–47 % der Gesamtzahl in jedem Cap). Das Provider-Maximum verdoppelt sich ebenso
(27–31 % → 55–64 %). ⚠️ **Nicht extrapolieren:** gemessen ist nur v2 bei 160–290; c=30 ist unter
der neuen Definition nicht gemessen, die Läufe liegen auf dem Sim. Neue Boards unter
`Desktop\Sim_Results\0726\Run1\Dashboards_newstem`.

### 2.51 Ein Pfad von 252 Zeichen tötet einen fertigen Lauf im Shutdown — und die JVM bleibt stehen

`trägt` · gemessen 2026-09-01 auf dem Sim-PC (Lausitz-Seed-Fächer, Kosten 34 h Maschinenzeit).

**(a) Natives SQLite bricht ab Pfadlänge 252** (MAX_PATH 260 minus 8 Bytes Journal-Name; per
Bisektion: 251 OK, 252 FAIL). `LongPathsEnabled=1` hilft nur Java, nicht nativem Code. Betroffen
war der DRT-Zonen-GeoPackage-Writer der Lausitz-Läufe; die Abbruchprüfung dafür ist mit der
Studie nach LUPIN gegangen. Die erste Fassung des Tests hatte **keine Trennschärfe** (sie scheiterte
bei jeder Länge) und wurde erst mit Positivkontrolle brauchbar.

**In HAGRID geblieben (Stand 2026-12-15):**

| Punkt | Stand |
|---|---|
| Kürzerer Root | `-Dhagrid.output.root` oder `HAGRID_OUTPUT_ROOT` verlegt die MATSim-Ausgabe; die Property schlägt die Umgebungsvariable, leer gilt als nicht gesetzt, relativ wird gegen den Pipeline-Root aufgelöst (`HagridPaths.resolveMatsimOutputBase`, Anleitung `runs/README.md`) |
| Startprüfung | `OutputPathGuard` warnt nur noch: längster projizierter Pfad (ITERS-PNG oder Dashboard) > 259 Zeichen ⇒ WARN, kein Abbruch |

**(b) Die JVM beendet sich nach dem Absturz nicht.** Die Exception tötete `main`, aber ein
Non-Daemon-Heartbeat-Thread loggte weiter, bei eingefrorenem CPU-Zähler. Ein Watcher, der nur
fragt „läuft ein Prozess?“, sieht das nicht. Ersetzt durch **CPU-Akkumulation**: vier
aufeinanderfolgende 5-Minuten-Proben mit exakt unverändertem CPU-Zähler töten den Lauf, dahinter
ein 9-h-Wallclock-Deckel.

---

### 2.73 Repo-Umbau 2026-09-17 ist verhaltensneutral (Belege)

`trägt` · 2026-09-17. Umbau nach Spec `docs/superpowers/specs/2026-09-17-repo-restructure-design.md`:
Modul `parcel-demand-2-matsim-pipeline` → `hagrid/`, Pakete `hagrid.core/hannover/lausitz`, Inputs
`input/{common,hannover,lausitz}`. Keine Zerlegung von Klassen, Output-Wurzeln und Konzeptnamen
unverändert.

| Beleg | Ergebnis |
|---|---|
| P1/P2 (Lausitz-Baseline, Prepare + 2 Iterationen, jsprit 10; Hashes in `%USERPROFILE%\hagrid-restructure-evidence\`) | 94 Dateien: 90 byte-identisch, 1 nur im Zeitstempel-Kommentar von `Properties.store()`, 3 Event-Dateien nur in der Zeilenreihenfolge (als Multimenge identisch) |
| P3 Hannover `basecase`, 1 Iteration | **nicht durchgeführt** (Hannover-Inputs nicht auf dem Dev; seither geparkt) |
| Suite | 657 Tests / 0 Fehler; `ArchitectureRulesTest` mit Mutationsprobe; `tools/check-run-scripts.ps1` 0 Befunde |

⚠️ **„Bitidentisch“ gilt für CSV-, Plan- und Carrier-Ausgaben, nicht für Event-Dateien.** Unter
mehrthreadiger QSim (`qsim.numberOfThreads = 12`, `eventsManager.synchronizeOnSimSteps = true`)
interleaven Events verschiedener Threads innerhalb eines Zeitschritts nichtdeterministisch. Ein
zeilenweiser Event-Vergleich ist kein gültiger Reproduktionstest; Events nur als Multimenge
vergleichen.

Bewusste Verhaltensänderung: `run_stepA_v2dev.bat` und `run_stepB_v2dev_batch.bat`
referenzierten ein nie gebautes `-shaded.jar`; sie starten jetzt das echte Jar.

Nebenbefund: Alte MATSim-XML mit dem Klassennamen `hagrid.utils.demand.Delivery$ParcelType`
verliert das `type`-Attribut beim Einlesen **still** (`ObjectAttributesConverter` scheitert an
`Class.forName` und verwirft das Attribut). Step-A-Ausgaben von **vor** dem Umbau
wiederzuverwenden — was `resume_sweep.ps1` konstruktionsbedingt tut — ist deshalb zu vermeiden
oder ausdrücklich zu messen. `XMLParcelTypeFixer`, der hier als Abhilfe galt, griff nie und ist
seit `ef63047` entfernt.

Läufe von vor dem Umbau tragen Pfade des alten Layouts in `run_meta.json`/Logs.

### 2.75 Repo-Umbau Teil 3 (2026-09-24/25): Modul nach `hagrid/simulation/`, verhaltensneutral

`trägt` · Spec `docs/superpowers/specs/2026-09-21-module-folder-design.md`: Maven-Modul
`hagrid/` → `hagrid/simulation/`. Unverändert: Klassennamen, -pakete, Jar-Name/-Inhalt,
Output-Wurzeln und die Systemproperty `hagrid.pipeline.root`. Belege (Worktree `HAGRID-r3`,
`73a8324`): Suite 660 Tests / 0 / 0, P1-Hashes 5 von 6 byte-identisch (der sechste nur im
Zeitstempel-Kommentar), Smoke `exit 0`, Migration 130 Dateien bytegleich.

Ausroll-Regel je Maschine: `git pull` → `tools/migrate-input-layout.ps1` →
`tools/migrate-module-layout.ps1` (fünf `EQUAL`, `result=OK`) → `mvn -q clean install`. Rückweg
mit `-Reverse`. Nur zwischen Läufen.

### 2.77 Zwei Planungsregime: Lausitz plant die LMD auf Freifluss, Hannover einmal in der Schleife auf Stau

`trägt` · 2026-09-30 · am Code geprüft, an `160v2` belegt. **Betrifft jeden Vergleich von
LMD-Zahlen zwischen den beiden Studien.**

Die Startlösung entsteht in beiden Studien gleich: offline auf Freifluss.
`NetworkBasedTransportCosts` ohne `setTravelTime` rechnet mit `min(vmax, freespeed)` (Fork,
`NetworkBasedTransportCosts.java:325-331`), die gesetzte 1800-s-Zeitscheibe bleibt damit wirkungslos.
Danach trennen sich die Wege:

| | Lausitz (Baseline, 1d; jetzt LUPIN) | Hannover (Sweep) |
|---|---|---|
| Startplan | Preprocessing, `configureAlgorithm` | Step A, `jsprit=1`, `configureAlgorithm` |
| Umplanung im Lauf | keine, nur `KeepSelected` | jeder Carrier **genau einmal**, ab Iteration 25, ≤ 16 je Iteration |
| Reisezeiten der gefahrenen Touren | Freifluss | von MATSim gemessen, 30-min-Scheiben |
| jsprit-Setup der gefahrenen Touren | `configureAlgorithm` (REGRET seit 2026-08-11) | jsprit-Defaults (REGRET, Default-Ruins) + eigene Aktivitätskosten für Verspätung, Warte- und Servicezeit |

Die Hannover-Umplanung sitzt in `CarrierVehicleReRouter` (`STARTOPTIMIZATION = 25`,
`MAXREPLANNINGSIZE = 16`, `:82-85`; der Zweig für eine zweite Umplanung ist auskommentiert) und ist
in diesen Punkten seit 2025-09-18 (`cf1ed4a`) unverändert, gilt also für alle Sweep-Läufe.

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
nicht. Der gleichlautende Vorbehalt im README der EWGT26-Auswertung (`0326_EWGT26/Analysis_v2_v3_v4`)
ist damit hinfällig, dort aber noch nicht geändert.

**Folge 2 — LMD-Zahlen der beiden Studien stammen aus verschiedenen Regimen.** Touren, km und
Tourdauern sind zwischen Lausitz und Hannover nur mit dieser Einschränkung nebeneinander zu stellen:
Freifluss, einmal, HAGRID-Setup gegen Stau-Momentaufnahme, in der Schleife, jsprit-Defaults.

Zu §3.8: Die 1000 Hannover-Iterationen laufen im Thread-Pool von `CarrierVehicleReRouter`
(alle Kerne), nicht im Step-A-`Router`. „Hannover parallelisiert, Lausitz nicht" bleibt richtig.

### 2.78 Was jsprit im Hannover-Sweep optimiert: Fix + Distanz, harte Zeitfenster, U-Turn in v2–v4 nur in der Startlösung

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
`CarrierVehicleReRouter.buildConstraintManager` (`:140`) → `UTurnSoftConstraint`, gleiche Regel wie
Step A (Netz ≠ null und Strafe > 0), Default weiter 1,0. Step A schreibt seinen Wert als
Carrier-Attribut `uTurnPenaltyStepA`; der Sim-Lauf warnt bei Abweichung vom Runner-Schlüssel
`uTurnPenalty`. **Hannover-Läufe ab diesem Stand nicht mit v2–v4 mischen.**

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
7,0 h (`HAGRIDRouterUtils.MAXROUTEDURATION` = 25.200 s, `CarrierVehicleReRouter.MAXROUTEDURATIONHOUR`,
Sweep-Commit `019fd5f`). Realisiert enden 62 % der Touren bei c ≥ 250 zwischen 7,0 und 8,0 h. Eine
Schwelle darüber misst Stau-Überzug, nicht die Bindung. Bei 8,0 h ist der Zeitanteil nicht monoton
(max. 12 % bei c=250, 6 % bei c=400), der Logistik-Fit trägt dort nicht. 100 % nur als `≥ cap`, mit
`>` ist der Kapazitätsanteil null. Paper-Satz „threshold defined at 10 % below the respective
maximum“ stimmt nur für die Kapazität, 7,0 h ist die Planungsgrenze selbst.

### 2.80 Bekannte Befunde aus dem Backlog (2026-11-17 hierher verschoben)

`offen/Limitation` · gesammelt beim Aufräumen des BACKLOG; hier nur die Messwerte, die nirgends
sonst standen. Die Lausitz-Punkte (Rebalancing, ArbZG, DRT-Testnetz, 1d, LMD-Jitter,
Emissionsfaktoren) stehen in LUPIN §2.80.

- **Hannover-Sweep: Tourenzahl im Plan ≠ Tourenzahl auf dem Board.** Der gewählte Plan in
  `output_carriers` hat bei 290v2 679 Touren / 97.557 Pakete, das Board 661 / 97.423; bei 160v2 749
  gegen 738. Ist das systematisch, liegt die Fahrzeug-KPI des Sweeps 1,5–2,6 % zu niedrig.
  Ursache nicht geklärt. Plan-Extrakt: `analysis/capacity-explorer/spike/plans.py` (ungetrackt).
- **Hauptlog-Ort** (2026-11-24, `2af6833`): Das Hauptlog folgt `-Dhagrid.log.dir` bzw.
  `HAGRID_OUTPUT_ROOT` (dann `<root>/logs`); scheitert das Anlegen des Ordners, steht das mit Pfad
  und Ursache auf stderr. **`hagrid-output\logs\run_hagrid.log` wird über Läufe hinweg
  fortgeschrieben**, nicht je Lauf neu angelegt; Zeilen eines Laufs über die Run-Id herausfiltern.
  Die Logs im Laufordner (`logfile.log`, `logfileWarningsErrors.log`) sind davon unberührt.

---

## 3 · Zurückgezogene Befunde

Chronologisch nach Zurückziehung. Format: **was geglaubt wurde → was gemessen wurde → was bleibt.**

### 3.8 „`jspritIter=1000` kostet ~4 h pro Carrier, also ~20 h je Arm"

`zurückgezogen` · 2026-07-30 (User-Einwand aus der Hannover-Empirie)

**Geglaubt** (§2.2, 2026-07-28): 1000 jsprit-Iterationen kosten ~4 h pro Carrier und damit ~20 h
je Lausitz-Arm. Grundlage: eine nach **2 von 7 Carriern in 5,8 h abgebrochene** Messung, linear
hochgerechnet.

**Gemessen** (vollständige Phasenzerlegung, §2.2): Die Carrier sind extrem ungleich (Faktor 11
zwischen dem größten und dem kleinsten). „4 h pro Carrier" war Carrier 1 allein ×10, die 5,8 h
waren Carrier 1+2.

**Auslöser der Prüfung:** Die Hannover-Läufe fahren `jsprit=1000` bei 201 Carriern in ~7 h pro
Lauf (der Sweep-Lauf `160v2` hat 229, §2.77). Zwei Faktoren lösen den Widerspruch auf:
1. **Hannover parallelisiert.** Der `Router` löst Carrier auf Worker-Threads
   (`ForkJoinPool`/`parallelStream`, `Executors.newFixedThreadPool` — `Router.java:418-420,517`),
   die Umplanung läuft im Thread-Pool von `CarrierVehicleReRouter` (§2.77). Der Lausitz-Vorlauf
   löste seine Carrier sequenziell.
2. **Jobs pro Carrier statt Carrier-Anzahl.** Laufzeit ∝ `jobs^1,4` (§2.2) ⇒ Aufteilen ist billig,
   Poolen teuer. Hannover verteilt ~97.500 Pakete auf rund 200 kleine Probleme, Lausitz 2.975 Jobs auf
   7 regionsweite.

**Es bleibt:** §2.2 selbst. Zurückgezogen ist allein die Kostenzahl, und die Abwägung musste gar
nicht über Kosten entschieden werden: 1000 Iterationen kollabieren die km-Streuung nicht (§2.2).
**Lehre:** Extrapolation über ungleich große Einheiten nie linear; eine abgebrochene Messung nie
als Kostenzahl zitieren, ohne den Abbruch mitzuführen.
