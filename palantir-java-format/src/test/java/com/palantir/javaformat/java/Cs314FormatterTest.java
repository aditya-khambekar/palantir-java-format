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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Range;
import com.palantir.javaformat.Utils;
import com.palantir.javaformat.java.JavaFormatterOptions.Style;
import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

public class Cs314FormatterTest {
    private final Formatter formatter = Formatter.createFormatter(
            JavaFormatterOptions.builder().style(Style.CS314).build());

    @Test
    public void styleKeepsPalantirIndentAndUsesOneHundredColumns() {
        JavaFormatterOptions options =
                JavaFormatterOptions.builder().style(Style.CS314).build();
        JavaFormatterOptions palantir =
                JavaFormatterOptions.builder().style(Style.PALANTIR).build();

        assertThat(options.maxLineLength()).isEqualTo(100);
        assertThat(options.indentationMultiplier()).isEqualTo(2);
        assertThat(options.formatJavadoc()).isTrue();
        assertThat(palantir.maxLineLength()).isEqualTo(120);
        assertThat(palantir.formatJavadoc()).isFalse();
    }

    @Test
    public void insertsBracesAndStaysAtFourSpaces() throws Exception {
        String formatted = format("""
            // Course header.
            // CS314F: On
            class Sample {
              // Leaves when the flag is set.
              void run(boolean ready) {
                if (ready)
                  go();
              }

              // Marks the work done.
              void go() {}
            }
            """);

        assertThat(formatted).contains("    void run(boolean ready) {");
        assertThat(formatted).contains("        if (ready) {");
        assertThat(formatted).contains("            go();");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void wrapsLinesAtOneHundredColumns() throws Exception {
        StringBuilder sum = new StringBuilder("1");
        for (int i = 0; i < 40; i++) {
            sum.append(" + 1");
        }
        String formatted = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Adds the ones.
                int total() {
                    return %s;
                }
            }
            """.formatted(sum));

        for (String line : formatted.split("\n", -1)) {
            assertThat(line.length()).isLessThanOrEqualTo(100);
        }
        assertThat(formatted).contains(" + 1");
    }

    @Test
    public void removesPackageStatement() throws Exception {
        String formatted = format("""
            // Course header.
            package demo;

            // CS314F: On
            class Sample {
                // Stores nothing.
                void run() {}
            }
            """);

        assertThat(formatted).doesNotContain("package ");
        assertThat(formatted).contains("class Sample {");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void expandsJdkStarImport() throws Exception {
        String formatted = format("""
            // Course header.
            import java.util.*;

            // CS314F: On
            class Sample {
                // Returns the names.
                List<String> names() {
                    return null;
                }
            }
            """);

        assertThat(formatted).contains("import java.util.List;");
        assertThat(formatted).doesNotContain("import java.util.*;");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void rewritesBooleanZen() throws Exception {
        String formatted = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Chooses the flag.
                boolean choose(boolean value) {
                    if (value == true) return true; else return false;
                }
            }
            """);

