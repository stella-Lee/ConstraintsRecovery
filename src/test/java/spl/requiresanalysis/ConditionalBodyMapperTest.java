package spl.requiresanalysis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spl.ProductSignatureExtractor;
import spl.dependency.CrossFileDependencyGraphBuilder;
import spl.entity.JavaEntityExtractor;
import spl.grouping.SignatureBlockGrouper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionalBodyMapperTest {
    @TempDir Path temp;

    @Test
    void splitsOneDirectCallByObservedBodyAndDerivesSignaturesIndependentlyOfCalls() throws Exception {
        Path file = temp.resolve("asset1");
        Files.writeString(file, """
                //#if P1 | P2 | P3
                class Edge {
                    int weight;
                    int getWeight() {
                //#if P1 | P2
                        return weight;
                //#else
                        return 0;
                //#endif
                    }
                    int value() { return getWeight(); }
                //#if P1
                    int special() { return getWeight(); }
                //#endif
                }
                //#endif
                """);
        var blocks = new ProductSignatureExtractor().extractFromFile(file);
        var signatures = new SignatureBlockGrouper().group(blocks);
        var extraction = new JavaEntityExtractor(true, true).extract(signatures, List.of(file));
        var grouping = new SemanticEntityGrouper(SemanticEntityGrouper.Thresholds.defaults()).group(extraction, true);
        var mapper = new ConditionalBodyMapper(extraction, grouping, blocks);
        var graph = new CrossFileDependencyGraphBuilder().build(extraction);
        var commonCall = graph.edges().stream().filter(edge -> edge.sourceLine() == 11).findFirst().orElseThrow();
        var mappings = mapper.map(commonCall);
        assertEquals(2, mappings.size(), () -> "targets=" + mapper.targets() + " edge=" + commonCall
                + " profile=" + extraction.semanticProfiles().get(commonCall.targetEntityId()) + " blocks=" + blocks);
        assertEquals(List.of("P1", "P2"), mappings.get(0).observedProducts());
        assertEquals(List.of("P3"), mappings.get(1).observedProducts());
        assertFalse(mappings.get(0).target().literalReturn());
        assertTrue(mappings.get(1).target().literalReturn());
        assertEquals(6, mappings.get(0).target().observations().get(0).body().firstLine());
        assertFalse(mappings.get(0).target().observations().get(0).conditionalBlocks().isEmpty());

        var specialCall = graph.edges().stream().filter(edge -> edge.sourceLine() == 13).findFirst().orElseThrow();
        var special = mapper.map(specialCall).get(0);
        assertEquals(List.of("P1"), special.observedProducts());
        assertEquals(List.of("P1", "P2"), special.target().signature().productIds());

        var field = graph.edges().stream().filter(edge -> edge.sourceLine() == 6).findFirst().orElseThrow();
        assertNull(mapper.map(field).get(0).target());
    }
}
