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
import java.util.Map;
import java.util.Optional;

/** Storage of the authorization server's documents. Every method throws when the backend cannot answer. */
public interface OAuthStore {

    /**
     * Writes a document only if none has the id yet; atomic across nodes.
     *
     * @return false if a document with the id exists
     */
    boolean create(String id, Map<String, Object> source);

    /** Writes a document, replacing any with the same id. */
    void put(String id, Map<String, Object> source);

    Optional<Map<String, Object>> get(String id);

    void delete(String id);

    /** Returns the documents whose fields equal all of {@code terms}, oldest first. */
    List<Map<String, Object>> find(Map<String, Object> terms, int size);

    long count(Map<String, Object> terms);

    /** Deletes the documents that match {@code terms} and whose {@code field} is less than {@code value}. */
    void deleteOlder(Map<String, Object> terms, String field, long value);
}
