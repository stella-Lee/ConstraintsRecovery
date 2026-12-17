# GPL30-50 CBAM analysis

Baseline revision before CBAM development was `afa86b9b79401e23e284793f0ff6efc11cea7d30`. All four modes use the same 23 integrated assets and 29 observed Product IDs.

| Mode | Arguments after `spl.SPLAnalyzerMain` | Strict pairs | Strict support | Provider records | Provider pairs |
| --- | --- | ---: | ---: | ---: | ---: |
| BLOCK_BASED | `GPL30-50` | 50 | 68 | 412 | 140 |
| SEG_V1 | `GPL30-50 --seg` | 26 | 142 | 357 | 35 |
| SEG_V2 | `GPL30-50 --seg-v2` | 23 | 124 | 355 | 32 |
| SEG_V2_CBAM | `GPL30-50 --seg-v2-cbam` | 23 | 124 | 355 | 32 |

## Mapping policy

CBAM uses the existing product projections and resolved direct method calls. It compares exact projected method-body token sequences after removing whitespace and comments. A semantic method group is eligible for mapping when a member exhibits multiple projected bodies with conditional blocks inside its declaration. The mapper needs body coverage for each member's signature and a consistent body for each product. Calls without complete, unambiguous coverage retain the declaration target. Constructors and field references use the existing declaration mapping.

Body signatures come from all qualifying projected declarations in the semantic group. Call observations come from the original edge and are partitioned by the body reached in each observed product. The mapper records literal-return bodies, and their calls, as distinct variants. It leaves static dispatch resolution and the original declaration-based self and same-asset outermost exclusions in place. Provider expansion still uses the SEG v2 declaring-type policy.

- `cbam_body_targets.csv` records body IDs, declaration groups, reconstructed signatures, and literal-return flags.
- `cbam_body_observations.csv` ties each body to a product and original declaration, statement span, and conditional blocks.
- `seg_direct_evidence.csv` records the original edge and both target identities. A split mapping has an ID of the form `edge@body`.
- `seg_pair_dependencies.csv` retains supporting mapping IDs and distinct observed product sets.

## Results

The 1,578 direct edges are represented by 1,629 mapping rows. There are 81 body targets and 164 body-target rows from 113 original edges. Direct pair count increases from 308 to 368 as target variants are distinguished. All 124 SEG v2 strict edge IDs remain eligible. Eight strict records use a body target.

The eight Kruskal comparator calls reach `BODY-0038` for products `00011` and `00015`. This body returns `this.weight` in seven products. The original `Edge.getWeight()` declaration covers ten products, including three that execute the literal-zero body `BODY-0037`. Feature-level matching remains outside this analysis.

## Reproduction

Use Java 17 and Maven from the repository root. Send regression runs for previous modes to a separate output directory.

```powershell
mvn package
[xml]$report = Get-Content target/surefire-reports/TEST-spl.entity.JavaEntityExtractorTest.xml
$classpath = ($report.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
java -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg-v2-cbam
java "-Dspl.output.directory=target/cbam-baselines" -cp $classpath spl.SPLAnalyzerMain GPL30-50
java "-Dspl.output.directory=target/cbam-baselines" -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg
java "-Dspl.output.directory=target/cbam-baselines" -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg-v2
```
