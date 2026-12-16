package spl.requiresanalysis;

import spl.ProductSignature;
import spl.entity.EntityExtractionResult;
import spl.entity.EntitySemanticProfile;
import spl.entity.JavaEntity;
import spl.entity.JavaRelation;
import spl.entity.ResolutionStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

public final class SemanticEntityGrouper {
    public record Thresholds(double lexical, double structural, double combined) {
        public Thresholds {
            for (double threshold : new double[]{lexical, structural, combined}) {
                if (!(threshold > 0 && threshold <= 1)) {
                    throw new IllegalArgumentException("SEG thresholds must be in (0, 1]");
                }
            }
        }

        public static Thresholds defaults() {
            return new Thresholds(0.50, 0.60, 0.65);
        }
    }

    public enum Decision { COMPATIBLE, INCOMPATIBLE_SIGNATURE, MISSING_PROFILE, COEXISTING, BELOW_THRESHOLD }

    public record Assessment(String leftId, String rightId, double identity, double lexical, double structural,
                             Double dependency, double productCorrespondence, double combined, Decision decision) {}

    public record Unit(String id, JavaEntity representative, List<JavaEntity> members,
                       ProductSignature signature, List<Assessment> evidence, Double confidence) {
        public Unit {
            members = List.copyOf(members);
            evidence = List.copyOf(evidence);
        }
    }

    public record Result(List<Unit> units, Map<String, Unit> unitByEntity, List<Assessment> assessments) {
        public Result {
            units = List.copyOf(units);
            unitByEntity = Map.copyOf(unitByEntity);
            assessments = List.copyOf(assessments);
        }
    }

    private record BucketKey(String kind, String qualifiedName, String owner) {}
    private record Pair(String left, String right) {
        static Pair of(JavaEntity a, JavaEntity b) {
            String x = a.entityId();
            String y = b.entityId();
            return x.compareTo(y) < 0 ? new Pair(x, y) : new Pair(y, x);
        }
    }

    private final Thresholds thresholds;

    public SemanticEntityGrouper(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    public Result group(EntityExtractionResult extraction) {
        List<JavaEntity> ordered = extraction.entities().stream()
                .sorted(Comparator.comparing((JavaEntity entity) -> entity.sourceFile().toString())
                        .thenComparingInt(JavaEntity::startLine).thenComparing(JavaEntity::entityId))
                .toList();
        Map<String, JavaEntity> byId = ordered.stream()
                .collect(Collectors.toMap(JavaEntity::entityId, entity -> entity));
        Map<String, Set<String>> dependencies = dependencies(extraction, byId);
        Map<BucketKey, List<JavaEntity>> candidates = new LinkedHashMap<>();
        for (JavaEntity entity : ordered) {
            String name = entity.qualifiedName();
            // Entities without a qualified identity have no grouping candidates.
            BucketKey key = new BucketKey(entity.entityType().name(),
                    name == null || name.isBlank() ? "#" + entity.entityId() : name, entity.declaringTypeName());
            candidates.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entity);
        }

        Map<Pair, Assessment> assessments = new LinkedHashMap<>();
        List<Unit> units = new ArrayList<>();
        Map<String, Unit> unitByEntity = new HashMap<>();
        for (List<JavaEntity> bucket : candidates.values()) {
            for (int i = 0; i < bucket.size(); i++) {
                for (int j = i + 1; j < bucket.size(); j++) {
                    JavaEntity a = bucket.get(i);
                    JavaEntity b = bucket.get(j);
                    assessments.put(Pair.of(a, b), assess(a, b, extraction.semanticProfiles(), dependencies));
                }
            }
            List<List<JavaEntity>> groups = new ArrayList<>();
            for (JavaEntity entity : bucket) {
                // Every existing member must agree with the new entity.
                List<JavaEntity> group = groups.stream().filter(members -> members.stream()
                        .allMatch(member -> assessments.get(Pair.of(member, entity)).decision() == Decision.COMPATIBLE))
                        .findFirst().orElseGet(() -> {
                            List<JavaEntity> members = new ArrayList<>();
                            groups.add(members);
                            return members;
                        });
                group.add(entity);
            }
            for (List<JavaEntity> group : groups) {
                List<Assessment> evidence = new ArrayList<>();
                Set<String> products = new TreeSet<>();
                for (int i = 0; i < group.size(); i++) {
                    products.addAll(group.get(i).effectiveProductSignature().productIds());
                    for (int j = i + 1; j < group.size(); j++) {
                        evidence.add(assessments.get(Pair.of(group.get(i), group.get(j))));
                    }
                }
                Double confidence = evidence.isEmpty() ? null
                        : evidence.stream().mapToDouble(Assessment::combined).min().orElseThrow();
                Unit unit = new Unit("SEG-%04d".formatted(units.size() + 1), group.get(0), group,
                        new ProductSignature(String.join("|", products)), evidence, confidence);
                units.add(unit);
                group.forEach(entity -> unitByEntity.put(entity.entityId(), unit));
            }
        }
        return new Result(units, unitByEntity, List.copyOf(assessments.values()));
    }

