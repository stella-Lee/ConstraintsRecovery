package spl.requiresanalysis;

import org.junit.jupiter.api.Test;
import spl.ProductSignature;
import spl.dependency.DependencyEdge;
import spl.entity.JavaRelationType;
import spl.entity.ResolutionStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticPairObservationsTest {
    @Test
    void repeatsOnlyWhenDistinctProductsActuallyObserveASupportingDependency() {
        var observations = new SemanticPairObservations();
        var eligible = RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE;
        observations.add(edge("D1", "P1", 21), eligible);
        observations.add(edge("D2", "P1", 23), eligible);
        assertEquals(List.of("D1", "D2"), observations.strictEdgeIds);
        assertEquals(Set.of("P1"), observations.strictProducts);
        assertTrue(observations.observationsWithin(Set.of("P1", "P2"), Set.of("P1", "P2", "P3")));
        observations.add(edge("D3", "P2", 25), eligible);
        assertEquals(Set.of("P1", "P2"), observations.strictProducts);
        assertFalse(observations.observationsWithin(Set.of("P1"), Set.of("P1", "P2", "P3")));
    }

    private DependencyEdge edge(String id, String product, int line) {
        return new DependencyEdge(id, "source", "target", JavaRelationType.METHOD_CALL, Path.of("assetA"),
                line, Path.of("assetB"), "blockA", "G1", new ProductSignature("P1|P2"), "G2",
                new ProductSignature("P1|P2|P3"), true, List.of(product), ResolutionStatus.RESOLVED_INTERNAL);
    }
}
