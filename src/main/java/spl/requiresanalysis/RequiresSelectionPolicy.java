package spl.requiresanalysis;

import java.util.Set;

final class RequiresSelectionPolicy {
    private RequiresSelectionPolicy() {}

    static RequiresCandidateStatus classify(boolean sameUnit, Set<String> source, Set<String> target,
                                            ProductSetRelation relation, Set<String> universe,
                                            boolean sameAssetOutermost) {
        if (sameUnit) {
            return RequiresCandidateStatus.INTRA_BLOCK;
        }
        if (source.size() <= 1) {
            return RequiresCandidateStatus.SINGLE_PRODUCT_SOURCE;
        }
        if (target.size() <= 1) {
            return RequiresCandidateStatus.SINGLE_PRODUCT_TARGET;
        }
        if (target.equals(universe)) {
            return RequiresCandidateStatus.COMMON_TARGET_DEPENDENCY;
        }
        if (relation == ProductSetRelation.EQUAL) {
            return RequiresCandidateStatus.SAME_SIGNATURE_DIRECTED_DEPENDENCY;
        }
        if (relation != ProductSetRelation.SOURCE_SUBSET_OF_TARGET) {
            return RequiresCandidateStatus.SIGNATURE_INCONSISTENT;
        }
        if (sameAssetOutermost) {
            return RequiresCandidateStatus.INTRA_ASSET_MANDATORY_TARGET;
        }
        return RequiresCandidateStatus.ELIGIBLE_REQUIRES_EVIDENCE;
    }

    static ProductSetRelation compare(Set<String> source, Set<String> target) {
        if (source.isEmpty() || target.isEmpty()) {
            return ProductSetRelation.UNKNOWN;
        }
        boolean sourceSubset = target.containsAll(source);
        boolean targetSubset = source.containsAll(target);
        if (sourceSubset && targetSubset) {
            return ProductSetRelation.EQUAL;
        }
        if (sourceSubset) {
            return ProductSetRelation.SOURCE_SUBSET_OF_TARGET;
        }
        if (targetSubset) {
            return ProductSetRelation.TARGET_SUBSET_OF_SOURCE;
        }
        boolean overlap = source.stream().anyMatch(target::contains);
        return overlap ? ProductSetRelation.OVERLAP_ONLY : ProductSetRelation.DISJOINT;
    }

}
