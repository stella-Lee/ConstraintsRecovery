package spl.requiresanalysis;

import org.junit.jupiter.api.Test;
import spl.ProductSignature;
import spl.entity.EntityExtractionResult;
import spl.entity.EntitySemanticProfile;
import spl.entity.JavaEntity;
import spl.entity.JavaEntityType;
import spl.entity.ResolutionStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class SemanticEntityGrouperTest {
    @Test
    void groupsAcrossAssetsWithoutSimilarityChainingAndRetainsSingletons() {
        var grouper = new SemanticEntityGrouper(new SemanticEntityGrouper.Thresholds(0.5, 1, 0.7));
        var a = method("A", "P1");
        var b = method("B", "P2");
        var c = method("C", "P3");
        var profiles = Map.of("A", profile("void()", "one", "two"),
                "B", profile("void()", "one", "two", "three", "four"),
                "C", profile("void()", "three", "four"));

        var grouping = grouper.group(extraction(List.of(c, b, a), profiles));

        assertEquals(grouping, grouper.group(extraction(List.of(a, b, c), profiles)));
        assertEquals(List.of(a, b), grouping.unitByEntity().get("A").members());
        assertEquals("P1|P2", grouping.unitByEntity().get("A").signature().toString());
        assertEquals(List.of(c), grouping.unitByEntity().get("C").members());
        assertEquals(3, grouping.assessments().size());
        assertEquals(2, grouping.assessments().stream()
                .filter(pair -> pair.decision() == SemanticEntityGrouper.Decision.COMPATIBLE).count());
    }

    @Test
    void rejectsOverloadsAndDistinctDeclarationsThatCoexist() {
        var a = method("A", "P1");
        var b = method("B", "P2");
        var c = method("C", "P1");
        var grouping = new SemanticEntityGrouper(SemanticEntityGrouper.Thresholds.defaults())
                .group(extraction(List.of(a, b, c), Map.of("A", profile("void(int)", "return"),
                        "B", profile("void(String)", "return"), "C", profile("void(int)", "return"))));

        assertEquals(3, grouping.units().size());
        assertNotEquals(grouping.unitByEntity().get("A"), grouping.unitByEntity().get("B"));
        assertEquals(List.of(SemanticEntityGrouper.Decision.INCOMPATIBLE_SIGNATURE,
                        SemanticEntityGrouper.Decision.COEXISTING,
                        SemanticEntityGrouper.Decision.INCOMPATIBLE_SIGNATURE),
                grouping.assessments().stream().map(SemanticEntityGrouper.Assessment::decision).toList());
    }

    private JavaEntity method(String id, String product) {
        return new JavaEntity(id, JavaEntityType.METHOD, "search", "pkg.Graph.search", Path.of("asset" + id),
                10, 20, "block-" + id, "", new ProductSignature(product), List.of(product),
                ResolutionStatus.RESOLVED_INTERNAL);
    }

    private EntitySemanticProfile profile(String signature, String... tokens) {
        return new EntitySemanticProfile(signature, Set.of(tokens), Set.of("Method/Block"));
    }

    private EntityExtractionResult extraction(List<JavaEntity> entities, Map<String, EntitySemanticProfile> profiles) {
        return new EntityExtractionResult(entities, List.of(), List.of(), 3, 3, 3, profiles);
    }
}
