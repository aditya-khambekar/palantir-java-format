/*
 * (c) Copyright 2026 Palantir Technologies Inc. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.palantir.javaformat.java;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.tree.JCTree.JCCompilationUnit;
import com.sun.tools.javac.tree.JCTree.JCVariableDecl;
import com.sun.tools.javac.util.Context;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nullable;

/** Shared parse and source-span helpers for the CS 314 passes. */
final class Cs314Trees {
    private Cs314Trees() {}

    static final class Edit {
        final int start;
        final int end;
        final String text;

        Edit(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    @Nullable
    static JCCompilationUnit parseOrNull(String source) {
        try {
            return Formatter.parseJcCompilationUnit(new Context(), source);
        } catch (FormatterException | RuntimeException e) {
            return null;
        }
    }

    static int start(Tree tree) {
        if (!(tree instanceof JCTree)) {
            return -1;
        }
        return ((JCTree) tree).getStartPosition();
    }

    static int end(Tree tree, JCCompilationUnit unit) {
        if (!(tree instanceof JCTree) || unit.endPositions == null) {
            return -1;
        }
        return ((JCTree) tree).getEndPosition(unit.endPositions);
    }

    @Nullable
    static String slice(String source, Tree tree, JCCompilationUnit unit) {
        int start = start(tree);
        int end = end(tree, unit);
        if (start < 0 || end < start || end > source.length()) {
            return null;
        }
        return source.substring(start, end);
    }

    static int line(JCCompilationUnit unit, int position) {
        if (unit == null || unit.lineMap == null || position < 0) {
            return -1;
        }
        try {
            return unit.lineMap.getLineNumber(position);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static String apply(String source, List<Edit> edits) {
        if (edits.isEmpty()) {
            return source;
        }
        List<Edit> sorted = new ArrayList<>(edits);
        sorted.sort(Comparator.comparingInt((Edit edit) -> edit.start)
                .reversed()
                .thenComparing(Comparator.comparingInt((Edit edit) -> edit.end).reversed()));
        StringBuilder builder = new StringBuilder(source);
        int previousStart = Integer.MAX_VALUE;
        for (Edit edit : sorted) {
            if (edit.start < 0 || edit.end < edit.start || edit.end > builder.length() || edit.end > previousStart) {
                continue;
            }
            previousStart = edit.start;
            builder.replace(edit.start, edit.end, edit.text);
        }
        return builder.toString();
    }

    @Nullable
    static Edit edit(Tree tree, String source, JCCompilationUnit unit, String text) {
        int start = start(tree);
        int end = end(tree, unit);
        if (text == null || start < 0 || end < start || end > source.length()) {
            return null;
        }
        return new Edit(start, end, text);
    }

    static ExpressionTree stripParens(ExpressionTree expression) {
        ExpressionTree current = expression;
        while (current instanceof ParenthesizedTree) {
            current = ((ParenthesizedTree) current).getExpression();
        }
        return current;
    }

    @Nullable
    static Boolean booleanLiteral(ExpressionTree expression) {
        if (expression == null) {
            return null;
        }
        ExpressionTree stripped = stripParens(expression);
        if (stripped instanceof LiteralTree) {
            Object value = ((LiteralTree) stripped).getValue();
            if (value instanceof Boolean) {
                return (Boolean) value;
            }
        }
        return null;
    }

    static boolean isEnumConstant(Tree tree) {
        return tree instanceof JCVariableDecl && (((JCVariableDecl) tree).mods.flags & Flags.ENUM) != 0;
    }

    static boolean isGeneratedMember(Tree tree) {
        return tree instanceof JCVariableDecl && (((JCVariableDecl) tree).mods.flags & Flags.GENERATED_MEMBER) != 0;
    }

    static boolean isMovableField(Tree tree) {
        return tree instanceof VariableTree && !isEnumConstant(tree) && !isGeneratedMember(tree);
    }

    static boolean isVar(VariableTree variable) {
        if (variable instanceof JCVariableDecl && ((JCVariableDecl) variable).declaredUsingVar()) {
            return true;
        }
        Tree type = variable.getType();
        return type instanceof IdentifierTree
                && ((IdentifierTree) type).getName().contentEquals("var");
    }

    static boolean isSafeInitializer(ExpressionTree initializer) {
        if (initializer == null) {
            return true;
        }
        ExpressionTree expression = stripParens(initializer);
        if (expression instanceof LiteralTree) {
            return true;
        }
        if (expression instanceof UnaryTree) {
            Tree.Kind kind = ((UnaryTree) expression).getKind();
            if (kind == Tree.Kind.UNARY_PLUS || kind == Tree.Kind.UNARY_MINUS) {
                return isSafeInitializer(((UnaryTree) expression).getExpression());
            }
        }
        return false;
    }
}
