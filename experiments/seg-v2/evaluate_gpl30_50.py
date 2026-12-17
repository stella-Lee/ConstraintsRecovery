"""Reproduce GPL30-50 review-space counts from the analyzer CSVs."""
import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "output/GPL30-50"
EXPERIMENT = Path(__file__).resolve().parent
SETTINGS = ("B0", "B1", "R", "R_union_X")
MODES = {"BLOCK_BASED": OUTPUT, "SEG_V1": OUTPUT / "seg", "SEG_V2": OUTPUT / "seg-v2"}


def read(path):
    with path.open(encoding="utf-8-sig", newline="") as file:
        return list(csv.DictReader(file))


def write(path, header, rows):
    with path.open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, header)
        writer.writeheader()
        writer.writerows(rows)


def products(signature):
    return {name.strip() for name in signature.split("|") if name.strip()}


def unit_id(block, asset):
    return f"{asset}:COMMON" if block in ("", "COMMON") else block


def block_evidence():
    entities = {row["entity_id"]: row for row in read(OUTPUT / "entities.csv")}
    strict = {row["evidence_id"] for row in read(OUTPUT / "requires_candidate_evidence.csv")}
    reasons = {row["evidence_id"]: row["reason"] for row in read(OUTPUT / "requires_exclusions.csv")}
    # The v1 export carries each direct edge's original occurrence block.
    source_occurrences = {row["edge_id"]: row["source_block"]
                          for row in read(OUTPUT / "seg/seg_direct_evidence.csv")}
    for edge in read(OUTPUT / "dependency-edges.csv"):
        if edge["relation_type"] not in {"FIELD_REFERENCE", "METHOD_CALL", "CONSTRUCTOR_CALL"}:
            continue
        target = entities[edge["target_entity_id"]]
        yield {
            "edge_id": edge["edge_id"],
            "source_group": unit_id(source_occurrences[edge["edge_id"]], edge["source_file"]),
            "target_group": unit_id(target["block_id"], target["file"]),
            "source_group_signature": edge["source_signature"],
            "target_group_signature": edge["target_signature"],
            "status": "ELIGIBLE_REQUIRES_EVIDENCE" if edge["edge_id"] in strict else reasons[edge["edge_id"]],
            "observed_products": edge["observed_products"],
        }


def unit_metrics(mode, directory, direct):
    if mode == "BLOCK_BASED":
        signature_by_unit = {row["block_id"]: row["signature"] for row in read(OUTPUT / "blocks.csv")}
        counts = Counter()
        for row in read(OUTPUT / "entities.csv"):
            unit = unit_id(row["block_id"], row["file"])
            signature_by_unit.setdefault(unit, row["signature"])
            counts[unit] += 1
        for row in direct:
            signature_by_unit.setdefault(row["source_group"], row["source_group_signature"])
            signature_by_unit.setdefault(row["target_group"], row["target_group_signature"])
        return len(signature_by_unit), sum(n > 1 for n in counts.values()), 0, sum(
            len(products(signature)) == 1 for signature in signature_by_unit.values())
    units = read(directory / "seg_units.csv")
    multi = {row["group_id"] for row in units if int(row["member_count"]) > 1}
    anonymous = sum(row["group_id"] in multi and "<anonymous@" in row.get("original_qualified_name", row.get("qualified_name", ""))
                    for row in read(directory / "seg_members.csv"))
    signature_column = "product_signature" if mode == "SEG_V2" else "signature"
    return len(units), len(multi), anonymous, sum(len(products(row[signature_column])) == 1 for row in units)


