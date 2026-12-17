# GPL30-50 SEG v2 evaluation

The three modes use the same 23 integrated assets and 29 observed Product IDs. The default CLI mode uses conditional-block units. `--seg` uses SEG v1. `--seg-v2` writes to `output/GPL30-50/seg-v2/`. The original block-based and SEG v1 CSVs are retained.

## Reproduction

Run from the repository root with Java 17, Maven, Python 3, and PowerShell.

```powershell
mvn package
[xml]$report = Get-Content target/surefire-reports/TEST-spl.entity.JavaEntityExtractorTest.xml
$classpath = ($report.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
java -cp $classpath spl.SPLAnalyzerMain GPL30-50
java -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg
java -cp $classpath spl.SPLAnalyzerMain GPL30-50 --seg-v2
python experiments/seg-v2/evaluate_gpl30_50.py --timings experiments/seg-v2/timings.csv
```

The recorded timings are elapsed seconds from one CLI execution per mode in the same session, including parsing and output. Omit `--timings` to regenerate the counts with the timing column empty. The CLI accepts lexical, structural, and combined thresholds as the Java properties `spl.seg.lexical`, `spl.seg.structural`, and `spl.seg.combined`. Thresholds were 0.50, 0.60, and 0.65 for both SEG modes.

## Pair counting and judgments

B0 counts directed internal direct-dependency pairs, including self pairs. B1 retains the proper-subset pairs. R uses the existing strict conditions. R union X deduplicates the union of strict and provider pairs. The same-asset outermost-target exclusion still applies to each direct supporting record at its original source and target locations. A semantic pair can contain records with different exclusion statuses. No ownership lifting or transitive dependency search contributes to these sets.

The block-based implementation-unit count includes conditional blocks and represented common asset contexts. Its multi-member count uses entity declarations assigned to the unit. In SEG, a multi-member unit has at least two member entities. The same-signature and common-target relation counts use endpoint signatures. Separate exclusion counts reflect the first applicable reason used by the policy.

`pair_validation_all_modes.csv` stores one row per mode and directed pair. The setting-specific supporting records and observed products are JSON objects. Direct record IDs are graph-edge IDs. Provider records use the form `PDE-ID:R-ID`, where the second ID identifies the original relation. The script reproduces `table10.csv` by counting unique pairs per setting and counts each confirmed reference at most once per setting. The match-rate column remains empty while judgments are pending. If every pair is adjudicated, the script computes the percentage of reviewed pairs labeled matched. The 31 reference relations are loaded only for post-analysis evaluation.

## Kruskal comparator

The comparators declared at `asset14:269` and `asset14:543` share the semantic Kruskal owner, the `Comparator` role, a `sortEdges` argument context, and a compatible method signature. SEG v2 groups them in `SEG-0179` with signature `00011|00015` and enclosing group `SEG-0075`. Eight direct call records support the pair `SEG-0179 -> SEG-0083`. Four were observed in `00011` and four in `00015`. The pair passes both the original strict policy and the separate two-observed-product check.

`SEG-0083` denotes `Edge.getWeight()` declared at `asset15:42`. The target declaration has ten products. Its body returns `this.weight` for seven of them, including both observed comparator products, and returns zero for `00002`, `00003`, and `00024`. The analyzer applies the declaration signature. Without the numbered product feature selections, the pair is coded as a pending reference match for `MSTKruskal -> Weighted`.

## Limits

The current extracted program model does not represent anonymous types as independent entities. SEG v2 represents their resolved base type and construction context on the member and links that member to the nearest modeled owner. Local class scopes omitted by the baseline extractor are represented through member metadata. Typed declaration profiles fall back to normalized source type text when JavaParser cannot resolve a type. Similarity scores and disjoint product observations support grouping decisions, while overlapping compatible alternatives are flagged for review.
