# Lausitz Input Data — Staging Guide

This document records the source paths and staging commands for the raw Lausitz/Hoyerswerda input
files consumed by the `hagrid` HAGRID scenarios. The staged files are
**git-ignored** (covered by the `hagrid/simulation/input/**` rule in
`.gitignore`) and must be reproduced locally by running the copy commands below.
The one exception is `vehicles/lmd-vehicle-types.xml`, which is tracked.

## Staged Files

| Destination (under `hagrid/simulation/input/lausitz/`) | Source |
|---|---|
| `demand/hagrid_parcel_demand_2025-05-13_(Tuesday).shp` (+ `.dbf/.shx/.prj/.cpg`) | `~/Documents/GitHub/PANDA/output/lausitz/` (PANDA export) |
| `hubs/lmd-depots.csv` | Authored: 7 depots, one per LSP (EPSG:25832, columns `provider;x;y;site`; the sites are listed in `hubs/lmd-depots-addresses.csv`). The `site` column is required by 1c/1d (`openDepots`). Not in any upstream repo: copy from an existing machine |
| `vehicles/lmd-vehicle-types.xml` | **Tracked in git.** Vans `ct_cep_size_m`/`_l` from `sim-input/carrier/BASECASE_13052025_carrier_files/BASECASE_13052025_vehicle_types.xml` plus an interpolated `ct_cep_size_s` (see the comment in the file) |
| `network/lausitz-network.xml.gz` | `~/Documents/GitHub/PANDA/DatenPaketmengen/Lausitz/network/lausitz-v2024.2-network-with-pt.xml.gz` |
| `population/lausitz-100pct.plans.xml.gz` | `~/Downloads/lausitz-v2024.2-100pct.plans-initial.xml.gz` |
| `drt/drt-service-area.shp` (+ `.dbf/.shx/.prj/.cpg`) | HAGRID-own: Hoyerswerda **without** the Ruhland corridor (METHODS-LOG §4.6), SHA-256 of the `.shp` starts `996763d6bdf5dc29`. It matches none of the files in `matsim-lausitz/input/drt-area/`: copy from an existing machine |
| `drt/drt-service-area-with-ruhland.shp` (+ `.dbf/.shx/.prj/.cpg`) | `~/Documents/GitHub/matsim-lausitz/input/drt-area/hoyerswerda-ruhland_Bhf-utm32N.*` (SHA-256 starts `85ef198c160b0ddd`); not used by any run |
| `config/lausitz-v2024.2-100pct.config.xml` | `~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-100pct.config.xml` |
| `config/vvo_tarifzone20/` (`.shp/.shx/.dbf/.prj`) | `~/Documents/GitHub/matsim-lausitz/input/v2024.2/vvo_tarifzone20/` (fare-zone shapefile, read relative to the config folder; the start-up input check does not test for it) |
| `transit/lausitz-transitSchedule.xml.gz` | `~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-transitSchedule.xml.gz` |
| `transit/lausitz-transitVehicles.xml.gz` | `~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-transitVehicles.xml.gz` |
| `vehicles/lausitz-vehicle-types.xml` | `~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-vehicle-types.xml` |

## Copy Commands (Git Bash)

```bash
HI="hagrid/simulation/input/lausitz"
mkdir -p "$HI"/{network,population,drt,config,demand,hubs,vehicles}
# PANDA parcel demand (LMD baseline)
cp ~/Documents/GitHub/PANDA/output/lausitz/hagrid_parcel_demand_2025-05-13_\(Tuesday\).{shp,dbf,shx,prj,cpg} "$HI/demand/"
# hubs/lmd-depots.csv (+ lmd-depots-addresses.csv): git-ignored and HAGRID-own, copy from an existing machine
# vehicles/lmd-vehicle-types.xml: tracked, nothing to stage
cp ~/Documents/GitHub/PANDA/DatenPaketmengen/Lausitz/network/lausitz-v2024.2-network-with-pt.xml.gz "$HI/network/lausitz-network.xml.gz"
cp ~/Downloads/lausitz-v2024.2-100pct.plans-initial.xml.gz "$HI/population/lausitz-100pct.plans.xml.gz"
# drt/drt-service-area.*: HAGRID-own (no Ruhland corridor), copy from an existing machine.
# Do NOT stage hoyerswerda-ruhland_Bhf-utm32N.* under that name: it is the larger area and gives runs
# that are comparable with none of the existing ones. It belongs under drt-service-area-with-ruhland.*:
for e in shp dbf shx prj cpg; do cp ~/Documents/GitHub/matsim-lausitz/input/drt-area/hoyerswerda-ruhland_Bhf-utm32N.$e "$HI/drt/drt-service-area-with-ruhland.$e"; done
cp ~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-100pct.config.xml "$HI/config/lausitz-v2024.2-100pct.config.xml"
cp -r ~/Documents/GitHub/matsim-lausitz/input/v2024.2/vvo_tarifzone20 "$HI/config/"
mkdir -p "$HI"/{transit,vehicles}
cp ~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-transitSchedule.xml.gz "$HI/transit/lausitz-transitSchedule.xml.gz"
cp ~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-transitVehicles.xml.gz "$HI/transit/lausitz-transitVehicles.xml.gz"
cp ~/Documents/GitHub/matsim-lausitz/input/v2024.2/lausitz-v2024.2-vehicle-types.xml "$HI/vehicles/lausitz-vehicle-types.xml"
```

## Notes

- The `lausitzBaseConfig()` getter in `LausitzPaths.java` (`hagrid.lausitz`) resolves
  `hagrid/simulation/input/lausitz/config/lausitz-v2024.2-100pct.config.xml` under the study-area-scoped
  `inputBase`.
- The staged files must never be committed to the repository.
- The `.gitignore` rule `hagrid/simulation/input/**` covers all contents of
  this directory (with exceptions only for subdirectory structure, `.gitkeep` files and
  `README.md`). `lausitz/vehicles/lmd-vehicle-types.xml` is tracked although the rule matches it.
