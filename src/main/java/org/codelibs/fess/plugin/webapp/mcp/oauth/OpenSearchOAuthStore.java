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
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.codelibs.fess.opensearch.client.SearchEngineClient;
import org.codelibs.fess.util.ComponentUtil;
import org.codelibs.fesen.opensearch.OpenSearchException;
import org.codelibs.fesen.opensearch.action.DocWriteRequest.OpType;
import org.codelibs.fesen.opensearch.action.get.GetResponse;
import org.codelibs.fesen.opensearch.action.support.WriteRequest.RefreshPolicy;
import org.codelibs.fesen.opensearch.common.xcontent.XContentType;
import org.codelibs.fesen.opensearch.core.rest.RestStatus;
import org.codelibs.fesen.opensearch.index.query.BoolQueryBuilder;
import org.codelibs.fesen.opensearch.index.query.QueryBuilders;
import org.codelibs.fesen.opensearch.search.SearchHit;
import org.codelibs.fesen.opensearch.search.sort.SortOrder;

/**
 * {@link OAuthStore} on an index of its own, which no search alias includes. It is named after the user
 * index of this Fess, so two installations sharing a cluster do not share credentials.
 */
public class OpenSearchOAuthStore implements OAuthStore {

    private static final String MAPPING = "{\"settings\":{\"index\":{\"number_of_shards\":\"1\",\"auto_expand_replicas\":\"0-1\"}},"
            + "\"mappings\":{\"dynamic\":false,\"properties\":{\"type\":{\"type\":\"keyword\"},\"session_hash\":{\"type\":\"keyword\"},"
            + "\"user_type\":{\"type\":\"keyword\"},\"user_id\":{\"type\":\"keyword\"},\"authorized\":{\"type\":\"boolean\"},"
            + "\"created_at\":{\"type\":\"long\"},\"expires_at\":{\"type\":\"long\"},\"last_used_at\":{\"type\":\"long\"}}}}";

    private volatile boolean indexReady;

    /**
     * Creates the store.
     */
    public OpenSearchOAuthStore() {
        // no state to set up
    }

    @Override
    public boolean create(final String id, final Map<String, Object> source) {
        try {
            client().prepareIndex(index())
                    .setId(id)
                    .setSource(source)
                    .setOpType(OpType.CREATE)
                    .setRefreshPolicy(RefreshPolicy.IMMEDIATE)
                    .execute()
                    .actionGet(timeout());
            return true;
        } catch (final OpenSearchException e) {
            if (e.status() == RestStatus.CONFLICT) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public void put(final String id, final Map<String, Object> source) {
        client().prepareIndex(index())
                .setId(id)
                .setSource(source)
                .setOpType(OpType.INDEX)
                .setRefreshPolicy(RefreshPolicy.IMMEDIATE)
                .execute()
                .actionGet(timeout());
    }

    @Override
    public Optional<Map<String, Object>> get(final String id) {
        final GetResponse response = client().prepareGet(index(), id).execute().actionGet(timeout());
        return response.isExists() ? Optional.of(response.getSourceAsMap()) : Optional.empty();
    }

    @Override
    public void delete(final String id) {
        client().prepareDelete(index(), id).setRefreshPolicy(RefreshPolicy.IMMEDIATE).execute().actionGet(timeout());
    }

    @Override
    public List<Map<String, Object>> find(final Map<String, Object> terms, final int size) {
        return search(terms, size, SortOrder.ASC);
    }

    @Override
    public List<Map<String, Object>> findNewest(final Map<String, Object> terms, final int size) {
        return search(terms, size, SortOrder.DESC);
    }

    private List<Map<String, Object>> search(final Map<String, Object> terms, final int size, final SortOrder order) {
        final List<Map<String, Object>> sources = new ArrayList<>();
        for (final SearchHit hit : client().prepareSearch(index())
                .setQuery(query(terms))
                .addSort("created_at", order)
                .setSize(size)
                .execute()
                .actionGet(timeout())
                .getHits()
                .getHits()) {
            sources.add(hit.getSourceAsMap());
        }
        return sources;
    }

    @Override
    public long count(final Map<String, Object> terms) {
        return client().prepareSearch(index())
                .setQuery(query(terms))
                .setSize(0)
                .setTrackTotalHits(true)
                .execute()
                .actionGet(timeout())
                .getHits()
                .getTotalHits()
                .value();
    }

    @Override
    public void deleteOlder(final Map<String, Object> terms, final String field, final long value) {
        final String index = index();
        client().deleteByQuery(index, query(terms).filter(QueryBuilders.rangeQuery(field).lt(value)));
    }

    private static BoolQueryBuilder query(final Map<String, Object> terms) {
        final BoolQueryBuilder query = QueryBuilders.boolQuery();
        terms.forEach((key, value) -> query.filter(QueryBuilders.termQuery(key, value)));
        return query;
    }

    /** Returns the index name, creating the index on first use. */
    private String index() {
        final String userIndex = ComponentUtil.getFessConfig().getIndexUserIndex();
        final String index = (userIndex.endsWith("_user") ? userIndex.substring(0, userIndex.length() - 5) : userIndex) + "_mcp_oauth";
        if (!indexReady) {
            synchronized (this) {
                if (!indexReady) {
                    createIndex(index);
                    indexReady = true;
                }
            }
        }
        return index;
    }

    private void createIndex(final String index) {
        if (client().admin().indices().prepareExists(index).execute().actionGet(timeout()).isExists()) {
            return;
        }
        try {
            client().admin().indices().prepareCreate(index).setSource(MAPPING, XContentType.JSON).execute().actionGet(timeout());
        } catch (final OpenSearchException e) {
            // Another node or thread may have created it between the two calls.
            if (!client().admin().indices().prepareExists(index).execute().actionGet(timeout()).isExists()) {
                throw e;
            }
        }
    }

    private static SearchEngineClient client() {
        return ComponentUtil.getSearchEngineClient();
    }

    private static String timeout() {
        return ComponentUtil.getFessConfig().getIndexIndexTimeout();
    }
}
