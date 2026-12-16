package spl.requiresanalysis;

import spl.ConditionalBlock;
import spl.ProductSignature;
import spl.dependency.DependencyGraph;
import spl.dependency.DependencyKindClassifier;
import spl.entity.EntityExtractionResult;
import spl.entity.JavaEntity;
import spl.entity.ResolutionStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

public final class SemanticRequiresAnalysis {
    private record UnitPair(String source, String target) {}

    public void export(EntityExtractionResult extraction, DependencyGraph graph, List<ConditionalBlock> blocks,
                       Path directory, SemanticEntityGrouper.Thresholds thresholds) throws IOException {
        Files.createDirectories(directory);
        var grouping = new SemanticEntityGrouper(thresholds).group(extraction);
        writeGroups(directory, grouping, extraction);
        Map<String, ConditionalBlock> byBlock = blocks.stream().collect(Collectors.toMap(
                RequiresEvidenceBuilder::blockId, block -> block));
        Set<String> universe = blocks.stream().flatMap(block -> block.signature().productIds().stream())
                .collect(Collectors.toCollection(TreeSet::new));
        Map<String, JavaEntity> entities = extraction.entities().stream()
                .collect(Collectors.toMap(JavaEntity::entityId, entity -> entity));

        List<String> evidence = new ArrayList<>();
        evidence.add("edge_id,source_group,target_group,status,kind,source_entity,target_entity,"
                + "source_file,source_line,source_column,target_file,target_line,source_block,target_block,"
                + "original_source_signature,original_target_signature,observed_products,"
                + "source_group_signature,target_group_signature");
        Map<UnitPair, Integer> strictPairs = new LinkedHashMap<>();
        for (var edge : graph.edges()) {
            if (!DependencyKindClassifier.isImplementationDependency(edge.relationType())
                    || edge.resolutionStatus() != ResolutionStatus.RESOLVED_INTERNAL) {
                continue;
            }
            var source = grouping.unitByEntity().get(edge.sourceEntityId());
            var target = grouping.unitByEntity().get(edge.targetEntityId());
            JavaEntity declaration = entities.get(edge.targetEntityId());
            ConditionalBlock block = byBlock.get(declaration.containingBlockId());
            Set<String> sourceProducts = Set.copyOf(source.signature().productIds());
            Set<String> targetProducts = Set.copyOf(target.signature().productIds());
            boolean sameAssetOutermost = !edge.crossFile() && (block == null || block.nestingDepth() == 0);
            RequiresCandidateStatus status = RequiresSelectionPolicy.classify(source.id().equals(target.id()),
                    sourceProducts, targetProducts, RequiresSelectionPolicy.compare(sourceProducts, targetProducts),
                    universe, sameAssetOutermost);
            if (status == RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE) {
                strictPairs.merge(new UnitPair(source.id(), target.id()), 1, Integer::sum);
            }
            evidence.add(csv(edge.edgeId(), source.id(), target.id(), status, edge.relationType(),
                    edge.sourceEntityId(), edge.targetEntityId(), edge.sourceFile(), edge.sourceLine(),
                    edge.sourceColumn(), edge.targetFile(), declaration.startLine(), edge.sourceBlockId(),
                    declaration.containingBlockId(), edge.sourceSignature(), edge.targetSignature(),
                    String.join("|", edge.observedProducts()), source.signature(), target.signature()));
        }
        Files.write(directory.resolve("seg_direct_evidence.csv"), evidence);
        writePairs(directory.resolve("seg_requires_pairs.csv"), strictPairs);

        var expansion = new ProviderDataFlowEvidenceDetector().detect(extraction,
                new ProductSignature(String.join("|", universe)), grouping.unitByEntity());
        new ProviderDataFlowEvidenceExporter().export(expansion, directory);
        Map<UnitPair, Integer> expansionPairs = new LinkedHashMap<>();
        for (var row : expansion.evidence()) {
            expansionPairs.merge(new UnitPair(row.sourceGroupId(), row.providerGroupId()), 1, Integer::sum);
        }
        writePairs(directory.resolve("seg_provider_pairs.csv"), expansionPairs);
        Files.write(directory.resolve("seg_summary.csv"), List.of(
                "units,multi_member_units,strict_pairs,strict_support,provider_records,provider_pairs,"
                        + "lexical_threshold,structural_threshold,combined_threshold",
                csv(grouping.units().size(), grouping.units().stream().filter(unit -> unit.members().size() > 1).count(),
                        strictPairs.size(), strictPairs.values().stream().mapToInt(Integer::intValue).sum(),
                        expansion.evidence().size(), expansionPairs.size(), thresholds.lexical(),
                        thresholds.structural(), thresholds.combined())));
    }

    private void writeGroups(Path directory, SemanticEntityGrouper.Result grouping,
                             EntityExtractionResult extraction) throws IOException {
        List<String> units = new ArrayList<>();
        units.add("group_id,kind,representative_id,representative_name,member_count,signature,grouping_confidence");
        List<String> members = new ArrayList<>();
        members.add("group_id,entity_id,qualified_name,file,start_line,end_line,block_id,signature,"
                + "observed_products,declaration_signature");
        for (var unit : grouping.units()) {
            JavaEntity representative = unit.representative();
            units.add(csv(unit.id(), representative.entityType(), representative.entityId(),
                    representative.qualifiedName(), unit.members().size(), unit.signature(), unit.confidence()));
            for (JavaEntity member : unit.members()) {
                var profile = extraction.semanticProfiles().get(member.entityId());
                members.add(csv(unit.id(), member.entityId(), member.qualifiedName(), member.sourceFile(),
                        member.startLine(), member.endLine(), member.containingBlockId(),
                        member.effectiveProductSignature(), String.join("|", member.observedProducts()),
                        profile == null ? "" : profile.declarationSignature()));
            }
        }
        List<String> candidates = new ArrayList<>();
        candidates.add("left_entity,right_entity,identity,lexical,structural,dependency,product_correspondence,"
                + "combined,decision,merged");
        for (var assessment : grouping.assessments()) {
            boolean merged = grouping.unitByEntity().get(assessment.leftId()).id()
                    .equals(grouping.unitByEntity().get(assessment.rightId()).id());
            candidates.add(csv(assessment.leftId(), assessment.rightId(), assessment.identity(),
                    assessment.lexical(), assessment.structural(), assessment.dependency(),
                    assessment.productCorrespondence(), assessment.combined(), assessment.decision(), merged));
        }
        Files.write(directory.resolve("seg_units.csv"), units);
        Files.write(directory.resolve("seg_members.csv"), members);
        Files.write(directory.resolve("seg_grouping_assessments.csv"), candidates);
    }

    private void writePairs(Path path, Map<UnitPair, Integer> pairs) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("source_group,target_group,supporting_records");
        pairs.forEach((pair, count) -> lines.add(csv(pair.source(), pair.target(), count)));
        Files.write(path, lines);
    }

    private String csv(Object... columns) {
        return Arrays.stream(columns).map(value -> value == null ? "" : value.toString())
                .map(value -> "\"" + value.replace("\"", "\"\"") + "\"")
                .collect(Collectors.joining(","));
    }
}
