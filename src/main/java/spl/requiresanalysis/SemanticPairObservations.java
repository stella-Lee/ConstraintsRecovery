package spl.requiresanalysis;

import spl.dependency.DependencyEdge;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

final class SemanticPairObservations {
    final Set<String> products = new TreeSet<>();
    final Set<String> strictProducts = new TreeSet<>();
    final Set<String> kinds = new TreeSet<>();
    final Set<String> statuses = new TreeSet<>();
    final List<String> edgeIds = new ArrayList<>();
    final List<String> strictEdgeIds = new ArrayList<>();

    void add(DependencyEdge edge, RequiresCandidateStatus status) {
        add(edge, edge.edgeId(), edge.observedProducts(), status);
    }

    void add(DependencyEdge edge, String recordId, List<String> observedProducts, RequiresCandidateStatus status) {
        products.addAll(observedProducts);
        kinds.add(edge.relationType().name());
        edgeIds.add(recordId);
        statuses.add(status.name());
        if (status == RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE) {
            strictProducts.addAll(observedProducts);
            strictEdgeIds.add(recordId);
        }
    }

    boolean observationsWithin(Set<String> source, Set<String> target) {
        return source.containsAll(products) && target.containsAll(products);
    }
}
