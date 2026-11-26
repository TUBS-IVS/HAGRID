# Background traffic extractor (Lausitz v2, Teilplan C, Task C2)

`extract_background.py` streams the events of the published VSP Lausitz run
(`lausitz-v2024.2-100pct-base-case`, 100 %) once. It writes the traffic our run does not simulate
itself as hourly residual link capacity, plus two travel-time tables. The VSP data stays local and
gitignored (`C:\vspbg\`, origin and SHA-256 in `SOURCES.md` there). Nothing from it is committed.

## Usage

```
python -u extract_background.py --events <events.xml.gz> --vehicles <allVehicles.xml.gz> [<transitVehicles.xml.gz> ...]
    --network <network.xml.gz> --residents <population.xml.gz>
    --simulated-transit <our transitSchedule.xml.gz> <our transitVehicles.xml.gz>
    --area <drt-service-area.shp> --out <dir> [--mode run|validation]
    [--floor 0.10] [--slice 1800] [--min-obs 10] [--min-obs-slot 3] [--max-unknown-share 0.01]
```

- `--mode run` (default): change events for **our** network. Transit vehicles of the departures kept
  in our filtered schedule are excluded from the background (our run simulates them). Departures
  are matched by line/route/departure id from `TransitDriverStarts`.
- `--mode validation` (Task C4): every transit vehicle is excluded, because the validation run
  simulates the full native schedule. `--simulated-transit` is not needed. Use the VSP
  `output_network` as `--network` and a separate `--out`.
- `--residents`: the clipped population our run simulates (person ids = residents). The clip happens
  in `PrepareLausitzDrtInputs`, so take the prepared `*_drt_population.xml.gz` of a run.
- Exit codes: 0 ok, 2 input error (also: vehicles missing from `--vehicles` carry more than 0.1 %
  of the background PCU; their PCU falls back to the type named like their network mode, else 1.0),
  3 = links missing from `--network` carry more than `--max-unknown-share` of the background flow.
  On exit 2 for unknown vehicle types and on exit 3 only `manifest.json` is written.
- Provenance: `manifest.json` records `tool_sha256` (this file) and `git_head` (HEAD of the repository
  that holds the tool, `unknown` for a copied snapshot). Run the tool from the repository.
- The real extraction takes tens of minutes. Run it in the background with a log file.

## Partition

| flow | class | in background? |
|---|---|---|
| vehicle driven by a resident (driver from `vehicle enters traffic`, dropped at `vehicle leaves traffic` / `vehicle aborts`) | `res` | no (our run simulates it) |
| transit vehicle of a departure our run simulates | `pt_sim` | no |
| transit vehicle of any other departure | `pt_bg` | yes |
| every other vehicle (non-residents, trucks, long-distance freight) | `bg` | yes |
| bikes (vehicle type or `networkMode` = bike) | - | ignored everywhere |

`PersonEntersVehicle` is not used, because it also fires for passengers. A vehicle driven first by
a resident and then by a non-resident is classified per trip.

## Conventions

- **Capacity use = outflow**: counted at `left link`, in the hour of leaving, with the
  `passengerCarEquivalents` of the vehicle type (vehicle -> type from `--vehicles`). A vehicle that
  enters traffic on a link and leaves it counts there. A vehicle that ends its trip on a link
  (`vehicle leaves traffic`) emits no `left link` there and does not count.
- Only links whose `modes` contain `car` get change events. Flow on other known links (rail) is only
  reported in the manifest.
- **Travel time**: complete `entered link` -> `left link` pairs on the same link only, binned at the
  entry time. A traversal across an hour boundary belongs to the entry hour. Residents and background
  vehicles count. Transit vehicles (stop dwell on the link) and bikes do not. In the VSP run
  transit runs only on `pt_` links, so this exclusion has no effect on this data.
- **Day boundary**: hours are not wrapped at 24:00. Our run uses the native config with qsim
  `endTime` 36:00:00, so background after 24:00 belongs to the same simulated day. The change-event
  series runs to one hour after the last background hour (e.g. 25:00 reduced, 26:00 back to
  `cap/3600`), and slots after 24:00 count for `daily_max_tt.csv` like any other slot.
- **Service area** = car links whose from-node and to-node both lie inside the union of all
  shapefile features (3,058 links on the Lausitz network, the same set as the 17.11. pre-check).
  The `.prj` must be ETRS89 / UTM 32N (EPSG:25832). The tool also checks that the network bbox
  contains the area bbox.

## Outputs (`BG_VERSION = "bg-1"`)

Every CSV starts with the line `# BG_VERSION=bg-1`. Readers skip lines that start with `#`; the
header row follows. The XML carries the version as a comment. The tool writes the NCE gzip with
mtime 0 and no file name in the header, so a rerun on the same inputs is byte-identical (C3 records
the file's SHA-256).

| file | content |
|---|---|
| `background_nce.xml.gz` | MATSim `networkChangeEvents`, one event per link and change: `<flowCapacity type="absolute" value="v"/>` (= `ChangeType.ABSOLUTE_IN_SI_UNITS`, veh/s). `v = max(floor * cap, cap - pcu_bg) / 3600`, `cap` in veh/h = `capacity * 3600 / capperiod`. The full hourly series runs from hour 0 to one hour after the last background hour of the link. Hours without background have the original capacity. An event stands at every hour whose value differs from the previous hour (hour 0 compares with the original capacity), so equal consecutive hours are merged and the return to `cap/3600` is the event of the first hour without background. The series runs past 24:00 when the VSP events do. Events are sorted by time, then link. Links with capacity <= 0 are skipped and listed in the manifest. |
| `background_flow_hourly.csv` | `link;hour;pcu_nonresident;pcu_resident;cap_vph;residual_vph;clamped`: one row per car link and hour with any background or resident outflow. `clamped = 1` where the floor applies. Simulated transit is in neither column. |
| `jsprit_link_tt.csv` | `link;mean_tt_s;n`: service-area links, traversal-weighted mean travel time of traversals entering in 07:30-21:00 (`DeliveryDay`, half-open). Links with `n < --min-obs` are left out, so jsprit uses free flow there. |
| `daily_max_tt.csv` | `link;max_slot_tt_s;slot_start_s;n_slot`: service-area links, the largest slot mean (`--slice` s) over the whole day. Only slots with `n >= --min-obs-slot` count. On a tie, the earliest slot wins. This is independent of the delivery window and of `--min-obs`. |
| `pt_partition.csv` | `vehicle;line;route;departure;class;pcu_car_links`: every transit departure seen in the events, with class `simulated` or `background` and its outflow PCU on car links. |
| `manifest.json` | parameters, SHA-256 of every input (the events hash is computed while streaming), counters, link-hours at the floor (with the top 50), unknown-link share, transit partition counts, area traversal statistics (veh-km and tt/free-flow ratio by class and entry hour; free flow = `floor(L/v) + 1`), output hashes. |

Reconciliation counters (bikes excluded): `n_entered = n_paired + n_entered_unclosed` and
`n_left = n_paired + n_left_unopened`. `n_unpaired = n_left_unopened + n_entered_unclosed`
covers trip starts, trip ends, aborts and entries still open at the end of the file.

## Tests

```
python -m pytest tools/lausitz/background/tests -q -p no:cacheprovider
```

The tests build a mini network, vehicles, population, schedule, a two-feature shapefile and a mini
events file in a temporary directory. They cover the partition, the transit split per mode,
bikes, the floor, NCE merging, the travel-time tables, unknown links, the event conventions, the
window boundaries and the manifest hashes.

# Validation of the approximation (Task C4)

`ResidualCapacityValidation` (Java, `hagrid.lausitz.background`) runs one mobsim on the VSP output
network: the frozen selected VSP plans of our residents, the full native transit schedule, every
parameter of the native `qsim` module, and the residual capacities of the `--mode validation`
output as time-variant flow capacities. It differs from the VSP run only in that the non-residents
are residual capacity instead of vehicles. `compare_validation.py` compares it with the VSP events.

```
java ... hagrid.lausitz.background.ResidualCapacityValidation <vsp_network> <vsp_config> <vsp_allVehicles>
    <bg-validation dir> <vsp_output_plans> <residents> <out> [--transitSchedule=<f>] [--transitVehicles=<f>]
python -u compare_validation.py aggregate --events <VSP events> --bg-dir <bg-validation dir> --out <vsp-agg>
python -u compare_validation.py aggregate --events <out>/output_events.xml.gz --bg-dir <...> --out <replay-agg>
python -u compare_validation.py compare --vsp <vsp-agg> --replay <out> --bg-dir <...> --out <cmp>
    --crosscheck <replay-agg>
```

- Without the two options, the schedule and transit vehicles are the siblings
  `<runId>.output_transitSchedule.xml.gz` / `<runId>.output_transitVehicles.xml.gz` of the config.
  The classpath is longer than the Windows command line: pass it in a java `@argfile`.
- A route that is not valid on the network (unknown link, gap, mode not allowed, vehicle missing)
  or a resident missing from the plans aborts with exit code 2 (`invalid_routes.csv`).
- Both sides use the extractor's conventions: driver from `vehicle enters traffic`, complete
  `entered link -> left link` pairs, binned at the entry hour, bikes left out by the extractor's
  predicate (networkMode of the event or of the vehicle type is `bike`). An entry still open
  at a `vehicle aborts` or at the end of the events is a censored traversal and counts.
  `--crosscheck` checks the Java table against the Python aggregate of the replay events; the VSP
  aggregate is checked against the C2 manifest's resident area statistics.
- `compare` first checks the replay's provenance: the background manifest and change-event file
  named in its `summary.json` must be the ones in `--bg-dir`, and its residents and network those of
  the `--bg-dir` manifest; otherwise exit code 2 before anything else.
- Checks (Task C4 brief): area-wide (3,058 links), hours 06-20, traversal-weighted mean of
  travel time / free flow, |replay - VSP| <= 0.01; bottlenecks `-25971409`, `-128990803`,
  `-180243114`, mean travel time over the peak within +-25 %, where the peak ("Spitze 15-17 h" of
  the spec) is the entry hours 15, 16 and 17 pooled; traversals per hour within +-2 %;
  completed trips >= 99.5 % of VSP; every value finite. Exit code 0 pass, 1 a check fails, 2 input
  error. Nothing is tuned to pass (spec 4.10).
- Missing traversals cannot improve the fit: a link with fewer replay than VSP traversals over the
  whole day (traversals that never happened, e.g. an aborted vehicle) gets that deficit imputed,
  spread over the hours in proportion to its VSP traversals, at both ends of the link's own range
  (free flow up to its largest link-hour mean of the day on either side); the worse deviation is
  checked. A traversal that only moves to another hour is no deficit; the +-2 % count check covers it.
- Outputs of `compare`: `comparison.json`, `hourly.csv`, `bottlenecks.csv` and `link_hour_cmp.csv`
  (`link;hour;n_vsp;n_replay;mean_tt_vsp;mean_tt_replay;freeflow`, every area and bottleneck link-hour).

# External demand count (Task C7)

`count_external_demand.py` (read-only analysis, spec 4.10) counts the non-resident persons of the
VSP run that would join the model if the clip rule were "has a real activity in the service area"
instead of "first activity (home anchor) in the service area". It streams the selected plans and
classifies trips as in / out / within / other per main mode. Needs geopandas and shapely.

Result of 2026-11-20 (VSP 100 % output plans, our 41,874 residents): **+16,397 persons** would join
(18,494 trips in, 17,097 out, 15,321 within the area). User decision A: the clip stays unchanged.
