"""Build the sparse address-to-shop walking table for a frozen Hannover run."""

import argparse
import gzip
import json
from pathlib import Path
from xml.etree import ElementTree

import geopandas as gpd
import numpy as np
import osmium
from pyproj import Transformer
from scipy.sparse import csr_matrix
from scipy.sparse.csgraph import connected_components, dijkstra
from scipy.spatial import cKDTree


class WalkingWays(osmium.SimpleHandler):
    """Undirected approximation of public foot access on the regional highway extract."""

    def __init__(self, bbox):
        super().__init__()
        self.bbox = bbox
        self.nodes = {}
        self.edges = set()

    def way(self, way):
        tags = way.tags
        highway = tags.get("highway")
        foot = tags.get("foot")
        if not highway or foot in {"no", "private", "use_sidepath"}:
            return
        if foot not in {"yes", "designated", "permissive", "official"}:
            if tags.get("access") in {"no", "private", "customers", "delivery"}:
                return
            if highway not in {
                "residential", "living_street", "service", "unclassified", "tertiary",
                "secondary", "primary", "pedestrian", "footway", "steps", "track", "path",
                "road", "tertiary_link", "secondary_link", "primary_link",
            }:
                return
        xmin, ymin, xmax, ymax = self.bbox
        prev = None
        for node in way.nodes:
            if not node.location.valid():
                prev = None
                continue
            x, y = node.lon, node.lat
            if not (xmin <= x <= xmax and ymin <= y <= ymax):
                prev = None
                continue
            key = node.ref
            self.nodes[key] = (x, y)
            if prev is not None and prev != key:
                self.edges.add((min(key, prev), max(key, prev)))
            prev = key


def largest_component(n, src, dst, connection):
    graph = csr_matrix((np.ones(len(src)), (src, dst)), shape=(n, n))
    _, labels = connected_components(graph, connection=connection)
    return labels == np.bincount(labels).argmax()


def walk_graph(pbf, footprint, radius):
    bounds = footprint.buffer(radius + 500).to_crs(4326).total_bounds
    ways = WalkingWays(bounds)
    ways.apply_file(str(pbf), locations=True)
    index = {k: i for i, k in enumerate(ways.nodes)}
    lon, lat = np.array(list(ways.nodes.values())).T
    xy = np.column_stack(Transformer.from_crs(4326, 25832, always_xy=True).transform(lon, lat))
    src, dst = np.array([(index[u], index[v]) for u, v in ways.edges]).T
    keep = largest_component(len(xy), src, dst, "weak")
    lengths = np.linalg.norm(xy[src] - xy[dst], axis=1)
    graph = csr_matrix((lengths, (src, dst)), shape=(len(xy), len(xy)))
    return xy[keep], graph[keep][:, keep]


def walking_table(graph, xy, homes, shops, radius, max_snap):
    tree = cKDTree(xy)
    ids = list(homes)
    h_dist, h_idx = tree.query(list(homes.values()))
    s_dist, s_idx = tree.query(shops)
    for snap, idx in zip(s_dist, s_idx):
        if snap > max_snap:
            yield {}
            continue
        length = dijkstra(graph, directed=False, indices=idx, limit=radius)
        distance = np.ceil(length[h_idx] + h_dist + snap)
        yield {ids[i]: int(distance[i]) for i in np.flatnonzero(
            (distance <= radius) & (h_dist <= max_snap)
        )}


def vehicle_links(path, mode, shops, max_snap):
    nodes = {}
    links = []
    with gzip.open(path, "rb") as stream:
        for _, tag in ElementTree.iterparse(stream):
            name = tag.tag.split("}")[-1]
            if name == "node":
                nodes[tag.get("id")] = (float(tag.get("x")), float(tag.get("y")))
            if name == "link" and mode in tag.get("modes", "").split(","):
                links.append((tag.get("id"), tag.get("from"), tag.get("to")))
            tag.clear()
    idx = {key: i for i, key in enumerate(nodes)}
    xy = np.array(list(nodes.values()))
    src, dst = np.array([(idx[u], idx[v]) for _, u, v in links]).T
    keep = largest_component(len(nodes), src, dst, "strong")
    active = np.flatnonzero(keep[src] & keep[dst])
    # MATSim completes a service on its incoming link. Snap to the downstream node.
    by_node = {}
    for i in active:
        node = dst[i]
        by_node[node] = min(by_node.get(node, links[i][0]), links[i][0])
    tree = cKDTree(xy[list(by_node)])
    distance, index = tree.query(shops)
    names = list(by_node.values())
    return [names[i] if d <= max_snap else None for d, i in zip(distance, index)]


def shop_settings(scenario):
    """Use the preparation settings from the same file as the tour profiles."""
    if not scenario or not isinstance(scenario.get("shopPreparation"), dict):
        raise ValueError("Provide shopPreparation in --scenario or a separate --template")
    return scenario["shopPreparation"]


def contracts(template):
    result = {}
    for provider, policy in template["providerRules"].items():
        unknown = set(policy) - {"acceptedNetworks", "overrides"}
        overrides = policy.get("overrides", {})
        unknown.update(set(overrides) - set(template["defaults"]) - {"absenceProbability"})
        if unknown:
            raise ValueError(f"{provider}: unknown rules {sorted(unknown)}")
        networks = policy["acceptedNetworks"]
        if not isinstance(networks, list) or not all(isinstance(n, str) and n for n in networks):
            raise ValueError(f"{provider}: invalid acceptedNetworks")
        result[provider] = dict(template["defaults"], shops=[], **overrides)
    return result


