package spl.requiresanalysis;

import spl.ConditionalBlock;
import spl.ProductSignature;
import spl.dependency.DependencyEdge;
import spl.dependency.DependencyGraph;
import spl.dependency.DependencyKindClassifier;
import spl.entity.JavaEntity;
import spl.entity.JavaRelationType;
import spl.entity.ResolutionStatus;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class BoundedTransitiveDependencyAnalyzer {
    record Hop(DependencyEdge edge, String targetId, ProductSignature targetSignature,
               Set<String> products) {}
    record Evidence(String sourceGroup, ProductSignature sourceSignature, String targetUnit,
                    ProductSignature targetSignature, List<Hop> hops, Set<String> observedProducts) {
        Evidence {
            hops = List.copyOf(hops);
            observedProducts = Set.copyOf(observedProducts);
        }
    }
    record Result(int maxHops, List<Evidence> evidence, Map<RequiresCandidateStatus, Integer> decisions) {}

    private final int maxHops;
    private final Map<String, SemanticEntityGrouper.Unit> units;
    private final ConditionalBodyMapper mapper;
    private final Set<String> universe;
    private final Map<String, ConditionalBlock> blocks;

    BoundedTransitiveDependencyAnalyzer(int maxHops, SemanticEntityGrouper.Result grouping,
                                        ConditionalBodyMapper mapper, Set<String> universe,
                                        Map<String, ConditionalBlock> blocks) {
        if (maxHops < 2 || maxHops > 4) {
            throw new IllegalArgumentException("BTDA maxHops must be between 2 and 4");
        }
        this.maxHops = maxHops;
        this.units = grouping.unitByEntity();
        this.mapper = mapper;
        this.universe = Set.copyOf(universe);
        this.blocks = blocks;
    }

    Result analyze(DependencyGraph graph, Map<String, JavaEntity> entities) {
        Map<String, List<Hop>> outgoing = new LinkedHashMap<>();
        for (DependencyEdge edge : graph.edges()) {
            if (edge.resolutionStatus() != ResolutionStatus.RESOLVED_INTERNAL
                    || !DependencyKindClassifier.isImplementationDependency(edge.relationType())) {
                continue;
            }
            var source = units.get(edge.sourceEntityId());
            var target = units.get(edge.targetEntityId());
            for (var mapping : mapper.map(edge)) {
                var body = mapping.target();
                ProductSignature signature = body == null ? target.signature() : body.signature();
                Set<String> observed = new HashSet<>(mapping.observedProducts());
                observed.retainAll(source.signature().productIds());
                observed.retainAll(signature.productIds());
                if (!observed.isEmpty()) {
                    outgoing.computeIfAbsent(edge.sourceEntityId(), id -> new ArrayList<>())
                            .add(new Hop(edge, body == null ? target.id() : body.id(), signature, Set.copyOf(observed)));
                }
            }
        }
        List<Evidence> evidence = new ArrayList<>();
        Map<RequiresCandidateStatus, Integer> decisions = new EnumMap<>(RequiresCandidateStatus.class);
        for (String sourceId : outgoing.keySet()) {
            Set<String> visited = new HashSet<>();
            visited.add(sourceId);
            visit(sourceId, units.get(sourceId), outgoing, entities, new ArrayList<>(),
                    Set.copyOf(units.get(sourceId).signature().productIds()), visited, evidence, decisions);
        }
        return new Result(maxHops, List.copyOf(evidence), Map.copyOf(decisions));
    }

    private void visit(String current, SemanticEntityGrouper.Unit source, Map<String, List<Hop>> outgoing,
                       Map<String, JavaEntity> entities, List<Hop> path, Set<String> products, Set<String> visited,
                       List<Evidence> evidence, Map<RequiresCandidateStatus, Integer> decisions) {
        for (Hop hop : outgoing.getOrDefault(current, List.of())) {
            String destination = hop.edge().targetEntityId();
            if (visited.contains(destination)) {
                continue;
            }
            Set<String> intersection = new HashSet<>(products);
            intersection.retainAll(hop.products());
            if (intersection.isEmpty()) {
                continue;
            }
            path.add(hop);
            if (path.size() >= 2) {
                evaluate(source, entities.get(destination), path, intersection, evidence, decisions);
            }
            // A field access can be a final dependency; it does not enter an initializer.
            if (path.size() < maxHops && hop.edge().relationType() != JavaRelationType.FIELD_REFERENCE) {
                visited.add(destination);
                visit(destination, source, outgoing, entities, path, intersection, visited, evidence, decisions);
                visited.remove(destination);
            }
            path.remove(path.size() - 1);
        }
    }

    private void evaluate(SemanticEntityGrouper.Unit source, JavaEntity target, List<Hop> path,
                          Set<String> products, List<Evidence> evidence,
                          Map<RequiresCandidateStatus, Integer> decisions) {
        Hop last = path.get(path.size() - 1);
        Set<String> a = Set.copyOf(source.signature().productIds());
        Set<String> b = Set.copyOf(last.targetSignature().productIds());
        ConditionalBlock block = blocks.get(target.containingBlockId());
        boolean sameAssetOutermost = path.get(0).edge().sourceFile().equals(target.sourceFile())
                && (block == null || block.nestingDepth() == 0);
        var status = RequiresSelectionPolicy.classify(source.id().equals(units.get(target.entityId()).id()),
                a, b, RequiresSelectionPolicy.compare(a, b), universe, sameAssetOutermost);
        decisions.merge(status, 1, Integer::sum);
        if (status == RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE) {
            evidence.add(new Evidence(source.id(), source.signature(), last.targetId(),
                    last.targetSignature(), path, products));
        }
    }
}
