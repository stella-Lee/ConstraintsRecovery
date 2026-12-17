package spl.requiresanalysis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spl.ProductSignatureExtractor;
import spl.dependency.CrossFileDependencyGraphBuilder;
import spl.entity.JavaEntity;
import spl.entity.JavaEntityExtractor;
import spl.grouping.SignatureBlockGrouper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedTransitiveDependencyAnalyzerTest {
    @TempDir Path temp;

    @Test
    void followsActualProductIntersectionThroughCommonMethodToConditionalBody() throws Exception {
        Path client = temp.resolve("asset1");
        Files.writeString(client, """
                //#if P1 | P2
                class Client {
                    int run() { return Bridge.forward(); }
                    int incompatible() {
                //#if P2
                        return Bridge.forward();
                //#else
                        return 0;
                //#endif
                    }
                }
                //#endif
                """);
        Path bridge = temp.resolve("asset2");
        Files.writeString(bridge, """
                //#if P1 | P2 | P3 | P4
                class Bridge {
                    static int forward() {
                //#if P1 | P3
                        return Target.value();
                //#else
                        return forward();
                //#endif
                    }
                }
                //#endif
                """);
        Path target = temp.resolve("asset3");
        Files.writeString(target, """
                //#if P1 | P2 | P3 | P4
                class Target {
                    static int value() {
                //#if P1 | P2 | P3
                        return 42;
                //#else
                        return 0;
                //#endif
                    }
                }
                //#endif
                """);
        var files = List.of(client, bridge, target);
        var blocks = new ProductSignatureExtractor().extractFromFiles(files);
        var groups = new SignatureBlockGrouper().group(blocks);
        var extraction = new JavaEntityExtractor(true, true).extract(groups, files);
        var grouping = new SemanticEntityGrouper(SemanticEntityGrouper.Thresholds.defaults()).group(extraction, true);
        var mapper = new ConditionalBodyMapper(extraction, grouping, blocks);
        var graph = new CrossFileDependencyGraphBuilder().build(extraction);
        var entities = extraction.entities().stream()
                .collect(Collectors.toMap(JavaEntity::entityId, Function.identity()));
        var universe = Set.of("P1", "P2", "P3", "P4");
        var byBlock = blocks.stream().collect(Collectors.toMap(RequiresEvidenceBuilder::blockId, Function.identity()));
        var analyzer = new BoundedTransitiveDependencyAnalyzer(2, grouping, mapper, universe, byBlock);
        var result = analyzer.analyze(graph, entities);
        assertEquals(result, analyzer.analyze(graph, entities));
        assertEquals(1, result.evidence().size());
        var path = result.evidence().get(0);
        assertEquals(2, path.hops().size());
        assertEquals("run", entities.get(path.hops().get(0).edge().sourceEntityId()).simpleName());
        assertEquals(path.hops().get(0).edge().targetEntityId(), path.hops().get(1).edge().sourceEntityId());
        assertEquals(Set.of("P1"), path.observedProducts());
        assertTrue(path.targetUnit().startsWith("BODY-"));
        assertEquals(List.of("P1", "P2", "P3"), path.targetSignature().productIds());
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedTransitiveDependencyAnalyzer(5, grouping, mapper, universe, byBlock));
    }
}
