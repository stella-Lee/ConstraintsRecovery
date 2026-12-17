package spl.requiresanalysis;

import spl.ConditionalBlock;
import spl.ProductSignature;
import spl.dependency.DependencyEdge;
import spl.entity.ConditionalMethodBody;
import spl.entity.EntityExtractionResult;
import spl.entity.JavaEntity;
import spl.entity.JavaEntityType;
import spl.entity.JavaRelationType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class ConditionalBodyMapper {
    record Observation(JavaEntity declaration, String product, ConditionalMethodBody body,
                       List<String> conditionalBlocks) {}
    record Target(String id, String declarationGroupId, ProductSignature signature,
                  boolean literalReturn, List<Observation> observations) {}
    record Mapping(Target target, List<String> observedProducts) {}

    private final List<Target> targets = new ArrayList<>();
    private final Map<String, Map<String, Target>> byDeclaration = new LinkedHashMap<>();

    ConditionalBodyMapper(EntityExtractionResult extraction, SemanticEntityGrouper.Result grouping,
                          List<ConditionalBlock> blocks) {
        Map<Path, List<ConditionalBlock>> byFile = blocks.stream().flatMap(ConditionalBodyMapper::flatten)
                .filter(block -> block.directiveType() != ConditionalBlock.DirectiveType.ENDIF)
                .collect(Collectors.groupingBy(ConditionalBlock::filePath));
        for (var group : grouping.units()) {
            if (group.representative().entityType() == JavaEntityType.METHOD) {
                indexGroup(extraction, group, byFile);
            }
        }
    }

    private static Stream<ConditionalBlock> flatten(ConditionalBlock block) {
        return Stream.concat(Stream.of(block), block.children().stream().flatMap(ConditionalBodyMapper::flatten));
    }

    List<Target> targets() {
        return List.copyOf(targets);
    }

    List<Mapping> map(DependencyEdge edge) {
        Map<String, Target> candidates = byDeclaration.get(edge.targetEntityId());
        if (edge.relationType() != JavaRelationType.METHOD_CALL || candidates == null
                || edge.observedProducts().isEmpty()
                || !candidates.keySet().containsAll(edge.observedProducts())) {
            return List.of(new Mapping(null, edge.observedProducts()));
        }
        Map<String, List<String>> productsByBody = new LinkedHashMap<>();
        Map<String, Target> targetById = new LinkedHashMap<>();
        for (String product : new TreeSet<>(edge.observedProducts())) {
            Target target = candidates.get(product);
            targetById.putIfAbsent(target.id(), target);
            productsByBody.computeIfAbsent(target.id(), ignored -> new ArrayList<>()).add(product);
        }
        return productsByBody.entrySet().stream()
                .map(entry -> new Mapping(targetById.get(entry.getKey()), List.copyOf(entry.getValue())))
                .toList();
    }

    private void indexGroup(EntityExtractionResult extraction, SemanticEntityGrouper.Unit group,
                            Map<Path, List<ConditionalBlock>> byFile) {
        Map<List<String>, List<Observation>> byBody = new LinkedHashMap<>();
        Map<String, List<String>> fingerprintsByProduct = new LinkedHashMap<>();
        boolean conditionalVariation = false;
        for (JavaEntity declaration : group.members()) {
            var profile = extraction.semanticProfiles().get(declaration.entityId());
            if (profile == null || !profile.bodies().keySet().containsAll(
                    declaration.effectiveProductSignature().productIds())) {
                return;
            }
            List<ConditionalBlock> nested = byFile.getOrDefault(declaration.sourceFile(), List.of()).stream()
                    .filter(block -> declaration.startLine() < block.startLine()
                            && block.endLine() <= declaration.endLine())
                    .toList();
            conditionalVariation |= !nested.isEmpty()
                    && profile.bodies().values().stream().map(ConditionalMethodBody::tokens).distinct().count() > 1;
            for (String product : new TreeSet<>(declaration.effectiveProductSignature().productIds())) {
                ConditionalMethodBody body = profile.bodies().get(product);
                if (body.tokens().isEmpty()) {
                    return;
                }
                List<String> previous = fingerprintsByProduct.putIfAbsent(product, body.tokens());
                if (previous != null && !previous.equals(body.tokens())) {
                    return;
                }
                List<String> attribution = nested.stream()
                        .filter(block -> body.tokenLines().stream()
                                .anyMatch(line -> block.startLine() < line && line <= block.endLine()))
                        .map(RequiresEvidenceBuilder::blockId).toList();
                byBody.computeIfAbsent(body.tokens(), ignored -> new ArrayList<>())
                        .add(new Observation(declaration, product, body, attribution));
            }
        }
        if (!conditionalVariation || byBody.size() <= 1) {
            return;
        }
        for (List<Observation> observations : byBody.values()) {
            String products = observations.stream().map(Observation::product).distinct().sorted()
                    .collect(Collectors.joining("|"));
            Target target = new Target("BODY-%04d".formatted(targets.size() + 1), group.id(),
                    new ProductSignature(products), observations.get(0).body().literalReturn(),
                    List.copyOf(observations));
            targets.add(target);
            for (Observation observation : observations) {
                byDeclaration.computeIfAbsent(observation.declaration().entityId(), ignored -> new LinkedHashMap<>())
                        .put(observation.product(), target);
            }
        }
    }
}
