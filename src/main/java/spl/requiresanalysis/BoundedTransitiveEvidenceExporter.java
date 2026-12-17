package spl.requiresanalysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;

import static spl.requiresanalysis.SemanticRequiresAnalysis.csv;

final class BoundedTransitiveEvidenceExporter {
    private record Pair(String source, String target) {}

    private static final class Support {
        private final List<String> paths = new ArrayList<>();
        private final Set<String> products = new TreeSet<>();
    }

    void export(BoundedTransitiveDependencyAnalyzer.Result result, Path directory,
                BiPredicate<String, String> isDirect, BiPredicate<String, String> isProvider) throws IOException {
        List<String> paths = new ArrayList<>();
        paths.add("path_id,source_group,target_unit,source_signature,target_signature,hops,observed_products");
        List<String> hops = new ArrayList<>();
        hops.add("path_id,hop,edge_id,kind,source_entity,target_entity,target_unit,"
                + "source_file,source_line,source_column,target_file,edge_observed_products,mapped_hop_products");
        Map<Pair, Support> pairs = new LinkedHashMap<>();
        for (var evidence : result.evidence()) {
            String id = "BTDA-%05d".formatted(paths.size());
            paths.add(csv(id, evidence.sourceGroup(), evidence.targetUnit(), evidence.sourceSignature(),
                    evidence.targetSignature(), evidence.hops().size(), join(evidence.observedProducts())));
            for (int i = 0; i < evidence.hops().size(); i++) {
                var hop = evidence.hops().get(i);
                var edge = hop.edge();
                hops.add(csv(id, i + 1, edge.edgeId(), edge.relationType(), edge.sourceEntityId(),
                        edge.targetEntityId(), hop.targetId(), edge.sourceFile(), edge.sourceLine(),
                        edge.sourceColumn(), edge.targetFile(), String.join("|", edge.observedProducts()),
                        join(hop.products())));
            }
            var support = pairs.computeIfAbsent(new Pair(evidence.sourceGroup(), evidence.targetUnit()),
                    ignored -> new Support());
            support.paths.add(id);
            support.products.addAll(evidence.observedProducts());
        }

        List<String> pairRows = new ArrayList<>();
        pairRows.add("source_group,target_unit,supporting_paths,path_ids,observed_products,"
                + "observed_product_count,already_direct,already_provider,additional_pair");
        int additional = 0;
        for (var entry : pairs.entrySet()) {
            Pair pair = entry.getKey();
            Support support = entry.getValue();
            boolean direct = isDirect.test(pair.source(), pair.target());
            boolean provider = isProvider.test(pair.source(), pair.target());
            boolean novel = !direct && !provider;
            additional += novel ? 1 : 0;
            pairRows.add(csv(pair.source(), pair.target(), support.paths.size(), String.join("|", support.paths),
                    join(support.products), support.products.size(), direct, provider, novel));
        }
        List<String> decisions = new ArrayList<>();
        decisions.add("selection_status,path_count");
        result.decisions().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> decisions.add(csv(entry.getKey(), entry.getValue())));
        Files.write(directory.resolve("btda_paths.csv"), paths);
        Files.write(directory.resolve("btda_path_hops.csv"), hops);
        Files.write(directory.resolve("btda_pairs.csv"), pairRows);
        Files.write(directory.resolve("btda_path_decisions.csv"), decisions);
        Files.write(directory.resolve("btda_summary.csv"), List.of(
                "max_hops,product_consistent_paths,eligible_paths,eligible_pairs,additional_pairs",
                csv(result.maxHops(), result.decisions().values().stream().mapToInt(Integer::intValue).sum(),
                        result.evidence().size(), pairs.size(), additional)));
    }

    private String join(Set<String> products) {
        return String.join("|", new TreeSet<>(products));
    }
}
