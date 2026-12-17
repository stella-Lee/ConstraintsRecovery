package spl.requiresanalysis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spl.ProductSignature;
import spl.ProductSignatureExtractor;
import spl.entity.EntityExtractionResult;
import spl.entity.EntityOwnership;
import spl.entity.EntitySemanticProfile;
import spl.entity.JavaEntity;
import spl.entity.JavaEntityExtractor;
import spl.entity.JavaEntityType;
import spl.entity.ResolutionStatus;
import spl.grouping.SignatureBlockGrouper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticEntityGrouperTest {
    @TempDir Path temp;

    @Test
    void groupsAnonymousMembersUnderCorrespondingOperationsAtDifferentLocations() throws Exception {
        Path file = temp.resolve("asset");
        Files.writeString(file, """
                import java.util.Comparator;
                class Graph {
                //#if P1
                void sort() {
                    var c = new Comparator<Integer>() {
                        public int compare(Integer a, Integer b) { return weight(a) - weight(b); }
                    };
                }
                //#elif P2
                void sort() {
                    var c = new Comparator<Integer>() {
                        public int compare(Integer a, Integer b) { return weight(a) - weight(b); }
                    };
                }
                //#endif
                void other() {
                    var c = new Comparator<Integer>() {
                        public int compare(Integer a, Integer b) { return a - b; }
                    };
                }
                int weight(Integer value) { return value; }
                }
                """);
        var groups = new SignatureBlockGrouper().group(new ProductSignatureExtractor().extractFromFile(file));
        var extracted = new JavaEntityExtractor(true).extract(groups, List.of(file));
        var grouper = new SemanticEntityGrouper(SemanticEntityGrouper.Thresholds.defaults());
        var v1 = grouper.group(extracted);
        var v2 = grouper.group(extracted, true);
        var callbacks = extracted.entities().stream().filter(entity -> entity.simpleName().equals("compare")).toList();
        assertEquals(3, callbacks.size());
        assertNotEquals(v1.unitByEntity().get(callbacks.get(0).entityId()),
                v1.unitByEntity().get(callbacks.get(1).entityId()));
        var group = v2.unitByEntity().get(callbacks.get(0).entityId());
        assertEquals(callbacks.subList(0, 2), group.members());
        assertEquals("P1|P2", group.signature().toString());
        assertNotEquals(group, v2.unitByEntity().get(callbacks.get(2).entityId()));
        assertTrue(group.members().stream().allMatch(entity -> entity.qualifiedName().contains("<anonymous@")));
        for (var member : group.members()) {
            var calls = extracted.relations().stream().filter(relation ->
                    member.entityId().equals(relation.sourceEntityId()) && relation.unresolvedTargetText().equals("weight"))
                    .toList();
            assertEquals(2, calls.size());
            assertTrue(calls.stream().allMatch(relation -> relation.sourceLine() == member.startLine()
                    && relation.sourceFile().equals(member.sourceFile())
                    && relation.observedProducts().equals(member.observedProducts())));
        }
        assertEquals(v1, grouper.group(extracted));
        assertEquals(v2, grouper.group(extracted, true));
    }

    @Test
    void refusesAmbiguousCoexistingAlternativesDifferentRolesAndDissimilarBodies() {
        var ownerA = named("O1", "sort", "sort", "P1|P3|P4|P5");
        var ownerB = named("O2", "sort", "sort", "P2");
        var a = named("A", "compare", "sort.<anonymous@10:1>.compare", "P1");
        var b = named("B", "compare", "sort.<anonymous@20:1>.compare", "P2");
        var c = named("C", "compare", "sort.<anonymous@30:1>.compare", "P2");
        var d = named("D", "compare", "sort.<anonymous@40:1>.compare", "P3");
        var e = named("E", "compare", "sort.<anonymous@50:1>.compare", "P4");
        var f = named("F", "compare", "sort.<anonymous@60:1>.compare", "P5");
        var ordinary = profile("int(int,int)", "return", "a", "-", "b");
        var extraction = new EntityExtractionResult(List.of(ownerA, ownerB, a, b, c, d, e, f),
                List.of(), List.of(), 0, 0, 0,
                Map.of("O1", profile("void()", "sort"), "O2", profile("void()", "sort"),
                        "A", ordinary, "B", ordinary, "C", ordinary, "D", ordinary,
                        "E", new EntitySemanticProfile("int(int,int)", Set.of("while"), Set.of("While/Loop")),
                        "F", profile("int(String,String)", "return", "a", "-", "b")),
                Map.of("A", anonymous("O1", "Comparator"), "B", anonymous("O2", "Comparator"),
                        "C", anonymous("O2", "Comparator"), "D", anonymous("O1", "Other"),
                        "E", anonymous("O1", "Comparator"), "F", anonymous("O1", "Comparator")));
        var grouping = new SemanticEntityGrouper(SemanticEntityGrouper.Thresholds.defaults()).group(extraction, true);
        assertEquals("P1", grouping.unitByEntity().get("A").signature().toString());
        assertEquals(1, grouping.unitByEntity().get("A").members().size());
        assertTrue(grouping.assessments().stream().anyMatch(audit ->
                audit.decision() == SemanticEntityGrouper.Decision.AMBIGUOUS_ALTERNATIVES));
        assertTrue(grouping.assessments().stream().anyMatch(audit ->
                audit.decision() == SemanticEntityGrouper.Decision.INCOMPATIBLE_ROLE));
        assertTrue(grouping.assessments().stream().anyMatch(audit ->
                audit.decision() == SemanticEntityGrouper.Decision.BELOW_THRESHOLD));
        assertTrue(grouping.assessments().stream().anyMatch(audit ->
                audit.decision() == SemanticEntityGrouper.Decision.INCOMPATIBLE_SIGNATURE));
    }

    private EntityOwnership anonymous(String owner, String role) {
        return new EntityOwnership(owner, "anonymous:" + role, "argument:sort:0");
    }

    private JavaEntity named(String id, String simple, String qualified, String products) {
        var signature = new ProductSignature(products);
        return new JavaEntity(id, JavaEntityType.METHOD, simple, "pkg.Graph." + qualified, Path.of("asset" + id),
                10, 20, "block-" + id, "", signature, signature.productIds(), ResolutionStatus.RESOLVED_INTERNAL);
    }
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
