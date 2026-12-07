# Requires evidence experiment data

This folder records first-pass, source-grounded assessments for the `requires-analysis` branch. The source and analyzer-output snapshot used for the review is `f23f822c09af338294363092b5bcc072d13aa2ca`. These files document an ongoing analysis, not final constraint coverage.

| File | Contents |
| --- | --- |
| `elevator_requires.csv` | One binary reference requires relation and its status under B0, B1, R, and R union X. |
| `berkeleyDB_requires.csv` | 147 normalized binary relations and their current status under the four settings. |
| `record_validation.xlsx` | `Elevator` (35 reviewed records), `BerkeleyDB` (30 stratified sampled records), and an empty `New_Subject` sheet with matching columns. Copy and rename the empty sheet when a subject is added. |
| `elevator_record_validation.csv` | Machine-readable rows from the Elevator worksheet. |
| `berkeleyDB_record_validation.csv` | Machine-readable rows from the BerkeleyDB worksheet. |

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