def study_area(boundaries, selected):
    """Use exactly the footprint of the frozen plan, including shops across town borders."""
    names = boundaries.NAME_3.str.upper()
    if selected == "HANNOVER":
        footprint = boundaries.loc[names == "HANNOVER", "geometry"]
        if len(footprint) == 1:
            return "hannover_city", footprint
    elif (len(boundaries) > 1 and "HANNOVER" in set(names)
          and sorted(selected.split(",")) == sorted(names)):
        return "hannover_region", gpd.GeoSeries(
            [boundaries.geometry.union_all()], crs=boundaries.crs
        )
    raise ValueError(f"Plan area does not match Hannover city or the full region: {selected}")


def city_scenario(scenario, recovery, date, area="hannover_city"):
    """Activate the shop variant for the same study area and date as the input plan."""
    run = scenario["run"]
    aliases = {"stadt_hannover": "hannover_city", "region_hannover": "hannover_region"}
    area = aliases.get(area, area)
    if aliases.get(run["area"], run["area"]) != area or run["date"] != date:
        raise ValueError(f"Use {area} and the same demand date as the input plan")
    variants = scenario["variants"]
    variant = "parcel_shop" if "parcel_shop" in variants else "paketshop"
    if variant not in variants:
        raise ValueError("The scenario must define the parcel_shop variant")
    rules = variants[variant]["activeDestinationRules"]
    if len(rules) != 1 or scenario["destinationRules"].get(rules[0], {}).get("action") != "shop":
        raise ValueError(f"{variant} must activate exactly one shop rule")
    compiled = dict(scenario, run=dict(run, activeVariants=[variant]),
                    destinationRules={**scenario["destinationRules"], rules[0]: recovery})
    compiled.pop("shopPreparation", None)
    return compiled


def build(plan, points, boundary, highways, template, *, scenario=None):
    area = gpd.read_file(boundary).to_crs(25832)
    selected = json.loads((plan / "scenario.json").read_text("utf-8"))["area"]
    scope, footprint = study_area(area, selected)
    places = gpd.read_parquet(points).to_crs(25832)
    places = places[(places.kind == "shop") & ~places.synthetic
                    & places.intersects(footprint.item())].sort_values("point_id")
    if places.point_id.duplicated().any() or places.empty:
        raise ValueError("Missing or duplicate shop IDs")
    policies = template["providerRules"]
    rules = contracts(template)
    radius = max(rule["maxShopDistanceM"] for rule in rules.values())
    homes = {}
    manifest = json.loads((plan / "summary/microhub-allocation.json").read_text("utf-8"))
    for parcel in manifest["parcels"]:
        if parcel["home"] and parcel["segment"] == "B2C":
            xy = (parcel["x"], parcel["y"])
            if homes.setdefault(parcel["originalStop"], xy) != xy:
                raise ValueError("Conflicting home coordinates for " + parcel["originalStop"])
    shops = np.column_stack((places.geometry.x, places.geometry.y))
    links = {}
    for mode, pattern in [("car", "*network_filtered.xml.gz"),
                          ("cargobike", "*cargobike_network.xml.gz")]:
        path, = (plan / "network").glob(pattern)
        links[mode] = vehicle_links(path, mode, shops, template["maxVehicleSnapM"][mode])
    xy, graph = walk_graph(highways, footprint, radius)
    tables = walking_table(graph, xy, homes, shops, radius, template["maxWalkSnapM"])
    result = dict(template["recovery"], shops={}, providerRules=rules)
    for i, (place, table) in enumerate(zip(places.itertuples(), tables, strict=True)):
        access = {mode: ids[i] for mode, ids in links.items() if ids[i] is not None}
        if not access or not table:
            print("No vehicle or pedestrian access:", place.point_id)
            continue
        shop = dict(template["shop"], links=access, walkingMetres=table)
        shop.update(template.get("shopOverrides", {}).get(place.point_id, {}))
        result["shops"][place.point_id] = shop
        for provider, policy in policies.items():
            if set(policy["acceptedNetworks"]).intersection(place.carriers.lower().split("|")):
                result["providerRules"][provider]["shops"].append(place.point_id)
    missing = set(template.get("shopOverrides", {})) - result["shops"].keys()
    if missing:
        raise ValueError(f"Overrides for unavailable shops: {sorted(missing)}")
    print(f"{len(homes)} homes, {len(xy)} pedestrian nodes, "
          f"{len(result['shops'])}/{len(shops)} shops, "
          f"{sum(len(s['walkingMetres']) for s in result['shops'].values())} walking distances")
    for provider, rule in result["providerRules"].items():
        print(provider, len(rule["shops"]))
    if scenario is not None:
        result = city_scenario(scenario, result, manifest["date"], scope)
    return result, manifest["date"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("plan", "points", "boundary", "highways", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--template", type=Path, help="Override the scenario shopPreparation settings")
    parser.add_argument("--scenario", type=Path, help="Activate parcel_shop in a matching scenario")
    args = parser.parse_args()
    if args.output.exists():
        parser.error("Choose a new output file to preserve the original scenario")
    scenario = json.loads(args.scenario.read_text("utf-8")) if args.scenario else None
    try:
        settings = json.loads(args.template.read_text("utf-8")) if args.template else shop_settings(scenario)
    except ValueError as exc:
        parser.error(str(exc))
    result, _ = build(args.plan, args.points, args.boundary, args.highways, settings,
                      scenario=scenario)
    args.output.write_text(json.dumps(result, sort_keys=True), encoding="utf-8")
