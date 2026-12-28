"""Checks for the offline Hannover shop catalogue."""

import json
from pathlib import Path

import numpy as np
import pytest
from scipy.sparse import csr_matrix

pytest.importorskip("osmium")
import prepare_shops as shops


def test_access_uses_walkable_edges_and_includes_both_connectors():
    xy = np.array([[0, 0], [100, 0], [0, 10], [0, 20]])
    # Nodes 0 and 2 are close but the route must pass through node 1.
    graph = csr_matrix(([100, 105], ([0, 1], [1, 2])), shape=(4, 4))
    homes = {"near": (101, 0), "far": (0, 11), "no_path": (0, 20), "bad_snap": (120, 0)}
    table, = shops.walking_table(graph, xy, homes, [(0, -2)], 103, 10)
    assert table == {"near": 103}


def test_city_scenario_keeps_chain_and_replaces_demo_rule():
    scenario = json.loads(Path(__file__).with_name("logistics-concepts.json").read_text("utf-8"))
    scenario["run"]["area"] = "hannover_city"
    config = shops.city_scenario(scenario, {"action": "shop"}, "2025-05-13")
    assert config["run"]["activeVariants"] == ["parcel_shop"]
    assert config["variants"]["parcel_shop"]["activeChains"] == ["linden40"]
    assert config["destinationRules"]["shop"] == {"action": "shop"}
    with pytest.raises(ValueError):
        shops.city_scenario(scenario, {}, "2025-05-14")


def test_scenario_supplies_shop_settings_and_preserves_time_profiles():
    scenario = json.loads(Path(__file__).with_name("logistics-concepts.json").read_text("utf-8"))
    settings = shops.shop_settings(scenario)
    assert shops.contracts(settings)["dhl"]["reserveSeconds"] == 600
    settings["providerRules"]["dhl"]["overrides"] = {"reserveSeconds": 180}
    assert shops.contracts(settings)["dhl"]["reserveSeconds"] == 180
    compiled = shops.city_scenario(scenario, {"action": "shop"}, "2025-05-13", "hannover_region")
    assert compiled["overtimeProfiles"] == scenario["overtimeProfiles"]
    assert compiled["defaultOvertimeProfile"] == "standard"
    assert "shopPreparation" not in compiled
    assert "shopPreparation" in scenario
    with pytest.raises(ValueError, match="shopPreparation"):
        shops.shop_settings({})


def test_previous_shop_config_keeps_its_variant_and_rule_names():
    scenario = {
        "run": {"area": "stadt_hannover", "date": "2025-05-13"},
        "variants": {"paketshop": {"activeDestinationRules": ["sammeln"]}},
        "destinationRules": {"sammeln": {"action": "shop", "shops": {}}},
    }
    result = shops.city_scenario(scenario, {"action": "shop"}, "2025-05-13")
    assert result["run"]["activeVariants"] == ["paketshop"]
    assert result["destinationRules"] == {"sammeln": {"action": "shop"}}
    scenario["destinationRules"]["sammeln"]["action"] = "retry"
    with pytest.raises(ValueError, match="shop rule"):
        shops.city_scenario(scenario, {}, "2025-05-13")


def test_reject_misspelled_provider_rule():
    config = json.loads(Path(__file__).with_name("parcel-shops.json").read_text("utf-8"))
    config["providerRules"]["dhl"]["overrides"] = {"allowFallBack": False}
    with pytest.raises(ValueError, match="allowFallBack"):
        shops.contracts(config)


def test_region_selects_all_municipalities_and_checks_scenario_scope():
    import geopandas as gpd
    from shapely.geometry import Point, box

    borders = gpd.GeoDataFrame(
        {"NAME_3": ["Hannover", "Uetze", "Lehrte"]},
        geometry=[box(0, 0, 1, 1), box(2, 0, 3, 1), box(1, 0, 2, 1)],
        crs=25832,
    )
    city, city_shape = shops.study_area(borders, "HANNOVER")
    region, region_shape = shops.study_area(borders, "HANNOVER,LEHRTE,UETZE")
    assert city == "hannover_city" and region == "hannover_region"
    assert not city_shape.item().covers(Point(2.5, 0.5))
    assert region_shape.item().covers(Point(2.5, 0.5))
    assert not region_shape.item().covers(Point(3.1, 0.5))
    with pytest.raises(ValueError, match="area"):
        shops.study_area(borders, "HANNOVER,LEHRTE")
    scenario = json.loads(Path(__file__).with_name("logistics-concepts.json").read_text("utf-8"))
    with pytest.raises(ValueError, match="hannover_city"):
        shops.city_scenario(scenario, {}, "2025-05-13")
    compiled = shops.city_scenario(scenario, {"action": "shop"}, "2025-05-13", region)
    assert compiled["run"]["area"] == region
    assert compiled["run"]["activeVariants"] == ["parcel_shop"]
