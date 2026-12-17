package spl.entity;

public record EntityOwnership(String enclosingEntityId, String nestedRole, String constructionContext) {
    public boolean isNested() {
        return !nestedRole.isEmpty();
    }
}