def evaluate(mode, directory, seconds):
    direct = list(block_evidence()) if mode == "BLOCK_BASED" else read(directory / "seg_direct_evidence.csv")
    units, multi, anonymous, single = unit_metrics(mode, directory, direct)
    settings = defaultdict(lambda: defaultdict(list))
    observation = defaultdict(lambda: defaultdict(set))
    reasons = Counter(row["status"] for row in direct)
    universe = set().union(*(products(row["signature"]) for row in read(OUTPUT / "blocks.csv")))
    strict_support = 0
    same_signature = common_target = 0
    for row in direct:
        pair = row["source_group"], row["target_group"]
        source_products = products(row["source_group_signature"])
        target_products = products(row["target_group_signature"])
        is_subset = source_products < target_products
        same_signature += source_products == target_products
        common_target += target_products == universe
        is_strict = row["status"] == "ELIGIBLE_REQUIRES_EVIDENCE"
        strict_support += is_strict
        applicable = ["B0"]
        if is_subset:
            applicable.append("B1")
        if is_strict:
            applicable.extend(("R", "R_union_X"))
        for setting in applicable:
            settings[pair][setting].append(row["edge_id"])
            observation[pair][setting].update(products(row["observed_products"]))
    provider_pairs = set()
    for row in read(directory / "provider_dataflow_evidence.csv"):
        keys = ("source_block_id", "provider_block_id") if mode == "BLOCK_BASED" else (
            "source_group_id", "provider_group_id")
        pair = tuple(row[key] for key in keys)
        provider_pairs.add(pair)
        settings[pair]["R_union_X"].append(f'{row["evidence_id"]}:{row["relation_id"]}')
        observation[pair]["R_union_X"].update(products(row["observed_products"]))

    notes = {(row["mode"], row["source_unit"], row["target_unit"]): row["judgment_basis"]
             for row in read(EXPERIMENT / "pair_review_notes.csv")}
    validation = []
    for pair, reviews in sorted(settings.items()):
        applicable = [setting for setting in SETTINGS if setting in reviews]
        validation.append(dict(
            mode=mode, source_unit=pair[0], target_unit=pair[1], settings="|".join(applicable),
            supporting_records=json.dumps({k: sorted(set(reviews[k])) for k in applicable}),
            observed_dependency_products=json.dumps({k: sorted(observation[pair][k]) for k in applicable}),
            judgment="pending", matched_reference_constraints="", confirmed_witness_records="",
            judgment_basis=notes.get((mode, *pair),
                "Numbered product feature selections are unavailable. Functional feature matching is pending."),
        ))
    counts = Counter(setting for row in validation for setting in row["settings"].split("|"))
    strictly_repeated = sum("R" in review and len(observation[pair]["R"]) >= 2
                            for pair, review in settings.items())
    if mode == "SEG_V2":
        invalid = [row for row in read(directory / "seg_pair_dependencies.csv")
                   if row["observations_within_endpoint_signatures"] != "true"]
        if invalid:
            raise ValueError(f"{len(invalid)} v2 pairs have observations outside the endpoint signatures")
    summary = dict(
        mode=mode, implementation_units=units, multi_member_units=multi,
        grouped_anonymous_entities=anonymous, single_product_units=single,
        single_product_source_exclusion_records=reasons["SINGLE_PRODUCT_SOURCE"],
        same_signature_dependency_records=same_signature,
        same_signature_exclusion_records=reasons["SAME_SIGNATURE_DIRECTED_DEPENDENCY"]
            + reasons["DIRECTION_NOT_IDENTIFIABLE"],
        common_target_dependency_records=common_target,
        common_target_exclusion_records=reasons["COMMON_TARGET_DEPENDENCY"]
            + reasons["TARGET_PRESENT_IN_ALL_PRODUCTS"],
        strict_pairs=counts["R"], strict_supporting_records=strict_support,
        strict_pairs_with_at_least_two_observed_products=strictly_repeated,
        provider_pairs=len(provider_pairs), r_union_x_pairs=counts["R_union_X"], execution_seconds=seconds,
    )
    return validation, counts, summary


def table10(validation, counts, mode):
    with (ROOT / "experiments/gpl30-50_requires.csv").open(encoding="utf-8-sig", newline="") as file:
        for _ in range(7):
            next(file)
        references = {row["requires"] for row in csv.DictReader(file)}
    result = []
    for setting in SETTINGS:
        rows = [row for row in validation if setting in row["settings"].split("|")]
        # Pending judgments contribute to the review space but cannot establish a match rate.
        matched = [row for row in rows if row["judgment"] == "matched"]
        confirmed = {constraint for row in matched
                     for constraint in row["matched_reference_constraints"].split("|") if constraint}
        if not confirmed <= references:
            raise ValueError(f"Unknown reference constraints: {confirmed - references}")
        reviewed = sum(row["judgment"] != "pending" for row in rows)
        complete = reviewed == len(rows)
        match_rate = f"{100 * len(matched) / len(rows):.2f}" if complete and rows else ""
        result.append(dict(
            mode=mode, setting=setting, review_pairs=len(rows),
            reduction_pct=f"{100 * (1 - len(rows) / counts['B0']):.2f}",
            reviewed_pairs=reviewed, pending_pairs=len(rows)-reviewed, matched_pairs=len(matched),
            matched_reference_constraints=len(confirmed), reference_constraints=len(references),
            match_rate_pct=match_rate, evaluation_status="complete" if complete else "pending",
        ))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--timings", type=Path, help="Optional CSV with mode and elapsed seconds columns")
    args = parser.parse_args()
    timing = {r["mode"]: r["seconds"] for r in read(args.timings)} if args.timings else {}
    overall, comparison, table = [], [], []
    expected = {"BLOCK_BASED": (600, 351, 50, 175), "SEG_V1": (345, 121, 26, 61)}
    for mode, directory in MODES.items():
        validation, counts, summary = evaluate(mode, directory, timing.get(mode, ""))
        if mode in expected:
            actual = tuple(counts[setting] for setting in SETTINGS)
            if actual != expected[mode]:
                raise ValueError(f"{mode} baseline differs: {actual} != {expected[mode]}")
        overall.extend(validation)
        comparison.append(summary)
        table.extend(table10(validation, counts, mode))
        if mode == "SEG_V2":
            write(directory / "seg_pair_validation.csv", list(validation[0]), validation)
    write(EXPERIMENT / "pair_validation_all_modes.csv", list(overall[0]), overall)
    write(EXPERIMENT / "comparison.csv", list(comparison[0]), comparison)
    write(EXPERIMENT / "table10.csv", list(table[0]), table)


if __name__ == "__main__":
    main()
