# GPL30-50 bounded transitive dependency analysis

The pre-change revision was `282e977fed8441aa1f3a880d361780cf0dae16f0`. The input is the same 23 integrated assets and 29 observed Product IDs used by the four earlier modes.

| Mode | CLI arguments after `spl.SPLAnalyzerMain` | Strict direct pairs / records | Provider pairs / records |
| --- | --- | ---: | ---: |
| BLOCK_BASED | `GPL30-50` | 50 / 68 | 140 / 412 |
| SEG_V1 | `GPL30-50 --seg` | 26 / 142 | 35 / 357 |
| SEG_V2 | `GPL30-50 --seg-v2` | 23 / 124 | 32 / 355 |
| SEG_V2_CBAM | `GPL30-50 --seg-v2-cbam` | 23 / 124 | 32 / 355 |
| SEG_V2_CBAM_BTDA | `GPL30-50 --seg-v2-cbam-btda` | 23 / 124 | 32 / 355 |

The shared components are the resolved direct graph, SEG v2 grouping, CBAM mappings, and the existing strict selection policy. BTDA is an additional export. The default bound is two edges and `-Dspl.btda.maxHops=N` accepts bounds of two through four.

## Path semantics

Each hop uses a resolved direct implementation edge and its CBAM target, when available. Consecutive hops must meet at the same physical declaration. The observed product set is the intersection of all mapped hop observations. Calls can continue through methods and constructors. A field reference can be a terminal hop. The traversal skips repeated declarations within a path.

Eligible paths have at least two hops and use the existing strict endpoint signature and scope conditions. Endpoint coverages use the semantic source group and the terminal semantic declaration or body target. The separate path observation field reports which products support the whole path. The pair export marks exact endpoint pairs already present in the current direct or provider output.

## Results

At two hops, the run found 2,149 product-consistent paths. Of these, 144 met the endpoint policy and cover 22 directed pairs. Seventeen pairs are additional to the direct and provider outputs under the same endpoint identifiers. Twenty-two eligible paths pass through a common intermediate group, and 22 reach a conditional body target.

`BTDA-00030` follows `Graph.CycleCheck → Graph.GraphSearch → Vertex.nodeSearch` using original edges `D195` and `D380`, observed together in product `00019`. The intermediate GraphSearch group is common and the terminal target is `BODY-0078`. This is a code-level path with a product witness. The experiment does not adjudicate reference feature constraints.

- `btda_paths.csv` contains eligible paths and whole-path observations.
- `btda_path_hops.csv` preserves edge IDs, source locations, target declarations, and hop observations.
- `btda_pairs.csv` aggregates paths and distinct observed products by endpoint pair.
- `btda_path_decisions.csv` reports selection reasons for all product-consistent paths examined.

## Reproduction

From the repository root, use Java 17 and Maven.

```powershell
mvn package
[xml]$report = Get-Content target/surefire-reports/TEST-spl.entity.JavaEntityExtractorTest.xml
$classpath = ($report.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
java -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg-v2-cbam-btda
java "-Dspl.output.directory=target/btda-baselines" -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg-v2-cbam
```
