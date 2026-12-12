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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An {@link OAuthStore} for tests. */
public class InMemoryOAuthStore implements OAuthStore {

    public final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();

    public RuntimeException failure;

    private void check() {
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public boolean create(final String id, final Map<String, Object> source) {
        check();
        return docs.putIfAbsent(id, new LinkedHashMap<>(source)) == null;
    }

    @Override
    public void put(final String id, final Map<String, Object> source) {
        check();
        docs.put(id, new LinkedHashMap<>(source));
    }

    @Override
    public Optional<Map<String, Object>> get(final String id) {
        check();
        return Optional.ofNullable(docs.get(id));
    }

    @Override
    public void delete(final String id) {
        check();
        docs.remove(id);
    }

    @Override
    public List<Map<String, Object>> find(final Map<String, Object> terms, final int size) {
        check();
        return new ArrayList<>(docs.values()
                .stream()
                .filter(d -> matches(d, terms))
                .sorted(Comparator.comparingLong(d -> number(d, "created_at")))
                .limit(size)
                .toList());
    }

    @Override
    public List<Map<String, Object>> findNewest(final Map<String, Object> terms, final int size) {
        check();
        return new ArrayList<>(docs.values()
                .stream()
                .filter(d -> matches(d, terms))
                .sorted(Comparator.<Map<String, Object>> comparingLong(d -> number(d, "created_at")).reversed())
                .limit(size)
                .toList());
    }

    @Override
    public long count(final Map<String, Object> terms) {
        check();
        return docs.values().stream().filter(d -> matches(d, terms)).count();
    }

    @Override
    public void deleteOlder(final Map<String, Object> terms, final String field, final long value) {
        check();
        docs.values().removeIf(d -> matches(d, terms) && d.get(field) instanceof final Number n && n.longValue() < value);
    }

    private static boolean matches(final Map<String, Object> doc, final Map<String, Object> terms) {
        return terms.entrySet().stream().allMatch(e -> e.getValue().equals(doc.get(e.getKey())));
    }

    private static long number(final Map<String, Object> doc, final String field) {
        return doc.get(field) instanceof final Number n ? n.longValue() : 0L;
    }
}
