package spl.entity;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record EntityExtractionResult(
        List<JavaEntity> entities,
        List<JavaRelation> relations,
        List<ParseFailure> parseFailures,
        int parsedAssetFileCount,
        int projectionAttemptCount,
        int successfulProjectionCount,
        Map<String, EntitySemanticProfile> semanticProfiles,
        Map<String, EntityOwnership> ownership
) {
    public EntityExtractionResult(List<JavaEntity> entities, List<JavaRelation> relations,
                                  List<ParseFailure> parseFailures, int parsedAssetFileCount,
                                  int projectionAttemptCount, int successfulProjectionCount) {
        this(entities, relations, parseFailures, parsedAssetFileCount, projectionAttemptCount,
                successfulProjectionCount, Map.of(), Map.of());
    }

    public EntityExtractionResult(List<JavaEntity> entities, List<JavaRelation> relations,
                                  List<ParseFailure> parseFailures, int parsedAssetFileCount,
                                  int projectionAttemptCount, int successfulProjectionCount,
                                  Map<String, EntitySemanticProfile> semanticProfiles) {
        this(entities, relations, parseFailures, parsedAssetFileCount, projectionAttemptCount,
                successfulProjectionCount, semanticProfiles, Map.of());
    }

    public EntityExtractionResult {
        entities = List.copyOf(Objects.requireNonNull(entities, "entities"));
        relations = List.copyOf(Objects.requireNonNull(relations, "relations"));
        parseFailures = List.copyOf(Objects.requireNonNull(parseFailures, "parseFailures"));
        semanticProfiles = Map.copyOf(semanticProfiles);
        ownership = Map.copyOf(ownership);
    }
}
