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

/** A CS 314 hygiene finding that the formatter cannot fix by itself. */
final class Cs314Diagnostic {
    private final int line;
    private final String message;

    private Cs314Diagnostic(int line, String message) {
        this.line = line;
        this.message = message;
    }

    static Cs314Diagnostic create(String message) {
        return new Cs314Diagnostic(-1, message);
    }

    static Cs314Diagnostic create(int line, String message) {
        return new Cs314Diagnostic(line, message);
    }

    int line() {
        return line;
    }

    String message() {
        return message;
    }

    @Override
    public String toString() {
        if (line > 0) {
            return line + ": " + message;
        }
        return message;
    }
}