    private Assessment assess(JavaEntity a, JavaEntity b, Map<String, EntitySemanticProfile> profiles,
                              Map<String, Set<String>> outgoing) {
        EntitySemanticProfile x = profiles.get(a.entityId());
        EntitySemanticProfile y = profiles.get(b.entityId());
        double product = !a.observedProducts().isEmpty() && !b.observedProducts().isEmpty()
                && Collections.disjoint(a.observedProducts(), b.observedProducts()) ? 1 : 0;
        if (x == null || y == null || x.declarationSignature().isBlank() || y.declarationSignature().isBlank()) {
            return new Assessment(a.entityId(), b.entityId(), 0, 0, 0, null, product, 0, Decision.MISSING_PROFILE);
        }
        boolean identity = x.declarationSignature().equals(y.declarationSignature());
        double lexical = similarity(x.tokens(), y.tokens());
        double structural = similarity(x.astShapes(), y.astShapes());
        Set<String> left = outgoing.getOrDefault(a.entityId(), Set.of());
        Set<String> right = outgoing.getOrDefault(b.entityId(), Set.of());
        Double dependency = left.isEmpty() || right.isEmpty() ? null : similarity(left, right);
        double combined = dependency == null ? (lexical + structural) / 2
                : lexical * 0.4 + structural * 0.4 + dependency * 0.2;
        Decision decision = !identity ? Decision.INCOMPATIBLE_SIGNATURE
                : product == 0 ? Decision.COEXISTING
                : lexical < thresholds.lexical() || structural < thresholds.structural()
                || combined < thresholds.combined() ? Decision.BELOW_THRESHOLD : Decision.COMPATIBLE;
        return new Assessment(a.entityId(), b.entityId(), identity ? 1 : 0, lexical, structural, dependency,
                product, combined, decision);
    }

    private double similarity(Set<String> a, Set<String> b) {
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        return union.isEmpty() ? 0 : a.stream().filter(b::contains).count() / (double) union.size();
    }

    private Map<String, Set<String>> dependencies(EntityExtractionResult extraction, Map<String, JavaEntity> byId) {
        Map<String, Set<String>> result = new HashMap<>();
        for (JavaRelation relation : extraction.relations()) {
            if (relation.resolutionStatus() != ResolutionStatus.RESOLVED_INTERNAL) {
                continue;
            }
            JavaEntity target = byId.get(relation.targetEntityId());
            if (target != null && relation.sourceEntityId() != null) {
                EntitySemanticProfile profile = extraction.semanticProfiles().get(target.entityId());
                String signature = profile == null ? "" : profile.declarationSignature();
                result.computeIfAbsent(relation.sourceEntityId(), ignored -> new HashSet<>())
                        .add(relation.relationType() + ":" + target.qualifiedName() + ":" + signature);
            }
        }
        return result;
    }
}
