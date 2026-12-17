package spl.entity;

import com.github.javaparser.ast.body.MethodDeclaration;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public record ConditionalMethodBody(List<String> tokens, int firstLine, int lastLine, Set<Integer> tokenLines,
                                    boolean literalReturn) {
    public ConditionalMethodBody {
        tokens = List.copyOf(tokens);
        tokenLines = Set.copyOf(tokenLines);
    }

    static ConditionalMethodBody from(MethodDeclaration declaration) {
        var body = declaration.getBody().orElse(null);
        if (body == null || body.getStatements().isEmpty()) {
            return null;
        }
        List<String> tokens = new ArrayList<>();
        int firstLine = JavaEntityExtractor.startLine(body.getStatement(0));
        int lastLine = JavaEntityExtractor.endLine(body.getStatement(body.getStatements().size() - 1));
        Set<Integer> tokenLines = new TreeSet<>();
        body.getTokenRange().ifPresent(range -> range.forEach(token -> {
            if (!token.getCategory().isWhitespaceOrComment()) {
                tokens.add(token.getText());
                token.getRange().map(position -> position.begin.line)
                        .filter(line -> firstLine <= line && line <= lastLine).ifPresent(tokenLines::add);
            }
        }));
        boolean literalReturn = body.getStatements().size() == 1 && body.getStatement(0).isReturnStmt()
                && body.getStatement(0).asReturnStmt().getExpression()
                .map(expression -> expression.isLiteralExpr()).orElse(false);
        return new ConditionalMethodBody(tokens, firstLine, lastLine, tokenLines, literalReturn);
    }
}
