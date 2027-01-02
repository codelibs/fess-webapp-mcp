/*
 * Copyright 2012-2025 CodeLibs Project and the Others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package org.codelibs.fess.plugin.webapp.mcp;

/**
 * Names the innermost cause of a failure for a one-line log message, as Fess's own API does. The class
 * belongs to it: the message of an unknown host, for one, is nothing but the host name.
 */
public final class RootCause {

    /** How many levels of a cause chain are followed, which also ends a chain that loops. */
    private static final int MAX_DEPTH = 10;

    private RootCause() {
        // static only
    }

    /**
     * Returns the innermost cause as {@code <class>: <message>}.
     *
     * @param failure the failure
     * @return the description of its innermost cause, or of the failure itself when it has none
     */
    public static String describe(final Throwable failure) {
        Throwable root = failure;
        for (int depth = 0; depth < MAX_DEPTH && root.getCause() != null && root.getCause() != root; depth++) {
            root = root.getCause();
        }
        return root.toString();
    }
}
