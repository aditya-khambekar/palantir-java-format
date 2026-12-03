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

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import com.sun.tools.javac.tree.JCTree.JCCompilationUnit;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Semantics-preserving source rewrites for {@link JavaFormatterOptions.Style#CS314}. Each pass reparses so later
 * passes see the updated tree. Unparseable input is returned unchanged.
 */
@SuppressWarnings({"NullAway", "VoidUsed", "NonApiType"})
final class Cs314Rewriter {
    private static final int MAX_PASSES = 40;

    private Cs314Rewriter() {}

    static String rewrite(String source) {
        try {
            source = removePackage(source);
            source = loopComparisons(source);
            source = loopIfPatterns(source);
            source = loopExceptionElse(source);
            source = addBraces(source);
            source = addDiamonds(source);
            source = hoistFields(source);
            source = expandStarImports(source);
            source = replaceVars(source);
            return source;
        } catch (RuntimeException e) {
            return source;
        }
    }

    private static String removePackage(String source) {
        JCCompilationUnit unit = Cs314Trees.parseOrNull(source);
        if (unit == null || unit.getPackage() == null) {
            return source;
        }
        int start = Cs314Trees.start(unit.getPackage());
        int end = Cs314Trees.end(unit.getPackage(), unit);
        if (start < 0 || end < start || end > source.length()) {
            return source;
        }
        while (end < source.length() && Character.isWhitespace(source.charAt(end))) {
            end++;
        }
        return source.substring(0, start) + source.substring(end);
    }

    private static String loopComparisons(String source) {
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            final String current = source;
            JCCompilationUnit unit = Cs314Trees.parseOrNull(current);
            if (unit == null) {
                return current;
            }
            List<Cs314Trees.Edit> edits = new ArrayList<>();
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitBinary(BinaryTree node, Void unused) {
                    Cs314Trees.Edit edit = booleanComparison(node, current, unit);
                    if (edit != null) {
                        edits.add(edit);
                        return null;
                    }
                    return super.visitBinary(node, unused);
                }
            }.scan(unit, null);
            String next = applyIfChanged(current, edits);
            if (next.equals(current)) {
                return current;
            }
            source = next;
        }
        return source;
    }

    private static Cs314Trees.Edit booleanComparison(BinaryTree node, String source, JCCompilationUnit unit) {
        Tree.Kind kind = node.getKind();
        if (kind != Tree.Kind.EQUAL_TO && kind != Tree.Kind.NOT_EQUAL_TO) {
            return null;
        }
        Boolean left = Cs314Trees.booleanLiteral(node.getLeftOperand());
        Boolean right = Cs314Trees.booleanLiteral(node.getRightOperand());
        if (left != null && right != null) {
            boolean same = left.booleanValue() == right.booleanValue();
            boolean result = kind == Tree.Kind.EQUAL_TO ? same : !same;
            return Cs314Trees.edit(node, source, unit, result ? "true" : "false");
        }
        if (right != null && left == null) {
            return oneSided(node, source, unit, node.getLeftOperand(), right, kind);
        }
        if (left != null && right == null) {
            return oneSided(node, source, unit, node.getRightOperand(), left, kind);
        }
        return null;
    }

    private static Cs314Trees.Edit oneSided(
            BinaryTree node,
            String source,
            JCCompilationUnit unit,
            ExpressionTree other,
            boolean literal,
            Tree.Kind kind) {
        String otherText = Cs314Trees.slice(source, other, unit);
        if (otherText == null) {
            return null;
        }
        boolean drop = literal == (kind == Tree.Kind.EQUAL_TO);
        return Cs314Trees.edit(node, source, unit, drop ? otherText : "!(" + otherText + ")");
    }

    private static String loopIfPatterns(String source) {
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            final String current = source;
            JCCompilationUnit unit = Cs314Trees.parseOrNull(current);
            if (unit == null) {
                return current;
            }
            List<Cs314Trees.Edit> edits = new ArrayList<>();
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitIf(IfTree node, Void unused) {
                    Cs314Trees.Edit edit = ifPattern(node, current, unit);
                    if (edit != null) {
                        edits.add(edit);
                        return null;
                    }
                    return super.visitIf(node, unused);
                }
            }.scan(unit, null);
            String next = applyIfChanged(current, edits);
            if (next.equals(current)) {
                return current;
            }
            source = next;
        }
        return source;
    }

    private static Cs314Trees.Edit ifPattern(IfTree node, String source, JCCompilationUnit unit) {
        if (node.getElseStatement() == null) {
            return null;
        }
        StatementTree thenStatement = unwrapSingle(node.getThenStatement());
        StatementTree elseStatement = unwrapSingle(node.getElseStatement());
        Boolean thenReturn = returnedBoolean(thenStatement);
        Boolean elseReturn = returnedBoolean(elseStatement);
        if (thenReturn != null && elseReturn != null && !thenReturn.equals(elseReturn)) {
            String condition = stripWrappingParens(Cs314Trees.slice(source, node.getCondition(), unit));
            if (condition == null) {
                return null;
            }
            String text = thenReturn ? "return " + condition + ";" : "return !(" + condition + ");";
            return Cs314Trees.edit(node, source, unit, text);
        }
        BooleanAssignment thenAssignment = booleanAssignment(thenStatement);
        BooleanAssignment elseAssignment = booleanAssignment(elseStatement);
        if (thenAssignment != null
                && elseAssignment != null
                && thenAssignment.name.equals(elseAssignment.name)
                && thenAssignment.value != elseAssignment.value) {
            String condition = stripWrappingParens(Cs314Trees.slice(source, node.getCondition(), unit));
            if (condition == null) {
                return null;
            }
            String value = thenAssignment.value ? condition : "!(" + condition + ")";
            return Cs314Trees.edit(node, source, unit, thenAssignment.name + " = " + value + ";");
        }
        return null;
    }

    private static String loopExceptionElse(String source) {
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            final String current = source;
            JCCompilationUnit unit = Cs314Trees.parseOrNull(current);
            if (unit == null) {
                return current;
            }
            List<Cs314Trees.Edit> edits = new ArrayList<>();
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitIf(IfTree node, Void unused) {
                    Cs314Trees.Edit edit = exceptionElse(node, current, unit);
                    if (edit != null) {
                        edits.add(edit);
                        return null;
                    }
                    return super.visitIf(node, unused);
                }
            }.scan(unit, null);
            String next = applyIfChanged(current, edits);
            if (next.equals(current)) {
                return current;
            }
            source = next;
        }
        return source;
    }

    private static Cs314Trees.Edit exceptionElse(IfTree node, String source, JCCompilationUnit unit) {
        if (node.getElseStatement() == null || !(unwrapSingle(node.getThenStatement()) instanceof ThrowTree)) {
            return null;
        }
        int ifStart = Cs314Trees.start(node);
        int thenEnd = Cs314Trees.end(node.getThenStatement(), unit);
        int elseStart = Cs314Trees.start(node.getElseStatement());
        int elseEnd = Cs314Trees.end(node.getElseStatement(), unit);
        int ifEnd = Cs314Trees.end(node, unit);
        if (ifStart < 0 || thenEnd < ifStart || elseStart < thenEnd || elseEnd < elseStart || ifEnd < elseEnd) {
            return null;
        }
        if (ifEnd > source.length() || elseEnd > source.length()) {
            return null;
        }
        String text = source.substring(ifStart, thenEnd) + "\n" + source.substring(elseStart, elseEnd);
        return new Cs314Trees.Edit(ifStart, ifEnd, text);
    }

    private static String addBraces(String source) {
        for (int pass = 0; pass < 1000; pass++) {
            JCCompilationUnit unit = Cs314Trees.parseOrNull(source);
            if (unit == null) {
                return source;
            }
            Cs314Trees.Edit edit = innermostUnbraced(unit, source);
            if (edit == null) {
                return source;
            }
            String next = Cs314Trees.apply(source, Collections.singletonList(edit));
            if (next.equals(source)) {
                return source;
            }
            source = next;
        }
        return source;
    }

    private static Cs314Trees.Edit innermostUnbraced(JCCompilationUnit unit, String source) {
        class Finder extends TreeScanner<Void, Void> {
            private Cs314Trees.Edit best;

            private void consider(StatementTree body) {
                if (body == null || body instanceof BlockTree) {
                    return;
                }
                int start = Cs314Trees.start(body);
                int end = Cs314Trees.end(body, unit);
                if (start < 0 || end <= start || end > source.length()) {
                    return;
                }
                if (best == null || start > best.start) {
                    best = new Cs314Trees.Edit(start, end, "{" + source.substring(start, end) + "}");
                }
            }

            @Override
            public Void visitIf(IfTree node, Void unused) {
                consider(node.getThenStatement());
                StatementTree elseStatement = node.getElseStatement();
                if (elseStatement != null && !(elseStatement instanceof IfTree)) {
                    consider(elseStatement);
                }
                return super.visitIf(node, unused);
            }

            @Override
            public Void visitWhileLoop(WhileLoopTree node, Void unused) {
                consider(node.getStatement());
                return super.visitWhileLoop(node, unused);
            }

            @Override
            public Void visitForLoop(ForLoopTree node, Void unused) {
                consider(node.getStatement());
                return super.visitForLoop(node, unused);
            }

            @Override
            public Void visitEnhancedForLoop(EnhancedForLoopTree node, Void unused) {
                consider(node.getStatement());
                return super.visitEnhancedForLoop(node, unused);
            }

            @Override
            public Void visitDoWhileLoop(DoWhileLoopTree node, Void unused) {
                consider(node.getStatement());
                return super.visitDoWhileLoop(node, unused);
            }
        }
        Finder finder = new Finder();
        finder.scan(unit, null);
        return finder.best;
    }

    private static String addDiamonds(String source) {
        JCCompilationUnit unit = Cs314Trees.parseOrNull(source);
        if (unit == null) {
            return source;
        }
        List<Cs314Trees.Edit> edits = new ArrayList<>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitVariable(VariableTree node, Void unused) {
                Cs314Trees.Edit edit = diamond(node, source, unit);
                if (edit != null) {
                    edits.add(edit);
                }
                return super.visitVariable(node, unused);
            }
        }.scan(unit, null);
        return applyIfChanged(source, edits);
    }

    private static Cs314Trees.Edit diamond(VariableTree variable, String source, JCCompilationUnit unit) {
        if (!(variable.getType() instanceof ParameterizedTypeTree)) {
            return null;
        }
        if (((ParameterizedTypeTree) variable.getType()).getTypeArguments().isEmpty()) {
            return null;
        }
        if (variable.getInitializer() == null) {
            return null;
        }
        ExpressionTree initializer = Cs314Trees.stripParens(variable.getInitializer());
        if (!(initializer instanceof NewClassTree) || ((NewClassTree) initializer).getClassBody() != null) {
            return null;
        }
        NewClassTree creation = (NewClassTree) initializer;
        if (creation.getIdentifier() instanceof ParameterizedTypeTree) {
            return null;
        }
        int identEnd = Cs314Trees.end(creation.getIdentifier(), unit);
        int creationEnd = Cs314Trees.end(creation, unit);
        if (identEnd < 0 || creationEnd < identEnd || creationEnd > source.length()) {
            return null;
        }
        String between = source.substring(identEnd, creationEnd);
        int paren = between.indexOf('(');
        if (paren < 0 || between.substring(0, paren).indexOf('<') >= 0) {
            return null;
        }
        if (identEnd > 0 && source.charAt(identEnd - 1) == '>') {
            return null;
        }
        return new Cs314Trees.Edit(identEnd, identEnd, "<>");
    }

    private static String hoistFields(String source) {
        Set<Integer> failed = new HashSet<>();
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            JCCompilationUnit unit = Cs314Trees.parseOrNull(source);
            if (unit == null) {
                return source;
            }
            ClassTree target = deepestHoist(unit, failed);
            if (target == null) {
                return source;
            }
            int start = Cs314Trees.start(target);
            if (!safeToHoist(target)) {
                failed.add(start);
                continue;
            }
            String next = hoistClass(source, unit, target);
            if (next.equals(source)) {
                failed.add(start);
                continue;
            }
            source = next;
            failed.clear();
        }
        return source;
    }

    private static ClassTree deepestHoist(JCCompilationUnit unit, Set<Integer> failed) {
        class Finder extends TreeScanner<Void, Void> {
            private ClassTree best;
            private int bestStart = -1;

            @Override
            public Void visitClass(ClassTree node, Void unused) {
                super.visitClass(node, unused);
                int start = Cs314Trees.start(node);
                if (needsHoist(node) && !failed.contains(start) && start > bestStart) {
                    best = node;
                    bestStart = start;
                }
                return null;
            }
        }
        Finder finder = new Finder();
        finder.scan(unit, null);
        return finder.best;
    }

    private static boolean needsHoist(ClassTree cls) {
        boolean barrier = false;
        for (Tree member : cls.getMembers()) {
            if (isBarrier(member)) {
                barrier = true;
            } else if (barrier && Cs314Trees.isMovableField(member)) {
                return true;
            }
        }
        return false;
    }

    private static boolean safeToHoist(ClassTree cls) {
        boolean barrier = false;
        for (Tree member : cls.getMembers()) {
            if (isBarrier(member)) {
                barrier = true;
            } else if (barrier && Cs314Trees.isMovableField(member)) {
                if (!Cs314Trees.isSafeInitializer(((VariableTree) member).getInitializer())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isBarrier(Tree tree) {
        return tree instanceof com.sun.source.tree.MethodTree || tree instanceof BlockTree || tree instanceof ClassTree;
    }

    private static String hoistClass(String source, JCCompilationUnit unit, ClassTree cls) {
        List<? extends Tree> members = cls.getMembers();
        int open = classBodyBrace(source, cls, unit);
        if (open < 0) {
            return source;
        }
        int count = members.size();
        int[] spanStart = new int[count];
        int[] spanEnd = new int[count];
        int cursor = open + 1;
        for (int i = 0; i < count; i++) {
            int memberEnd = Cs314Trees.end(members.get(i), unit);
            if (memberEnd < cursor || memberEnd > source.length()) {
                return source;
            }
            spanStart[i] = cursor;
            spanEnd[i] = memberEnd;
            cursor = memberEnd;
        }
        List<Integer> enums = new ArrayList<>();
        List<Integer> fields = new ArrayList<>();
        List<Integer> rest = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Tree member = members.get(i);
            if (Cs314Trees.isEnumConstant(member)) {
                enums.add(i);
            } else if (Cs314Trees.isMovableField(member)) {
                fields.add(i);
            } else {
                rest.add(i);
            }
        }
        List<Integer> order = new ArrayList<>();
        order.addAll(enums);
        order.addAll(fields);
        order.addAll(rest);
        boolean same = true;
        for (int i = 0; i < count; i++) {
            if (order.get(i).intValue() != i) {
                same = false;
                break;
            }
        }
        if (same) {
            return source;
        }
        StringBuilder builder = new StringBuilder();
        builder.append(source, 0, open + 1);
        for (Integer index : order) {
            builder.append(source, spanStart[index], spanEnd[index]);
        }
        builder.append(source, cursor, source.length());
        return builder.toString();
    }

    private static int classBodyBrace(String source, ClassTree cls, JCCompilationUnit unit) {
        int start = Cs314Trees.start(cls);
        int end = Cs314Trees.end(cls, unit);
        if (start < 0 || end < start || end > source.length()) {
            return -1;
        }
        int index = start;
        int paren = 0;
        int bracket = 0;
        int brace = 0;
        while (index < end) {
            char current = source.charAt(index);
            if (current == '"' || current == '\'') {
                index = skipLiteral(source, index, end);
                continue;
            }
            if (current == '/' && index + 1 < end) {
                char next = source.charAt(index + 1);
                if (next == '/') {
                    while (index < end && source.charAt(index) != '\n') {
                        index++;
                    }
                    continue;
                }
                if (next == '*') {
                    index += 2;
                    while (index + 1 < end && !(source.charAt(index) == '*' && source.charAt(index + 1) == '/')) {
                        index++;
                    }
                    index = Math.min(end, index + 2);
                    continue;
                }
            }
            if (current == '(') {
                paren++;
            } else if (current == ')' && paren > 0) {
                paren--;
            } else if (current == '[') {
                bracket++;
            } else if (current == ']' && bracket > 0) {
                bracket--;
            } else if (current == '{') {
                if (paren == 0 && bracket == 0 && brace == 0) {
                    return index;
                }
                brace++;
            } else if (current == '}' && brace > 0) {
                brace--;
            }
            index++;
        }
        return -1;
    }

    private static int skipLiteral(String source, int index, int end) {
        char quote = source.charAt(index);
        if (quote == '"' && index + 2 < end && source.charAt(index + 1) == '"' && source.charAt(index + 2) == '"') {
            index += 3;
            while (index + 2 < end) {
                if (source.charAt(index) == '"' && source.charAt(index + 1) == '"' && source.charAt(index + 2) == '"') {
                    return index + 3;
                }
                index++;
            }
            return end;
        }
        index++;
        while (index < end) {
            char current = source.charAt(index);
            if (current == '\\') {
                index = Math.min(end, index + 2);
                continue;
            }
            index++;
            if (current == quote || current == '\n') {
                return index;
            }
        }
        return end;
    }

    private static String expandStarImports(String source) {
        Attributed attributed = attribute(source);
        if (attributed == null) {
            return source;
        }
        try {
            return expandStarImports(source, attributed);
        } finally {
            attributed.close();
        }
    }

    private static String expandStarImports(String source, Attributed attributed) {
        JCCompilationUnit unit = attributed.unit;
        Set<String> used = usedNames(unit);
        Set<String> existing = new HashSet<>();
        List<ImportTree> stars = new ArrayList<>();
        for (ImportTree importTree : unit.getImports()) {
            String id = importTree.getQualifiedIdentifier().toString();
            if (id.endsWith(".*")) {
                stars.add(importTree);
            } else {
                existing.add((importTree.isStatic() ? "static " : "") + id);
            }
        }
        if (stars.isEmpty()) {
            return source;
        }
        Map<String, LinkedHashSet<Provided>> providers = new LinkedHashMap<>();
        for (ImportTree star : stars) {
            String id = star.getQualifiedIdentifier().toString();
            String owner = id.substring(0, id.length() - 2);
            if (!isJdkName(owner)) {
                continue;
            }
            if (star.isStatic()) {
                addStaticProviders(attributed.elements, used, id, owner, providers);
            } else {
                addTypeProviders(attributed.elements, used, id, owner, providers);
            }
        }
        Set<String> keepStars = new HashSet<>();
        List<String> additions = new ArrayList<>();
        for (Map.Entry<String, LinkedHashSet<Provided>> entry : providers.entrySet()) {
            if (entry.getValue().size() == 1) {
                Provided provided = entry.getValue().iterator().next();
                if (!existing.contains(provided.key)) {
                    additions.add(provided.statement);
                    existing.add(provided.key);
                }
            } else {
                for (Provided provided : entry.getValue()) {
                    keepStars.add(provided.starId);
                }
            }
        }
        List<Cs314Trees.Edit> edits = new ArrayList<>();
        int insertAt = -1;
        for (ImportTree star : stars) {
            int start = Cs314Trees.start(star);
            if (insertAt < 0 || (start >= 0 && start < insertAt)) {
                insertAt = start;
            }
            String id = star.getQualifiedIdentifier().toString();
            if (!isJdkName(id.substring(0, id.length() - 2)) || keepStars.contains(id)) {
                continue;
            }
            int end = Cs314Trees.end(star, unit);
            if (start < 0 || end < start || end > source.length()) {
                continue;
            }
            if (end < source.length() && source.charAt(end) == '\r') {
                end++;
            }
            if (end < source.length() && source.charAt(end) == '\n') {
                end++;
            }
            edits.add(new Cs314Trees.Edit(start, end, ""));
        }
        if (!additions.isEmpty() && insertAt >= 0) {
            StringBuilder insertion = new StringBuilder();
            for (String statement : additions) {
                insertion.append(statement).append('\n');
            }
            edits.add(new Cs314Trees.Edit(insertAt, insertAt, insertion.toString()));
        }
        return applyIfChanged(source, edits);
    }

    private static void addTypeProviders(
            Elements elements,
            Set<String> used,
            String starId,
            String packageName,
            Map<String, LinkedHashSet<Provided>> providers) {
        for (String name : used) {
            if (name.isEmpty() || !Character.isUpperCase(name.charAt(0))) {
                continue;
            }
            String qualified = packageName + "." + name;
            if (elements.getTypeElement(qualified) != null) {
                addProvider(providers, name, starId, "import " + qualified + ";", qualified);
            }
        }
    }

    private static void addStaticProviders(
            Elements elements,
            Set<String> used,
            String starId,
            String typeName,
            Map<String, LinkedHashSet<Provided>> providers) {
        TypeElement type = elements.getTypeElement(typeName);
        if (type == null) {
            return;
        }
        Set<String> staticNames = new HashSet<>();
        for (Element member : elements.getAllMembers(type)) {
            if (member.getModifiers().contains(Modifier.STATIC) && member.getKind() != ElementKind.CONSTRUCTOR) {
                staticNames.add(member.getSimpleName().toString());
            }
        }
        for (String name : used) {
            if (staticNames.contains(name)) {
                String key = "static " + typeName + "." + name;
                addProvider(providers, name, starId, "import static " + typeName + "." + name + ";", key);
            }
        }
    }

    private static void addProvider(
            Map<String, LinkedHashSet<Provided>> providers, String name, String starId, String statement, String key) {
        LinkedHashSet<Provided> provided = providers.get(name);
        if (provided == null) {
            provided = new LinkedHashSet<>();
            providers.put(name, provided);
        }
        provided.add(new Provided(starId, statement, key));
    }

    private static String replaceVars(String source) {
        Attributed attributed = attribute(source);
        if (attributed == null) {
            return source;
        }
        try {
            List<Cs314Trees.Edit> edits = new ArrayList<>();
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree node, Void unused) {
                    if (Cs314Trees.isVar(node) && node.getType() != null) {
                        String printed = printVarType(getCurrentPath(), attributed);
                        if (printed == null) {
                            return super.visitVariable(node, null);
                        }
                        int varStart = varKeywordStart(source, node, attributed.unit);
                        if (varStart >= 0) {
                            edits.add(new Cs314Trees.Edit(varStart, varStart + 3, printed));
                        }
                    }
                    return super.visitVariable(node, null);
                }
            }.scan(attributed.unit, null);
            return applyIfChanged(source, edits);
        } finally {
            attributed.close();
        }
    }

    private static int varKeywordStart(String source, VariableTree variable, JCCompilationUnit unit) {
        int declStart = Cs314Trees.start(variable);
        int limit = variable.getInitializer() == null
                ? Cs314Trees.end(variable, unit)
                : Cs314Trees.start(variable.getInitializer());
        if (declStart < 0 || limit < declStart || limit > source.length()) {
            return -1;
        }
        String name = variable.getName().toString();
        int nameAt = source.lastIndexOf(name, limit - 1);
        if (nameAt < declStart) {
            return -1;
        }
        int cursor = nameAt;
        while (cursor > declStart && Character.isWhitespace(source.charAt(cursor - 1))) {
            cursor--;
        }
        int varStart = cursor - 3;
        if (varStart < declStart || !source.startsWith("var", varStart)) {
            return -1;
        }
        if (varStart > 0 && Character.isJavaIdentifierPart(source.charAt(varStart - 1))) {
            return -1;
        }
        return varStart;
    }

    private static String printVarType(TreePath path, Attributed attributed) {
        if (path == null) {
            return null;
        }
        Element element = attributed.trees.getElement(path);
        if (!(element instanceof VariableElement)) {
            return null;
        }
        return printType(((VariableElement) element).asType(), attributed.unit, 0);
    }

    private static String printType(TypeMirror type, CompilationUnitTree unit, int depth) {
        if (type == null || depth > 16) {
            return null;
        }
        TypeKind kind = type.getKind();
        if (kind == TypeKind.ERROR || kind == TypeKind.NONE || kind == TypeKind.NULL || kind == TypeKind.TYPEVAR) {
            return null;
        }
        if (kind.isPrimitive()) {
            return type.toString();
        }
        if (kind == TypeKind.ARRAY) {
            String component = printType(((ArrayType) type).getComponentType(), unit, depth + 1);
            return component == null ? null : component + "[]";
        }
        if (kind == TypeKind.DECLARED) {
            DeclaredType declared = (DeclaredType) type;
            if (!(declared.asElement() instanceof TypeElement)) {
                return null;
            }
            TypeElement typeElement = (TypeElement) declared.asElement();
            String simple = typeElement.getSimpleName().toString();
            if (simple.isEmpty()) {
                return null;
            }
            StringBuilder builder = new StringBuilder(qualify(typeElement, unit));
            List<? extends TypeMirror> arguments = declared.getTypeArguments();
            if (!arguments.isEmpty()) {
                builder.append('<');
                for (int i = 0; i < arguments.size(); i++) {
                    if (i > 0) {
                        builder.append(", ");
                    }
                    String argument = printTypeArgument(arguments.get(i), unit, depth + 1);
                    if (argument == null) {
                        return null;
                    }
                    builder.append(argument);
                }
                builder.append('>');
            }
            return builder.toString();
        }
        return null;
    }

    private static String printTypeArgument(TypeMirror type, CompilationUnitTree unit, int depth) {
        if (type.getKind() != TypeKind.WILDCARD) {
            return printType(type, unit, depth);
        }
        WildcardType wildcard = (WildcardType) type;
        if (wildcard.getExtendsBound() != null) {
            String bound = printType(wildcard.getExtendsBound(), unit, depth);
            return bound == null ? null : "? extends " + bound;
        }
        if (wildcard.getSuperBound() != null) {
            String bound = printType(wildcard.getSuperBound(), unit, depth);
            return bound == null ? null : "? super " + bound;
        }
        return "?";
    }

    private static String qualify(TypeElement type, CompilationUnitTree unit) {
        String qualified = type.getQualifiedName().toString();
        if (qualified.startsWith("java.lang.") && qualified.indexOf('.', "java.lang.".length()) < 0) {
            return type.getSimpleName().toString();
        }
        for (ImportTree importTree : unit.getImports()) {
            if (!importTree.isStatic()
                    && importTree.getQualifiedIdentifier().toString().equals(qualified)) {
                return nestedSimpleName(type);
            }
        }
        String packageName = packageName(type);
        for (ImportTree importTree : unit.getImports()) {
            if (!importTree.isStatic()
                    && importTree.getQualifiedIdentifier().toString().equals(packageName + ".*")) {
                return nestedSimpleName(type);
            }
        }
        return qualified;
    }

    private static String nestedSimpleName(TypeElement type) {
        List<String> names = new ArrayList<>();
        Element current = type;
        while (current instanceof TypeElement) {
            names.add(0, current.getSimpleName().toString());
            Element enclosing = current.getEnclosingElement();
            if (!(enclosing instanceof TypeElement)) {
                break;
            }
            current = enclosing;
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                builder.append('.');
            }
            builder.append(names.get(i));
        }
        return builder.toString();
    }

    private static String packageName(TypeElement type) {
        Element enclosing = type.getEnclosingElement();
        while (enclosing != null && enclosing.getKind() != ElementKind.PACKAGE) {
            enclosing = enclosing.getEnclosingElement();
        }
        if (enclosing instanceof PackageElement) {
            return ((PackageElement) enclosing).getQualifiedName().toString();
        }
        return "";
    }

    private static Set<String> usedNames(CompilationUnitTree unit) {
        Set<String> names = new LinkedHashSet<>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void unused) {
                names.add(node.getName().toString());
                return super.visitIdentifier(node, unused);
            }
        }.scan(unit, null);
        return names;
    }

    private static boolean isJdkName(String name) {
        return name.equals("java") || name.equals("javax") || name.startsWith("java.") || name.startsWith("javax.");
    }

    private static Attributed attribute(String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return null;
        }
        StandardJavaFileManager fileManager = null;
        try {
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            fileManager =
                    compiler.getStandardFileManager(diagnostics, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8);
            JavaFileObject file =
                    new SimpleJavaFileObject(URI.create("cs314:///Source.java"), JavaFileObject.Kind.SOURCE) {
                        @Override
                        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                            return source;
                        }
                    };
            JavaCompiler.CompilationTask task = compiler.getTask(
                    null,
                    fileManager,
                    diagnostics,
                    Collections.singletonList("-proc:none"),
                    null,
                    Collections.singletonList(file));
            if (!(task instanceof JavacTask)) {
                fileManager.close();
                return null;
            }
            JavacTask javacTask = (JavacTask) task;
            Trees trees = Trees.instance(javacTask);
            CompilationUnitTree parsed = null;
            for (CompilationUnitTree unit : javacTask.parse()) {
                parsed = unit;
            }
            if (!(parsed instanceof JCCompilationUnit)) {
                fileManager.close();
                return null;
            }
            try {
                for (Element ignored : javacTask.analyze()) {
                    // Exhaust attribution. Errors in the student's file are tolerated.
                }
            } catch (RuntimeException ignored) {
                // JDK lookups and any types that did attribute are still usable.
            }
            return new Attributed((JCCompilationUnit) parsed, trees, javacTask.getElements(), fileManager);
        } catch (RuntimeException | IOException | LinkageError e) {
            closeQuietly(fileManager);
            return null;
        }
    }

    private static void closeQuietly(StandardJavaFileManager fileManager) {
        if (fileManager == null) {
            return;
        }
        try {
            fileManager.close();
        } catch (IOException ignored) {
            // The formatter can continue without the compiler.
        }
    }

    private static String applyIfChanged(String source, List<Cs314Trees.Edit> edits) {
        if (edits.isEmpty()) {
            return source;
        }
        List<Cs314Trees.Edit> usable = new ArrayList<>();
        for (Cs314Trees.Edit edit : edits) {
            if (edit != null) {
                usable.add(edit);
            }
        }
        return Cs314Trees.apply(source, usable);
    }

    private static String stripWrappingParens(String text) {
        if (text == null) {
            return null;
        }
        String current = text.trim();
        while (current.length() >= 2 && current.charAt(0) == '(' && current.charAt(current.length() - 1) == ')') {
            int depth = 0;
            int matchedAt = -1;
            for (int i = 0; i < current.length(); i++) {
                char currentChar = current.charAt(i);
                if (currentChar == '(') {
                    depth++;
                } else if (currentChar == ')') {
                    depth--;
                    if (depth == 0) {
                        matchedAt = i;
                        break;
                    }
                }
            }
            if (matchedAt != current.length() - 1) {
                break;
            }
            current = current.substring(1, current.length() - 1).trim();
        }
        return current;
    }

    private static StatementTree unwrapSingle(StatementTree statement) {
        StatementTree current = statement;
        while (current instanceof BlockTree) {
            List<? extends StatementTree> statements = ((BlockTree) current).getStatements();
            if (statements.size() != 1) {
                return current;
            }
            current = statements.get(0);
        }
        return current;
    }

    private static Boolean returnedBoolean(StatementTree statement) {
        if (!(statement instanceof ReturnTree)) {
            return null;
        }
        return Cs314Trees.booleanLiteral(((ReturnTree) statement).getExpression());
    }

    private static BooleanAssignment booleanAssignment(StatementTree statement) {
        if (!(statement instanceof ExpressionStatementTree)) {
            return null;
        }
        ExpressionTree expression = ((ExpressionStatementTree) statement).getExpression();
        if (!(expression instanceof AssignmentTree)) {
            return null;
        }
        AssignmentTree assignment = (AssignmentTree) expression;
        if (!(assignment.getVariable() instanceof IdentifierTree)) {
            return null;
        }
        Boolean value = Cs314Trees.booleanLiteral(assignment.getExpression());
        if (value == null) {
            return null;
        }
        return new BooleanAssignment(
                ((IdentifierTree) assignment.getVariable()).getName().toString(), value);
    }

    private static final class BooleanAssignment {
        final String name;
        final boolean value;

        BooleanAssignment(String name, boolean value) {
            this.name = name;
            this.value = value;
        }
    }

    private static final class Provided {
        final String starId;
        final String statement;
        final String key;

        Provided(String starId, String statement, String key) {
            this.starId = starId;
            this.statement = statement;
            this.key = key;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Provided)) {
                return false;
            }
            return key.equals(((Provided) other).key);
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }
    }

    private static final class Attributed {
        final JCCompilationUnit unit;
        final Trees trees;
        final Elements elements;
        final StandardJavaFileManager fileManager;

        Attributed(JCCompilationUnit unit, Trees trees, Elements elements, StandardJavaFileManager fileManager) {
            this.unit = unit;
            this.trees = trees;
            this.elements = elements;
            this.fileManager = fileManager;
        }

        void close() {
            closeQuietly(fileManager);
        }
    }
}
