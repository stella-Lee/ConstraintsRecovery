# Requires evidence experiment data

This folder records first-pass, source-grounded assessments for the `requires-analysis` branch. The source and analyzer-output snapshot used for the review is `f23f822c09af338294363092b5bcc072d13aa2ca`. These files document an ongoing analysis, not final constraint coverage.

| File | Contents |
| --- | --- |
| `elevator_requires.csv` | One binary reference requires relation and its status under B0, B1, R, and R union X. |
| `berkeleyDB_requires.csv` | 147 normalized binary relations and their current status under the four settings. |
| `record_validation.xlsx` | `Elevator` (35 reviewed records), `BerkeleyDB` (30 stratified sampled records), `GPL` (8 reviewed records), `GPL30-50` (68 location and signature checks), and an empty `New_Subject` template. |
| `elevator_record_validation.csv` | Machine-readable rows from the Elevator worksheet. |
| `berkeleyDB_record_validation.csv` | Machine-readable rows from the BerkeleyDB worksheet. |
| `gpl_requires.csv` | 31 normalized binary reference relations from the GPL feature model and their first-pass status. |
| `gpl_record_validation.csv` | Source inspection of all eight strict R supporting dependencies for GPL. |
| `gpl30-50_requires.csv` | 31 GPL model reference relations with GPL30-50 assessments pending. |
| `gpl30-50_record_validation.csv` | Location and signature checks for all 68 strict R supporting dependencies for GPL30-50. The workbook contains the same records on the `GPL30-50` sheet. |

## GPL30-50 run

The analyzer processed 23 assets and 29 product IDs in `assets/GPL30-50`. The observed IDs span `00001` to `00030`, with `00006` absent from the integrated input. All 667 projections succeeded. Strict R contains 50 unit pairs and 68 supporting dependencies (31 field references, 25 method calls, and 12 constructor calls). X contains 412 individual records, 163 operation aggregates, and 140 signature-provider bundles. The analyzer outputs are in `output/GPL30-50`.

The integrated source and target positions, innermost blocks, and signatures were checked for all 68 strict records by reparsing the integrated directives and comparing them to the exported endpoints. Independent Java binding review remains pending. The numbered original products and their feature selections were unavailable in the workspace, so original locations are empty and all four assessment columns for the 31 GPL reference relations remain pending.

## Requires assessment

The first seven rows of each requires CSV form a status legend; the eighth row is the column header. Skip the seven legend rows on import, for example with `pandas.read_csv(path, encoding="utf-8-sig", skiprows=7)`.

- `C`: Captured by at least one inspected functional-use witness; first-pass assessment.
- `M`: Source configuration absent from the observed input products; this is not evidence of a policy-induced miss.
- `P`: Pending semantic review. Do not count as a miss, zero, or a verified absence of evidence.
- `NA`: Reference source is a dead feature in the full feature model.

The BerkeleyDB 147 relations comprise 12 from implications and 135 derived in a sound direction from derivative-feature equivalences. Only individual binary consequences are counted. Do not split a conjunctive antecedent or a disjunctive consequent. Two dead-source relations remain marked NA, and five satisfiable but unobserved source relations are M. Elevator has one explicit binary reference relation; its disjunctive constraint is outside this binary assessment. Coverage is incomplete while P remains. Evidence IDs in the requires CSV are representative, not exhaustive matched-pair counts.

## Extracted code-evidence validation

The workbook and per-subject validation CSVs have one record per reviewed supporting dependency. A valid record requires a correct source-code dependency, occurrence-block to target-declaration-block mapping, and product signatures. The latter mapping reflects the current analyzer behavior; the paper's method description should use the same rule or the implementation should be revised. Code-level validity does not imply that a record supports an explicit feature-level requires relation.

Elevator: 35 of 35 strict-policy R records inspected; 35 valid. BerkeleyDB: 30 of 504 strict-policy R records inspected; 30 valid **in the selected sample**. For BerkeleyDB, 10 records were randomly selected from each dependency type (field reference, method call, constructor call) with seed 20261207. This is a stratified sample, not a census or independent human adjudication; the sampled 100% validation rate does not establish population-wide 100% accuracy. Initial block/signature consistency checks covered all 539 records but did not independently validate every code binding.

The CSVs retain code snippets, endpoint locations in the integrated assets, and original-product locations so authors can review decisions. The `original_locations` field is JSON inside a CSV cell. The workbook has the same fields, separated into subject sheets. Future subjects should get their own CSV and sheet; report inspection scope and sampling procedure for each subject.

## GPL run

GPL was analyzed with revision `6cf98ae`, using the 21 integrated assets in `assets/GPL`. Outputs are in `output/GPL`. All product projections parsed successfully. Strict R contains eight unit pairs and eight supporting dependencies, all inspected and judged valid at code level. X contains 116 individual records, 50 operation aggregates, and 41 signature-provider bundles.

The reference set comes from `original_p/GPL/model.xml`. It contains 31 individual binary consequences of explicit implications and derivative-feature equivalences. A conjunction on the right and a disjunction on the left can each yield individual binary consequences. The rule forbidding simultaneous MST algorithms does not add a positive binary requires relation. Enumerating the model tree and applying its constraints produced 156 valid configurations. All 31 source features are satisfiable.

`Cycle -> DFS` has a first-pass witness in R union X. The CycleCheck methods call GraphSearch, which delegates to recursive Vertex.nodeSearch in the corresponding products. The other 30 R union X rows and all B0, B1, and R rows remain pending. A feature's missing selection in the checked-in product configuration files is treated as inconclusive when the original code can still contain its implementation. These assessments do not establish feature-level coverage.
