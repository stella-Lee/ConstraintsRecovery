package spl.entity;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.type.Type;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

public record EntitySemanticProfile(String declarationSignature, Set<String> tokens, Set<String> astShapes) {
    public EntitySemanticProfile {
        tokens = Set.copyOf(tokens);
        astShapes = Set.copyOf(astShapes);
    }

    static EntitySemanticProfile from(Node declaration) {
        Set<String> tokens = new HashSet<>();
        declaration.getTokenRange().ifPresent(range -> range.forEach(token -> {
            if (!token.getCategory().isWhitespaceOrComment()) {
                tokens.add(token.getText());
            }
        }));
        Set<String> shapes = new HashSet<>();
        declaration.walk(node -> node.getChildNodes().forEach(child ->
                shapes.add(node.getClass().getSimpleName() + "/" + child.getClass().getSimpleName())));
        String parameters = declaration instanceof CallableDeclaration<?> callable
                ? callable.getParameters().stream()
                .map(parameter -> typeName(parameter.getType()) + (parameter.isVarArgs() ? "..." : ""))
                .collect(Collectors.joining(",", "(", ")")) : "";
        String declaredType = declaration instanceof MethodDeclaration method ? typeName(method.getType())
                : declaration instanceof VariableDeclarator field ? typeName(field.getType()) : "";
        String modifiers = declaration instanceof MethodDeclaration method
                ? method.getModifiers().stream().map(modifier -> modifier.getKeyword().asString())
                .sorted().collect(Collectors.joining(" ")) : "";
        return new EntitySemanticProfile(declaredType + parameters + "|" + modifiers, tokens, shapes);
    }

    private static String typeName(Type type) {
        try {
            return type.resolve().describe().replaceAll("\\s+", "");
        } catch (RuntimeException unresolved) {
            return type.asString().replaceAll("\\s+", "");
        }
    }

    static EntitySemanticProfile merge(EntitySemanticProfile left, EntitySemanticProfile right) {
        String signature = left.declarationSignature.equals(right.declarationSignature)
                ? left.declarationSignature : "";
        return new EntitySemanticProfile(signature, union(left.tokens, right.tokens),
                union(left.astShapes, right.astShapes));
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> result = new HashSet<>(left);
        result.addAll(right);
        return result;
    }
}
