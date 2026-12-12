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
package org.codelibs.fess.plugin.webapp.mcp.oauth;

import java.util.List;

/**
 * The user a grant belongs to, as they were when they approved it.
 *
 * @param type {@code local} for a user of the user index, otherwise the kind of the identity provider's user
 * @param id the user name
 * @param permissions the permissions searches run with
 * @param local the stored user document, for a local user only
 */
public record OAuthUser(String type, String id, List<String> permissions, LocalUser local) {

    public static final String TYPE_LOCAL = "local";

    /**
     * Tests whether this is a user of the user index.
     *
     * @return true for a local user
     */
    public boolean isLocal() {
        return TYPE_LOCAL.equals(type);
    }

    /**
     * The parts of a local user's document whose change ends a grant.
     *
     * @param docId the document id
     * @param passwordChangedAt epoch milliseconds, 0 if never
     * @param roles the role names, sorted
     * @param groups the group names, sorted
     */
    public record LocalUser(String docId, long passwordChangedAt, List<String> roles, List<String> groups) {
        /** Compares names the way Fess does: order, blanks and duplicates do not matter. */
        public LocalUser {
            roles = names(roles);
            groups = names(groups);
        }

        private static List<String> names(final List<String> values) {
            return values == null ? List.of() : values.stream().filter(v -> v != null && !v.isBlank()).distinct().sorted().toList();
        }
    }
}
