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
                       Path directory, SemanticEntityGrouper.Thresholds thresholds, boolean ownerAware,
                       boolean bodyAware, int maxPathLength) throws IOException {
        Files.createDirectories(directory);
        var grouping = new SemanticEntityGrouper(thresholds).group(extraction, ownerAware);
        writeGroups(directory, grouping, extraction, ownerAware);
        ConditionalBodyMapper mapper = bodyAware ? new ConditionalBodyMapper(extraction, grouping, blocks) : null;
        Map<String, ProductSignature> signatures = grouping.units().stream().collect(Collectors.toMap(
                SemanticEntityGrouper.Unit::id, SemanticEntityGrouper.Unit::signature));
        if (mapper != null) {
            writeBodies(directory, mapper);
            mapper.targets().forEach(target -> signatures.put(target.id(), target.signature()));
        }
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
                + "source_group_signature,target_group_signature"
                + (ownerAware ? ",source_enclosing_group_id,target_enclosing_group_id" : "")
                + (bodyAware ? ",mapping_id,target_declaration_group,target_declaration_group_signature,"
                        + "target_mapping,target_body_literal_return" : ""));
        Map<UnitPair, Integer> strictPairs = new LinkedHashMap<>();
        Map<UnitPair, SemanticPairObservations> observations = new LinkedHashMap<>();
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
            boolean sameAssetOutermost = !edge.crossFile() && (block == null || block.nestingDepth() == 0);
            var mappings = mapper == null
                    ? List.of(new ConditionalBodyMapper.Mapping(null, edge.observedProducts())) : mapper.map(edge);
            for (var mapping : mappings) {
                var body = mapping.target();
                String targetId = body == null ? target.id() : body.id();
                ProductSignature targetSignature = body == null ? target.signature() : body.signature();
                Set<String> targetProducts = Set.copyOf(targetSignature.productIds());
                // Preserve the original declaration-based self and outermost exclusions.
                var status = RequiresSelectionPolicy.classify(source.id().equals(target.id()),
                        sourceProducts, targetProducts, RequiresSelectionPolicy.compare(sourceProducts, targetProducts),
                        universe, sameAssetOutermost);
                UnitPair pair = new UnitPair(source.id(), targetId);
                String recordId = body == null ? edge.edgeId() : edge.edgeId() + "@" + body.id();
                if (ownerAware) {
                    observations.computeIfAbsent(pair, ignored -> new SemanticPairObservations())
                            .add(edge, recordId, mapping.observedProducts(), status);
                }
                if (status == RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE) {
                    strictPairs.merge(pair, 1, Integer::sum);
                }
                String row = csv(edge.edgeId(), source.id(), targetId, status, edge.relationType(),
                        edge.sourceEntityId(), edge.targetEntityId(), edge.sourceFile(), edge.sourceLine(),
                        edge.sourceColumn(), edge.targetFile(), declaration.startLine(), edge.sourceBlockId(),
                        declaration.containingBlockId(), edge.sourceSignature(), edge.targetSignature(),
                        String.join("|", mapping.observedProducts()), source.signature(), targetSignature);
                if (ownerAware) {
                    row += "," + csv(enclosingGroup(extraction, grouping, edge.sourceEntityId()),
                            enclosingGroup(extraction, grouping, edge.targetEntityId()));
                }
                if (bodyAware) {
                    row += "," + csv(recordId, target.id(), target.signature(),
                            body == null ? "DECLARATION" : "CONDITIONAL_BODY",
                            body == null ? null : body.literalReturn());
                }
                evidence.add(row);
            }
        }
        Files.write(directory.resolve("seg_direct_evidence.csv"), evidence);
        writePairs(directory.resolve("seg_requires_pairs.csv"), strictPairs);
        if (ownerAware) {
            writeObservations(directory.resolve("seg_pair_dependencies.csv"), signatures, observations);
        }

        var expansion = new ProviderDataFlowEvidenceDetector().detect(extraction,
                new ProductSignature(String.join("|", universe)), grouping.unitByEntity());
        new ProviderDataFlowEvidenceExporter().export(expansion, directory);
        Map<UnitPair, Integer> expansionPairs = new LinkedHashMap<>();
        for (var row : expansion.evidence()) {
            expansionPairs.merge(new UnitPair(row.sourceGroupId(), row.providerGroupId()), 1, Integer::sum);
        }
        writePairs(directory.resolve("seg_provider_pairs.csv"), expansionPairs);
        if (maxPathLength != 0) {
            var search = new BoundedTransitiveDependencyAnalyzer(maxPathLength, grouping, mapper, universe, byBlock);
            var result = search.analyze(graph, entities);
            new BoundedTransitiveEvidenceExporter().export(result, directory,
                    (source, target) -> strictPairs.containsKey(new UnitPair(source, target)),
                    (source, target) -> expansionPairs.containsKey(new UnitPair(source, target)));
        }
        Files.write(directory.resolve("seg_summary.csv"), List.of(
                "units,multi_member_units,strict_pairs,strict_support,provider_records,provider_pairs,"
                        + "lexical_threshold,structural_threshold,combined_threshold",
                csv(grouping.units().size(), grouping.units().stream().filter(unit -> unit.members().size() > 1).count(),
                        strictPairs.size(), strictPairs.values().stream().mapToInt(Integer::intValue).sum(),
                        expansion.evidence().size(), expansionPairs.size(), thresholds.lexical(),
                        thresholds.structural(), thresholds.combined())));
    }

    private void writeGroups(Path directory, SemanticEntityGrouper.Result grouping,
                             EntityExtractionResult extraction, boolean ownerAware) throws IOException {
        List<String> units = new ArrayList<>();
        units.add(ownerAware
                ? "group_id,entity_kind,representative_id,representative_entity,member_count,product_signature,"
                    + "grouping_confidence,normalized_semantic_identity,enclosing_group_id"
                : "group_id,kind,representative_id,representative_name,member_count,signature,grouping_confidence");
        List<String> members = new ArrayList<>();
        members.add(ownerAware
                ? "group_id,entity_id,original_qualified_name,file,start_line,end_line,original_block_id,"
                    + "original_product_signature,observed_products,declaration_signature,normalized_semantic_identity,"
                    + "enclosing_entity_id,enclosing_group_id,original_asset_id,nested_role,construction_context"
                : "group_id,entity_id,qualified_name,file,start_line,end_line,block_id,signature,"
                    + "observed_products,declaration_signature");
        for (var unit : grouping.units()) {
            JavaEntity representative = unit.representative();
            String unitRow = csv(unit.id(), representative.entityType(), representative.entityId(),
                    representative.qualifiedName(), unit.members().size(), unit.signature(), unit.confidence());
            units.add(ownerAware ? unitRow + "," + csv(identity(extraction, grouping, representative),
                    unit.members().stream().map(member -> enclosingGroup(extraction, grouping, member.entityId()))
                            .filter(id -> !id.isEmpty()).distinct().sorted().collect(Collectors.joining("|"))) : unitRow);
            for (JavaEntity member : unit.members()) {
                var profile = extraction.semanticProfiles().get(member.entityId());
                String memberRow = csv(unit.id(), member.entityId(), member.qualifiedName(), member.sourceFile(),
                        member.startLine(), member.endLine(), member.containingBlockId(),
                        member.effectiveProductSignature(), String.join("|", member.observedProducts()),
                        profile == null ? "" : profile.declarationSignature());
                var owner = extraction.ownership().get(member.entityId());
                members.add(ownerAware ? memberRow + "," + csv(identity(extraction, grouping, member),
                        owner == null ? "" : owner.enclosingEntityId(),
                        enclosingGroup(extraction, grouping, member.entityId()), member.sourceFile().getFileName(),
                        owner == null ? "" : owner.nestedRole(), owner == null ? "" : owner.constructionContext())
                        : memberRow);
            }
        }
        List<String> candidates = new ArrayList<>();
        candidates.add(ownerAware
                ? "left_entity,right_entity,declaration_compatibility,lexical_similarity,structural_similarity,"
                    + "dependency_similarity,product_correspondence,combined,decision,merged,"
                    + "enclosing_correspondence,anonymous_type_compatible,reason"
                : "left_entity,right_entity,identity,lexical,structural,dependency,product_correspondence,"
                    + "combined,decision,merged");
        for (var assessment : grouping.assessments()) {
            boolean merged = grouping.unitByEntity().get(assessment.leftId()).id()
                    .equals(grouping.unitByEntity().get(assessment.rightId()).id());
            String row = csv(assessment.leftId(), assessment.rightId(), assessment.identity(),
                    assessment.lexical(), assessment.structural(), assessment.dependency(),
                    assessment.productCorrespondence(), assessment.combined(), assessment.decision(), merged);
            if (ownerAware) {
                String left = enclosingGroup(extraction, grouping, assessment.leftId());
                String right = enclosingGroup(extraction, grouping, assessment.rightId());
                var leftOwner = extraction.ownership().get(assessment.leftId());
                var rightOwner = extraction.ownership().get(assessment.rightId());
                Boolean role = leftOwner == null || rightOwner == null ? null
                        : leftOwner.nestedRole().equals(rightOwner.nestedRole())
                        && leftOwner.constructionContext().equals(rightOwner.constructionContext());
                String reason = merged ? "" : assessment.decision() == SemanticEntityGrouper.Decision.COMPATIBLE
                        ? "COMPLETE_LINK_NOT_SELECTED" : assessment.decision().name();
                row += "," + csv(!left.isEmpty() && left.equals(right), role, reason);
            }
            candidates.add(row);
        }
        Files.write(directory.resolve("seg_units.csv"), units);
        Files.write(directory.resolve("seg_members.csv"), members);
        Files.write(directory.resolve("seg_grouping_assessments.csv"), candidates);
    }

    private String enclosingGroup(EntityExtractionResult extraction, SemanticEntityGrouper.Result grouping,
                                  String entityId) {
        var unit = SemanticEntityGrouper.enclosingUnit(extraction, grouping.unitByEntity(), entityId);
        return unit == null ? "" : unit.id();
    }

    private String identity(EntityExtractionResult extraction, SemanticEntityGrouper.Result grouping,
                            JavaEntity member) {
        var owner = extraction.ownership().get(member.entityId());
        var profile = extraction.semanticProfiles().get(member.entityId());
        String enclosing = enclosingGroup(extraction, grouping, member.entityId());
        String role = owner == null ? "" : owner.nestedRole() + ":" + owner.constructionContext();
        String name = enclosing.isEmpty() ? member.qualifiedName() : member.simpleName();
        return enclosing + "/" + member.entityType() + "/" + role + "/" + name + "/"
                + (profile == null ? "" : profile.declarationSignature());
    }

    private void writeBodies(Path directory, ConditionalBodyMapper mapper) throws IOException {
        List<String> targets = new ArrayList<>();
        targets.add("body_id,declaration_group_id,body_signature,literal_return");
        List<String> members = new ArrayList<>();
        members.add("body_id,declaration_entity_id,qualified_name,file,declaration_line,product,body_first_line,"
                + "body_last_line,conditional_block_ids");
        for (var target : mapper.targets()) {
            targets.add(csv(target.id(), target.declarationGroupId(), target.signature(), target.literalReturn()));
            for (var observation : target.observations()) {
                var entity = observation.declaration();
                members.add(csv(target.id(), entity.entityId(), entity.qualifiedName(), entity.sourceFile(),
                        entity.startLine(), observation.product(), observation.body().firstLine(),
                        observation.body().lastLine(), String.join("|", observation.conditionalBlocks())));
            }
        }
        Files.write(directory.resolve("cbam_body_targets.csv"), targets);
        Files.write(directory.resolve("cbam_body_observations.csv"), members);
    }

    private void writeObservations(Path file, Map<String, ProductSignature> signatures,
                                   Map<UnitPair, SemanticPairObservations> observations) throws IOException {
        List<String> rows = new ArrayList<>();
        rows.add("source_group_id,target_group_id,dependency_kinds,supporting_record_ids,"
                + "source_product_signature,target_product_signature,observed_dependency_products,"
                + "observed_dependency_product_count,signature_relation,dependency_level_repeated_observation,"
                + "selection_status,observations_within_endpoint_signatures,edge_selection_statuses,"
                + "strict_supporting_record_ids,strict_observed_dependency_products,"
                + "strict_observed_dependency_product_count,strict_dependency_level_repeated_observation");
        observations.forEach((pair, data) -> {
            var source = signatures.get(pair.source());
            var target = signatures.get(pair.target());
            Set<String> a = Set.copyOf(source.productIds());
            Set<String> b = Set.copyOf(target.productIds());
            rows.add(csv(pair.source(), pair.target(), String.join("|", data.kinds),
                    String.join("|", data.edgeIds), source, target, String.join("|", data.products),
                    data.products.size(), RequiresSelectionPolicy.compare(a, b), data.products.size() >= 2,
                    data.strictEdgeIds.isEmpty() ? "EXCLUDED" : "ELIGIBLE_REQUIRES_EVIDENCE",
                    data.observationsWithin(a, b), String.join("|", data.statuses),
                    String.join("|", data.strictEdgeIds), String.join("|", data.strictProducts),
                    data.strictProducts.size(), data.strictProducts.size() >= 2));
        });
        Files.write(file, rows);
    }

    private void writePairs(Path path, Map<UnitPair, Integer> pairs) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("source_group,target_group,supporting_records");
        pairs.forEach((pair, count) -> lines.add(csv(pair.source(), pair.target(), count)));
        Files.write(path, lines);
    }

    static String csv(Object... columns) {
        return Arrays.stream(columns).map(value -> value == null ? "" : value.toString())
                .map(value -> "\"" + value.replace("\"", "\"\"") + "\"")
                .collect(Collectors.joining(","));
    }
}
