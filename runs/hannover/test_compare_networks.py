"""Regression checks for strict comparisons of the same Hannover workload."""

from collections import Counter

import pytest

import compare_networks as comparison


def one_plan(tmp_path, *, score=5.0, arrival=10, middle="road", sid="a"):
    folder = tmp_path / "carriers"
    folder.mkdir(exist_ok=True)
    file = folder / f"{tmp_path.name}_delivery_carriers_routed.xml"
    file.write_text(f"""<carriers><carrier id="c">
      <attributes><attribute name="hubId">hub</attribute></attributes>
      <vehicle id="v" depotLinkId="depot" earliestStart="00:00:00" latestEnd="02:00:00"/>
      <services><service id="a" to="stop" capacityDemand="1" latestEnd="01:00:00"/></services>
      <plans><plan selected="true">
      <attributes><attribute name="jspritScore">{score}</attribute></attributes>
      <tour vehicleId="v">
        <act type="start" end_time="00:00:00"/>
        <leg expected_dep_time="00:00:00" expected_transp_time="00:00:{arrival}">
          <route>{middle}</route></leg>
        <act type="service" serviceId="{sid}"/>
        <leg expected_dep_time="00:01:00" expected_transp_time="00:00:10"/>
        <act type="end"/>
      </tour></plan></plans></carrier></carriers>""", encoding="utf-8")
    links = {"depot": ("A", "B", 50), "road": ("B", "C", 100),
             "other": ("B", "C", 100), "stop": ("C", "A", 50)}
    return comparison.audit(tmp_path, "delivery", links, Counter())


@pytest.mark.parametrize("change", [{"middle": "other"}, {"arrival": 11}, {"score": 5.01}])
def test_changed_plan_fails_even_with_equal_tour_counts(tmp_path, monkeypatch, change):
    original = one_plan(tmp_path)
    trial = one_plan(tmp_path, **change)
    assert original[0]["tours"] == trial[0]["tours"] == 1
    reports = {"base": {"delivery": original}, "trial": {"delivery": trial}}
    monkeypatch.setattr(comparison, "audit_region", reports.get)
    assert comparison.equivalent(comparison.compare("base", "base"))
    result = comparison.compare("base", "trial")
    assert result["delivery"]["different_carrier_plans"] == ["c"]
    assert not comparison.equivalent(result)


def test_missing_carrier_fails(tmp_path, monkeypatch):
    original = one_plan(tmp_path)
    reports = {"base": {"delivery": original}, "trial": {"delivery": (Counter(), {}, {})}}
    monkeypatch.setattr(comparison, "audit_region", reports.get)
    with pytest.raises(ValueError, match="carriers differ"):
        comparison.compare("base", "trial")


def test_unknown_service_identifies_carrier_and_job(tmp_path):
    with pytest.raises(ValueError, match="c: unknown service extra"):
        one_plan(tmp_path, sid="extra")
