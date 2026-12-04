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

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.PrimitiveTypeTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.tools.javac.tree.JCTree.JCCompilationUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import javax.lang.model.element.Modifier;
import javax.lang.model.type.TypeKind;

/** Structural CS 314 checks. These report violations; they do not rewrite source. */
final class Cs314Checker {
    private static final Pattern UPPER_CAMEL = Pattern.compile("[A-Z][A-Za-z0-9]*");
    private static final Pattern CAMEL = Pattern.compile("[a-z][A-Za-z0-9]*");
    private static final Pattern SCREAMING = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");
    private static final Pattern PRE = Pattern.compile("\\bpre\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern POST = Pattern.compile("\\bpost\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PARAM = Pattern.compile("@param\\b");
    private static final Pattern TODO = Pattern.compile("\\b(TODO|FIXME)\\b", Pattern.CASE_INSENSITIVE);
    private static final String CHECK_MARKER = "CS314F: On";
    private static final Set<String> ONE_LETTER = ImmutableSet.of("i", "j", "k", "r", "c", "x", "y");
    private static final Set<String> BAD_CATCH = ImmutableSet.of(
            "ArrayIndexOutOfBoundsException",
            "NullPointerException",
            "ClassCastException",
            "NumberFormatException",
            "RuntimeException");

    private Cs314Checker() {}

    static ImmutableList<Cs314Diagnostic> check(String source) {
        JCCompilationUnit unit = Cs314Trees.parseOrNull(source);
        if (unit == null) {
            return ImmutableList.of(Cs314Diagnostic.create("could not parse source"));
        }
        int[][] checked = checkedSpans(source, unit);
        List<Cs314Diagnostic> diagnostics = new ArrayList<>();
        int headerAt = 0;
        while (headerAt < source.length() && Character.isWhitespace(source.charAt(headerAt))) {
            headerAt++;
        }
        if (isChecked(checked, headerAt) && !hasFileHeader(source)) {
            diagnostics.add(Cs314Diagnostic.create(1, "file is missing a header comment"));
        }
        scanComments(source, diagnostics, checked);
        new Visitor(source, unit, diagnostics, checked).scan(unit, null);
        return ImmutableList.copyOf(diagnostics);
    }

    /**
     * A {@code CS314F: On} comment checks the next class, method, or statement, through the end of that construct.
     * Everywhere else, hygiene findings stay off. Formatting is unchanged.
     */
    private static int[][] checkedSpans(String source, JCCompilationUnit unit) {
        List<Integer> commentEnds = checkedCommentEnds(source);
        if (commentEnds.isEmpty()) {
            return new int[0][];
        }
        List<Tree> candidates = new ArrayList<>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void unused) {
                if (tree instanceof StatementTree || tree instanceof MethodTree) {
                    candidates.add(tree);
                }
                return super.scan(tree, null);
            }
        }.scan(unit, null);