        assertThat(formatted).contains("return value;");
        assertThat(formatted).doesNotContain("== true");
        assertThat(formatted).doesNotContain("return true;");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void dropsElseAfterThrow() throws Exception {
        String formatted = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Rejects a negative value.
                int normalize(int value) {
                    if (value < 0) throw new IllegalArgumentException();
                    else value = 0;
                    return value;
                }
            }
            """);

        assertThat(formatted).contains("throw new IllegalArgumentException();");
        assertThat(formatted).contains("value = 0;");
        assertThat(formatted).doesNotContain("else");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void hoistsConstantFieldsAndReportsUnsafeOnes() throws Exception {
        String hoisted = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Sets the count.
                void run() {
                    count = 1;
                }

                private int count;
            }
            """);
        assertThat(hoisted.indexOf("private int count")).isLessThan(hoisted.indexOf("void run"));
        assertThat(diagnostics(hoisted)).isEmpty();

        String unsafe = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Reads the values.
                void run() {
                    values[0] = 1;
                }

                private int[] values = new int[] {0};
            }
            """);
        assertThat(unsafe.indexOf("void run")).isLessThan(unsafe.indexOf("private int[] values"));
        assertThat(diagnostics(unsafe)).contains("field should be declared before methods");
    }

    @Test
    public void insertsDiamondWhenTheTargetTypeIsGeneric() throws Exception {
        String formatted = format("""
            // Course header.
            import java.util.ArrayList;
            import java.util.List;

            // CS314F: On
            class Sample {
                // Builds the names.
                List<String> names() {
                    List<String> items = new ArrayList();
                    return items;
                }
            }
            """);

        assertThat(formatted).contains("new ArrayList<>()");
        assertThat(formatted).doesNotContain("new ArrayList()");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void replacesVarWithAttributedTypes() throws Exception {
        String formatted = format("""
            // Course header.
            import java.util.ArrayList;

            // CS314F: On
            class Sample {
                // Stores the doubled value and the items.
                void run() {
                    int value = 1;
                    var doubled = value * 2;
                    var items = new ArrayList<String>();
                    doubled = items.size();
                }
            }
            """);

        assertThat(formatted).contains("int doubled = value * 2;");
        assertThat(formatted).contains("ArrayList<String> items = new ArrayList<String>();");
        assertThat(formatted).doesNotContain("var ");
        assertThat(diagnostics(formatted)).isEmpty();
    }

    @Test
    public void reportsBreakLengthMagicCommentAndLambda() throws Exception {
        String broken = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Stops immediately.
                void run() {
                    while (true) {
                        break;
                    }
                }
            }
            """);
        assertThat(diagnostics(broken)).contains("break is not allowed");

        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 26; i++) {
            body.append("        int value").append(i).append(" = 0;\n");
        }
        String lengthy =
                format("// Course header.\n// CS314F: On\nclass Sample {\n    // Fills the locals.\n    void run() {\n"
                        + body
                        + "    }\n}\n");
        assertThat(diagnostics(lengthy)).contains("method is longer than 25 lines");
        assertThatThrownBy(() -> formatter.formatSourceAndFixImports(lengthy))
                .isInstanceOf(FormatterException.class)
                .hasMessageContaining("method is longer than 25 lines");

        String magic = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Stores five.
                void run() {
                    int value = 5;
                }
            }
            """);
        assertThat(diagnostics(magic)).contains("magic number 5");

        String uncommented = format("""
            // Course header.
            // CS314F: On
            class Sample {
                void run() {}
            }
            """);
        assertThat(diagnostics(uncommented)).contains("method is missing a comment");

        String lambda = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // Builds a task.
                void run() {
                    Runnable task = () -> System.out.println(1);
                    task.run();
                }
            }
            """);
        assertThat(lambda).contains("->");
        assertThat(diagnostics(lambda)).contains("lambda expressions are not allowed");
    }

    @Test
    public void finalNamesAcceptCamelCaseOrScreamingCase() throws Exception {
        String accepted = format("""
            // Course header.
            // CS314F: On
            class Sample {
                private static final int MAX_SIZE = 1;
                private static final int maxSize = 1;
                private final int limit;
                private final int UPPER_BOUND;

                // Stores both styles.
                void run(final int maxCount, final int MIN_COUNT) {
                    final int localLimit = 1;
                    final int LOCAL_LIMIT = 1;
                    final int i = 1;
                    int plain = 1;
                }
            }
            """);
        assertThat(diagnostics(accepted)).isEmpty();

        String rejected = format("""
            // Course header.
            // CS314F: On
            class Sample {
                private static final int Bad_Name = 1;
                private final int Also_Bad;

                // Stores a bad local.
                void run() {
                    final int Not_Final_Style = 1;
                    int ALSO_BAD = 1;
                }

                enum Shade {
                    red
                }
            }
            """);
        String rejectedDiagnostics = diagnostics(rejected);
        assertThat(rejectedDiagnostics).contains("name should be camelCase or SCREAMING_CASE: Bad_Name");
        assertThat(rejectedDiagnostics).contains("name should be camelCase or SCREAMING_CASE: Also_Bad");
        assertThat(rejectedDiagnostics).contains("name should be camelCase or SCREAMING_CASE: Not_Final_Style");
        assertThat(rejectedDiagnostics).contains("name should be camelCase: ALSO_BAD");
        assertThat(rejectedDiagnostics).doesNotContain("SCREAMING_CASE: ALSO_BAD");
        assertThat(rejectedDiagnostics).contains("constant should be SCREAMING_SNAKE_CASE: red");
    }

    @Test
    public void javaDocAboveTheMarkerDocumentsTheMethod() throws Exception {
        String formatted = format("""
            // Course header.
            class Sample {
                /**
                 * pre: value is non-negative.
                 * post: returns the same value.
                 *
                 * @param value the input
                 * @return the same value
                 */
                // CS314F: On
                public int keep(int value) {
                    return value;
                }

                /**
                 * @param value the input
                 * @return the same value
                 */
                // CS314F: On
                public int passThrough(int value) {
                    return value;
                }
            }
            """);

        assertThat(formatted.indexOf("/**")).isLessThan(formatted.indexOf("CS314F: On"));
        assertThat(formatted.indexOf("CS314F: On")).isLessThan(formatted.indexOf("public int keep"));
        assertThat(diagnostics(formatted)).isEmpty();

        String markerOnly = format("""
            // Course header.
            // CS314F: On
            class Sample {
                // CS314F: On
                void run() {}
            }
            """);
        assertThat(diagnostics(markerOnly)).contains("method is missing a comment");
    }

    @Test
    public void partialRangeDoesNotRewrite() throws Exception {
        String input = """
            package demo;

            class Sample {
                void run() {
                    if (ready)
                        go();
                }

                void go() {}
            }
            """;
        String formatted = Utils.applyReplacements(
                input, formatter.getFormatReplacements(input, ImmutableList.of(Range.closedOpen(40, 80))));

        assertThat(formatted).contains("package demo;");
        assertThat(formatted).contains("if (ready)");
    }

    @Test
    public void palantirStyleDoesNotApplyHygieneRewrites() throws Exception {
        Formatter palantir = Formatter.createFormatter(
                JavaFormatterOptions.builder().style(Style.PALANTIR).build());
        String input = """
            package demo;

            class Sample {
                void run() {
                    if (ready)
                        go();
                }
            }
            """;

        assertThat(palantir.formatSourceAndFixImports(input)).contains("package demo;");
        assertThat(palantir.checkCs314(input)).isEmpty();
    }

    @Test
    public void formatsTheBootstrapSample() throws Exception {
        Path input = Path.of("../palantir-java-format-jdk-bootstrap/src/test/resources/format.input");
        Path output = Path.of("../palantir-java-format-jdk-bootstrap/src/test/resources/format.output");
        String formatted = format(Files.readString(input));
        assertThat(Files.readString(output)).isEqualTo(formatted);
    }

    @Test
    public void commandLineExitsNonZeroWhenDiagnosticsRemain() throws Exception {
        String input = """
            // Course header.
            // CS314F: On
            class Sample {
                // Stops immediately.
                void run() {
                    while (true) {
                        break;
                    }
                }
            }
            """;
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        Main main = new Main(
                new PrintWriter(out, true),
                new PrintWriter(err, true),
                new ByteArrayInputStream(input.getBytes(UTF_8)));

        assertThat(main.format("--palantir", "-")).isEqualTo(1);
        assertThat(err.toString()).contains("break is not allowed");
        assertThat(out.toString()).contains("break;");

        String clean = """
            // Course header.
            // CS314F: On
            class Sample {
                // Does nothing.
                void run() {}
            }
            """;
        StringWriter cleanOut = new StringWriter();
        StringWriter cleanErr = new StringWriter();
        Main cleanMain = new Main(
                new PrintWriter(cleanOut, true),
                new PrintWriter(cleanErr, true),
                new ByteArrayInputStream(clean.getBytes(UTF_8)));
        assertThat(cleanMain.format("--palantir", "-")).isEqualTo(0);
        assertThat(cleanErr.toString()).isEmpty();
    }

    @Test
    public void hygieneAppliesOnlyToTheMarkedConstruct() throws Exception {
        String statements = format("""
            // Course header.
            class Holder {
                // Stores the values.
                void run() {
                    // CS314F: On
                    int value = 5;
                    int other = 5;
                    /* CS314F: On */
                    for (int i = 0; i < 5; i++) {
                        break;
                    }
                    int afterLoop = 5;
                }
            }
            """);
        String statementDiagnostics = diagnostics(statements);
        assertThat(statements).contains("for (int i = 0; i < 5; i++) {");
        assertThat(hasDiagnostic(statementDiagnostics, lineNumber(statements, "int value = 5;"), "magic number 5"))
                .isTrue();
        assertThat(hasDiagnostic(statementDiagnostics, lineNumber(statements, "int other = 5;"), "magic number 5"))
                .isFalse();
        assertThat(hasDiagnostic(
                        statementDiagnostics, lineNumber(statements, "for (int i = 0; i < 5; i++)"), "magic number 5"))
                .isTrue();
        assertThat(occurrences(statementDiagnostics, "break is not allowed")).isEqualTo(1);
        assertThat(hasDiagnostic(statementDiagnostics, lineNumber(statements, "int afterLoop = 5;"), "magic number 5"))
                .isFalse();

        String control = format("""
            // Course header.
            class Holder {
                // Runs both loops.
                void run(boolean ready) {
                    // CS314F: On
                    if (ready)
                        break;
                    while (true)
                        break;
                }
            }
            """);
        assertThat(control).contains("if (ready) {");
        assertThat(control).contains("while (true) {");
        String controlDiagnostics = diagnostics(control);
        assertThat(occurrences(controlDiagnostics, "break is not allowed")).isEqualTo(1);
        assertThat(hasDiagnostic(controlDiagnostics, lineNumber(control, "break;"), "break is not allowed"))
                .isTrue();
        assertThat(hasDiagnostic(
                        controlDiagnostics,
                        lineNumberAt(control, control.lastIndexOf("break;")),
                        "break is not allowed"))
                .isFalse();

        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 26; i++) {
            body.append("        int value").append(i).append(" = 0;\n");
        }
        String methods = format("// Course header.\nclass Holder {\n"
                + "    // CS314F: On\n"
                + "    // Fills the checked locals.\n"
                + "    void checked() {\n"
                + body
                + "    }\n\n"
                + "    // Fills the skipped locals.\n"
                + "    void skipped() {\n"
                + body
                + "    }\n}\n");
        assertThat(occurrences(diagnostics(methods), "method is longer than 25 lines"))
                .isEqualTo(1);
        assertThat(hasDiagnostic(
                        diagnostics(methods), lineNumber(methods, "void checked()"), "method is longer than 25 lines"))
                .isTrue();

        String classes = format("""
            // Course header.
            // CS314F: On
            class Checked {
                void run() {
                    while (true) {
                        break;
                    }
                }
            }

            class Skipped {
                void run() {
                    while (true) {
                        break;
                    }
                }
            }
            """);
        assertThat(occurrences(diagnostics(classes), "break is not allowed")).isEqualTo(1);
        int checkedBreak = classes.indexOf("break;");
        assertThat(hasDiagnostic(diagnostics(classes), lineNumberAt(classes, checkedBreak), "break is not allowed"))
                .isTrue();
        assertThat(hasDiagnostic(
                        diagnostics(classes),
                        lineNumberAt(classes, classes.lastIndexOf("break;")),
                        "break is not allowed"))
                .isFalse();

        String separated = format("""
            // Course header.
            class Holder {
                // Stores the values.
                void run() {
                    // CS314F: On
                    int value = 1;
                    int other = 5;
                }
            }
            """);
        assertThat(diagnostics(separated)).doesNotContain("magic number 5");

        formatter.formatSourceAndFixImports("""
            // Course header.
            class Holder {
                // Stores five.
                void run() {
                    int value = 5;
                }
            }
            """);
        assertThatThrownBy(() -> formatter.formatSourceAndFixImports("""
            // Course header.
            class Holder {
                // Stores five.
                void run() {
                    // CS314F: On
                    int value = 5;
                }
            }
            """))
                .isInstanceOf(FormatterException.class)
                .hasMessageContaining("magic number 5");
    }

    private static int occurrences(String text, String needle) {
        int found = 0;
        int from = 0;
        while (from <= text.length()) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
        return found;
    }

    private static boolean hasDiagnostic(String diagnostics, int line, String message) {
        String exact = line + ": " + message;
        for (String entry : diagnostics.split("\n", -1)) {
            if (entry.equals(exact)) {
                return true;
            }
        }
        return false;
    }

    private static int lineNumber(String source, String snippet) {
        return lineNumberAt(source, source.indexOf(snippet));
    }

    private static int lineNumberAt(String source, int index) {
        int line = 1;
        for (int i = 0; i < index; i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private String format(String input) throws FormatterException {
        String once = formatter.formatSourceFixingImports(input);
        String twice = formatter.formatSourceFixingImports(once);
        assertThat(twice).isEqualTo(once);
        return once;
    }

    private String diagnostics(String source) {
        StringBuilder builder = new StringBuilder();
        for (Cs314Diagnostic diagnostic : formatter.checkCs314(source)) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(diagnostic.toString());
        }
        return builder.toString();
    }
}