        List<int[]> spans = new ArrayList<>();
        for (int commentEnd : commentEnds) {
            Tree match = null;
            int matchStart = Integer.MAX_VALUE;
            int matchEnd = -1;
            for (Tree candidate : candidates) {
                int start = Cs314Trees.start(candidate);
                int end = Cs314Trees.end(candidate, unit);
                if (start < commentEnd || end <= start || !onlyCommentsAndWhitespace(source, commentEnd, start)) {
                    continue;
                }
                if (start < matchStart || (start == matchStart && end > matchEnd)) {
                    match = candidate;
                    matchStart = start;
                    matchEnd = end;
                }
            }
            if (match != null) {
                spans.add(new int[] {commentEnd, matchEnd});
            }
        }
        return spans.toArray(new int[spans.size()][]);
    }

    private static List<Integer> checkedCommentEnds(String source) {
        List<Integer> ends = new ArrayList<>();
        int index = 0;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (current == '"' || current == '\'') {
                index = skipLiteral(source, index);
                continue;
            }
            if (current == '/' && index + 1 < source.length() && source.charAt(index + 1) == '/') {
                int end = source.indexOf('\n', index);
                if (end < 0) {
                    end = source.length();
                }
                if (source.substring(index + 2, end).contains(CHECK_MARKER)) {
                    ends.add(end);
                }
                index = end;
                continue;
            }
            if (current == '/' && index + 1 < source.length() && source.charAt(index + 1) == '*') {
                int end = source.indexOf("*/", index + 2);
                if (end < 0) {
                    end = source.length();
                } else {
                    end += 2;
                }
                if (source.substring(index + 2, end).contains(CHECK_MARKER)) {
                    ends.add(end);
                }
                index = end;
                continue;
            }
            index++;
        }
        return ends;
    }

    private static boolean onlyCommentsAndWhitespace(String source, int from, int to) {
        int index = from;
        while (index < to) {
            char current = source.charAt(index);
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (current == '/' && index + 1 < to && source.charAt(index + 1) == '/') {
                int end = source.indexOf('\n', index);
                if (end < 0 || end > to) {
                    return end < 0 || end == to;
                }
                index = end;
                continue;
            }
            if (current == '/' && index + 1 < to && source.charAt(index + 1) == '*') {
                int end = source.indexOf("*/", index + 2);
                if (end < 0) {
                    return false;
                }
                end += 2;
                if (end > to) {
                    return false;
                }
                index = end;
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isChecked(int[][] spans, int offset) {
        for (int[] span : spans) {
            if (offset >= span[0] && offset < span[1]) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFileHeader(String source) {
        int index = 0;
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
            index++;
        }
        return source.startsWith("//", index) || source.startsWith("/*", index);
    }

    private static void scanComments(String source, List<Cs314Diagnostic> diagnostics, int[][] checked) {
        int line = 1;
        int lineStart = 0;
        int index = 0;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (current == '\n') {
                line++;
                index++;
                lineStart = index;
                continue;
            }
            if (current == '"' || current == '\'') {
                index = skipLiteral(source, index);
                continue;
            }
            if (current == '/' && index + 1 < source.length() && source.charAt(index + 1) == '/') {
                int end = source.indexOf('\n', index);
                if (end < 0) {
                    end = source.length();
                }
                String text = source.substring(index, end);
                if (end - lineStart > 100 && isChecked(checked, lineStart)) {
                    diagnostics.add(Cs314Diagnostic.create(line, "line comment exceeds 100 characters"));
                }
                checkCommentBody(text.substring(2), line, index, diagnostics, checked);
                index = end;
                continue;
            }
            if (current == '/' && index + 1 < source.length() && source.charAt(index + 1) == '*') {
                int startLine = line;
                int end = source.indexOf("*/", index + 2);
                if (end < 0) {
                    end = source.length();
                } else {
                    end += 2;
                }
                String text = source.substring(index, end);
                checkCommentBody(text, startLine, index, diagnostics, checked);
                for (int cursor = index; cursor < end; cursor++) {
                    if (source.charAt(cursor) == '\n') {
                        line++;
                    }
                }
                index = end;
                continue;
            }
            if (!source.substring(lineStart, Math.min(source.length(), index + 1))
                            .trim()
                            .startsWith("import")
                    && current == 'j'
                    && source.startsWith("java.util.concurrent", index)) {
                if (isChecked(checked, index)) {
                    diagnostics.add(
                            Cs314Diagnostic.create(line, "fully qualified java.util.concurrent type is not allowed"));
                }
                index += "java.util.concurrent".length();
                continue;
            }
            index++;
        }
    }

    private static void checkCommentBody(
            String body, int line, int offset, List<Cs314Diagnostic> diagnostics, int[][] checked) {
        if (!isChecked(checked, offset)) {
            return;
        }
        if (TODO.matcher(body).find()) {
            diagnostics.add(Cs314Diagnostic.create(line, "TODO comments are not allowed"));
        }
        String[] parts = body.split("\n", -1);
        for (int i = 0; i < parts.length; i++) {
            String text = parts[i].replace("/*", "")
                    .replace("*/", "")
                    .replaceFirst("^\\s*\\*+", "")
                    .replaceFirst("^//", "")
                    .trim();
            if (isAllCaps(text)) {
                diagnostics.add(Cs314Diagnostic.create(line + i, "comment is written in all capital letters"));
            }
        }
    }

    private static boolean isAllCaps(String text) {
        if (text.indexOf(' ') < 0) {
            return false;
        }
        boolean letter = false;
        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            if (Character.isLetter(current)) {
                letter = true;
                if (Character.isLowerCase(current)) {
                    return false;
                }
            }
        }
        return letter;
    }

    private static int skipLiteral(String source, int index) {
        char quote = source.charAt(index);
        if (quote == '"'
                && index + 2 < source.length()
                && source.charAt(index + 1) == '"'
                && source.charAt(index + 2) == '"') {
            index += 3;
            while (index + 2 < source.length()) {
                if (source.charAt(index) == '"' && source.charAt(index + 1) == '"' && source.charAt(index + 2) == '"') {
                    return index + 3;
                }
                if (source.charAt(index) == '\n') {
                    // The caller tracks newlines only in the main loop, so stop at a line break and let it recount.
                    return index;
                }
                index++;
            }
            return source.length();
        }
        index++;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (current == '\\') {
                index = Math.min(source.length(), index + 2);
                continue;
            }
            index++;
            if (current == quote || current == '\n') {
                return current == '\n' ? index - 1 : index;
            }
        }
        return source.length();
    }

    private static final class Visitor extends TreePathScanner<Void, Void> {
        private final String source;
        private final JCCompilationUnit unit;
        private final List<Cs314Diagnostic> diagnostics;
        private final int[][] checked;
        private final Deque<Boolean> voidMethods = new ArrayDeque<>();

        private Visitor(String source, JCCompilationUnit unit, List<Cs314Diagnostic> diagnostics, int[][] checked) {
            this.source = source;
            this.unit = unit;
            this.diagnostics = diagnostics;
            this.checked = checked;
        }

        @Override
        public Void visitClass(ClassTree node, Void unused) {
            String name = node.getSimpleName().toString();
            if (!name.isEmpty() && !UPPER_CAMEL.matcher(name).matches()) {
                diag(node, "name should be UpperCamelCase: " + name);
            }
            boolean barrier = false;
            for (Tree member : node.getMembers()) {
                if (member instanceof MethodTree || member instanceof BlockTree || member instanceof ClassTree) {
                    barrier = true;
                } else if (barrier && Cs314Trees.isMovableField(member)) {
                    diag(member, "field should be declared before methods");
                }
            }
            return super.visitClass(node, null);
        }

        @Override
        public Void visitImport(ImportTree node, Void unused) {
            String id = node.getQualifiedIdentifier().toString();
            boolean star = id.endsWith(".*");
            String target = star ? id.substring(0, id.length() - 2) : id;
            if (star) {
                diag(node, "wildcard imports are not allowed");
            }
            if (target.startsWith("java.util.concurrent")) {
                diag(node, "java.util.concurrent is not allowed");
            }
            if (target.equals("java.util.stream")
                    || target.startsWith("java.util.stream.")
                    || target.equals("java.util.function")
                    || target.startsWith("java.util.function.")) {
                diag(node, "streams and functional types are not allowed");
            }
            if (!isJdkName(target)) {
                diag(node, "import is not from the Java standard library");
            }
            return super.visitImport(node, null);
        }

        @Override
        public Void visitMethod(MethodTree node, Void unused) {
            boolean isVoid = isVoid(node);
            voidMethods.push(isVoid);
            if (node.getReturnType() != null) {
                String name = node.getName().toString();
                if (!name.isEmpty() && !CAMEL.matcher(name).matches()) {
                    diag(node, "name should be camelCase: " + name);
                }
            }
            checkComment(node);
            checkLength(node);
            super.visitMethod(node, null);
            voidMethods.pop();
            return null;
        }

        @Override
        public Void visitVariable(VariableTree node, Void unused) {
            if (Cs314Trees.isVar(node)) {
                diag(node, "var is not allowed");
            }
            checkField(node);
            checkVariableName(node);
            return super.visitVariable(node, null);
        }

        @Override
        public Void visitLiteral(LiteralTree node, Void unused) {
            if (node.getKind() == Tree.Kind.INT_LITERAL && node.getValue() instanceof Integer) {
                int value = ((Integer) node.getValue()).intValue();
                TreePath parent = getCurrentPath().getParentPath();
                if (parent != null && parent.getLeaf() instanceof UnaryTree) {
                    UnaryTree unary = (UnaryTree) parent.getLeaf();
                    if (unary.getKind() == Tree.Kind.UNARY_MINUS
                            && unary.getExpression() instanceof LiteralTree
                            && Cs314Trees.start(unary.getExpression()) == Cs314Trees.start(node)) {
                        value = -value;
                    }
                }
                if (value != -1 && value != 0 && value != 1 && value != 2 && !inFinalInitializer(node)) {
                    diag(node, "magic number " + value);
                }
            }
            return super.visitLiteral(node, null);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
            diag(node, "lambda expressions are not allowed");
            voidMethods.push(false);
            super.visitLambdaExpression(node, null);
            voidMethods.pop();
            return null;
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void unused) {
            diag(node, "method references are not allowed");
            return super.visitMemberReference(node, null);
        }

        @Override
        public Void visitBreak(BreakTree node, Void unused) {
            diag(node, "break is not allowed");
            return super.visitBreak(node, null);
        }

        @Override
        public Void visitContinue(ContinueTree node, Void unused) {
            diag(node, "continue is not allowed");
            return super.visitContinue(node, null);
        }

        @Override
        public Void visitReturn(ReturnTree node, Void unused) {
            if (!voidMethods.isEmpty() && voidMethods.peek()) {
                diag(node, "return is not allowed in a void method");
            }
            return super.visitReturn(node, null);
        }

        @Override
        public Void visitTypeCast(TypeCastTree node, Void unused) {
            if (node.getType() instanceof ParameterizedTypeTree) {
                diag(node, "cast to a parameterized type is not allowed");
            }
            return super.visitTypeCast(node, null);
        }

        @Override
        public Void visitCatch(CatchTree node, Void unused) {
            if (onlyBadCatch(node.getParameter().getType())) {
                diag(node, "catch block handles an avoidable runtime exception");
            }
            return super.visitCatch(node, null);
        }

        private void checkField(VariableTree node) {
            TreePath parent = getCurrentPath().getParentPath();
            if (parent == null || !(parent.getLeaf() instanceof ClassTree)) {
                return;
            }
            if (Cs314Trees.isEnumConstant(node) || Cs314Trees.isGeneratedMember(node) || inInterface()) {
                return;
            }
            Set<Modifier> flags = node.getModifiers().getFlags();
            boolean isStatic = flags.contains(Modifier.STATIC);
            boolean isFinal = flags.contains(Modifier.FINAL);
            if (!isStatic && node.getInitializer() != null) {
                diag(node, "instance fields should be initialized in the constructor");
            }
            if (isStatic && !isFinal) {
                diag(node, "static fields should be final");
            }
            if (!flags.contains(Modifier.PRIVATE) && !enclosingNameEndsWithNode()) {
                diag(node, "field should be private");
            }
        }

        private void checkVariableName(VariableTree node) {
            if (Cs314Trees.isGeneratedMember(node)) {
                return;
            }
            String name = node.getName().toString();
            if (name.isEmpty()) {
                return;
            }
            if (Cs314Trees.isEnumConstant(node)) {
                if (!SCREAMING.matcher(name).matches()) {
                    diag(node, "constant should be SCREAMING_SNAKE_CASE: " + name);
                }
                return;
            }
            Set<Modifier> flags = node.getModifiers().getFlags();
            boolean isFinal = flags.contains(Modifier.FINAL);
            if (isFinal && SCREAMING.matcher(name).matches()) {
                return;
            }
            TreePath parent = getCurrentPath().getParentPath();
            if (name.length() == 1) {
                boolean catchParameter = parent != null && parent.getLeaf() instanceof CatchTree;
                if (!(ONE_LETTER.contains(name) || (catchParameter && name.equals("e")))) {
                    diag(node, "one-letter name is not allowed: " + name);
                }
                return;
            }
            if (CAMEL.matcher(name).matches()) {
                return;
            }
            diag(
                    node,
                    isFinal
                            ? "name should be camelCase or SCREAMING_CASE: " + name
                            : "name should be camelCase: " + name);
        }

        private void checkComment(MethodTree method) {
            int position = Cs314Trees.start(method);
            String comment = commentAbove(position);
            if (comment == null) {
                diag(method, "method is missing a comment");
                return;
            }
            if (!isPublic(method)) {
                return;
            }
            boolean prePost =
                    PRE.matcher(comment).find() && POST.matcher(comment).find();
            int paramTags = 0;
            Matcher matcher = PARAM.matcher(comment);
            while (matcher.find()) {
                paramTags++;
            }
            boolean returnsValue = method.getReturnType() != null && !isVoid(method);
            boolean javadoc =
                    paramTags >= method.getParameters().size() && (!returnsValue || comment.contains("@return"));
            if (!prePost && !javadoc) {
                diag(method, "public method comment must document parameters and result");
            }
        }

        private void checkLength(MethodTree method) {
            BlockTree body = method.getBody();
            if (body == null) {
                return;
            }
            String text = Cs314Trees.slice(source, body, unit);
            if (text == null) {
                return;
            }
            int codeLines = 0;
            boolean[] inBlock = new boolean[] {false};
            String[] lines = text.split("\n", -1);
            for (String line : lines) {
                String code = stripComment(line, inBlock).trim();
                if (code.isEmpty() || code.equals("{") || code.equals("}")) {
                    continue;
                }
                codeLines++;
            }
            if (codeLines > 25) {
                diag(method, "method is longer than 25 lines");
            }
        }

        private boolean inFinalInitializer(Tree leaf) {
            TreePath path = getCurrentPath();
            while (path != null) {
                if (path.getLeaf() instanceof VariableTree) {
                    VariableTree variable = (VariableTree) path.getLeaf();
                    int literal = Cs314Trees.start(leaf);
                    int initStart = Cs314Trees.start(variable.getInitializer());
                    int initEnd =
                            variable.getInitializer() == null ? -1 : Cs314Trees.end(variable.getInitializer(), unit);
                    return variable.getModifiers().getFlags().contains(Modifier.FINAL)
                            && literal >= initStart
                            && initEnd >= 0
                            && literal < initEnd;
                }
                path = path.getParentPath();
            }
            return false;
        }

        private boolean isPublic(MethodTree method) {
            if (method.getModifiers().getFlags().contains(Modifier.PUBLIC)) {
                return true;
            }
            TreePath parent = getCurrentPath().getParentPath();
            if (parent == null || !(parent.getLeaf() instanceof ClassTree)) {
                return false;
            }
            Tree.Kind kind = parent.getLeaf().getKind();
            return kind == Tree.Kind.INTERFACE || kind == Tree.Kind.ANNOTATION_TYPE;
        }

        private boolean inInterface() {
            TreePath path = getCurrentPath();
            while (path != null) {
                if (path.getLeaf() instanceof ClassTree) {
                    Tree.Kind kind = path.getLeaf().getKind();
                    return kind == Tree.Kind.INTERFACE || kind == Tree.Kind.ANNOTATION_TYPE;
                }
                path = path.getParentPath();
            }
            return false;
        }

        private boolean enclosingNameEndsWithNode() {
            TreePath parent = getCurrentPath().getParentPath();
            return parent != null
                    && parent.getLeaf() instanceof ClassTree
                    && ((ClassTree) parent.getLeaf()).getSimpleName().toString().endsWith("Node");
        }

        private boolean onlyBadCatch(Tree type) {
            if (type instanceof UnionTypeTree) {
                for (Tree alternative : ((UnionTypeTree) type).getTypeAlternatives()) {
                    if (!onlyBadCatch(alternative)) {
                        return false;
                    }
                }
                return true;
            }
            if (type instanceof ParameterizedTypeTree) {
                return onlyBadCatch(((ParameterizedTypeTree) type).getType());
            }
            return BAD_CATCH.contains(simpleName(type));
        }

        private static String simpleName(Tree type) {
            if (type instanceof IdentifierTree) {
                return ((IdentifierTree) type).getName().toString();
            }
            if (type instanceof MemberSelectTree) {
                return ((MemberSelectTree) type).getIdentifier().toString();
            }
            return "";
        }

        @Nullable
        private String commentAbove(int position) {
            if (position <= 0 || position > source.length()) {
                return null;
            }
            int index = position;
            while (true) {
                while (index > 0 && Character.isWhitespace(source.charAt(index - 1))) {
                    index--;
                }
                int markerStart = markerCommentStart(index);
                if (markerStart < 0) {
                    break;
                }
                index = markerStart;
            }
            if (index == 0) {
                return null;
            }
            if (index >= 2 && source.charAt(index - 1) == '/' && source.charAt(index - 2) == '*') {
                int open = source.lastIndexOf("/*", index - 2);
                if (open < 0) {
                    return null;
                }
                return source.substring(open, index);
            }
            int lineStart = source.lastIndexOf('\n', index - 1);
            lineStart = lineStart < 0 ? 0 : lineStart + 1;
            if (!source.substring(lineStart, index).trim().startsWith("//")) {
                return null;
            }
            while (lineStart > 0) {
                int previousEnd = lineStart - 1;
                int previousStart = source.lastIndexOf('\n', previousEnd - 1);
                previousStart = previousStart < 0 ? 0 : previousStart + 1;
                if (!source.substring(previousStart, previousEnd).trim().startsWith("//")) {
                    break;
                }
                lineStart = previousStart;
            }
            return source.substring(lineStart, index);
        }

        /** Start of a comment that is only {@code CS314F: On}, or -1 when the comment is documentation. */
        private int markerCommentStart(int index) {
            if (index < 2) {
                return -1;
            }
            if (source.charAt(index - 1) == '/' && source.charAt(index - 2) == '*') {
                int open = source.lastIndexOf("/*", index - 2);
                if (open >= 0 && isOnlyMarker(source.substring(open + 2, index - 2))) {
                    return open;
                }
                return -1;
            }
            int lineStart = source.lastIndexOf('\n', index - 1);
            lineStart = lineStart < 0 ? 0 : lineStart + 1;
            String line = source.substring(lineStart, index).trim();
            if (line.startsWith("//") && isOnlyMarker(line.substring(2))) {
                return lineStart;
            }
            return -1;
        }

        private static boolean isOnlyMarker(String body) {
            return body.contains(CHECK_MARKER)
                    && body.replace(CHECK_MARKER, "")
                            .replace("*", "")
                            .replace("/", "")
                            .trim()
                            .isEmpty();
        }

        private static boolean isVoid(MethodTree method) {
            return method.getReturnType() instanceof PrimitiveTypeTree
                    && ((PrimitiveTypeTree) method.getReturnType()).getPrimitiveTypeKind() == TypeKind.VOID;
        }

        private static String stripComment(String line, boolean[] inBlock) {
            StringBuilder code = new StringBuilder();
            int index = 0;
            while (index < line.length()) {
                if (inBlock[0]) {
                    int end = line.indexOf("*/", index);
                    if (end < 0) {
                        return code.toString();
                    }
                    index = end + 2;
                    inBlock[0] = false;
                    continue;
                }
                if (index + 1 < line.length() && line.charAt(index) == '/' && line.charAt(index + 1) == '/') {
                    break;
                }
                if (index + 1 < line.length() && line.charAt(index) == '/' && line.charAt(index + 1) == '*') {
                    inBlock[0] = true;
                    index += 2;
                    continue;
                }
                code.append(line.charAt(index));
                index++;
            }
            return code.toString();
        }

        private void diag(Tree tree, String message) {
            int start = Cs314Trees.start(tree);
            if (!isChecked(checked, start)) {
                return;
            }
            diagnostics.add(Cs314Diagnostic.create(Cs314Trees.line(unit, start), message));
        }
    }

    private static boolean isJdkName(String name) {
        return name.equals("java") || name.equals("javax") || name.startsWith("java.") || name.startsWith("javax.");
    }
}
