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
package org.codelibs.fess.plugin.webapp.mcp.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.codelibs.curl.CurlException;
import org.codelibs.fess.exception.SearchEngineUnavailableException;
import org.codelibs.fess.helper.SearchHelper;
import org.codelibs.fess.mylasta.action.FessUserBean;
import org.codelibs.fess.mylasta.direction.FessConfig;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fess.plugin.webapp.mcp.tool.IndexStatsTool;
import org.dbflute.optional.OptionalEntity;
import org.dbflute.optional.OptionalThing;
import org.junit.jupiter.api.Test;

/**
 * Test class for {@link ResourcesReadHandler}.
 */
public class ResourcesReadHandlerTest {

    /**
     * {@code get_index_stats} with the gate disabled, so this file's URI-shape and
     * DI-requirement tests (which predate and are unrelated to the permission gate -- see
     * IndexStatsGateTest for that) reach the same code paths they always did instead of being
     * turned away by the gate before ever getting there.
     */
    private static final class UngatedIndexStatsTool extends IndexStatsTool {
        @Override
        protected String getIndexStatsPermissions() {
            return "";
        }
    }

    private static final class FixedTtlHandler extends ResourcesReadHandler {

        FixedTtlHandler() {
            super(new UngatedIndexStatsTool());
        }

        @Override
        protected long getTtlMs() {
            return 0L;
        }
    }

    private final ResourcesReadHandler handler = new FixedTtlHandler();

    private McpCallContext contextWithUri(final String uri) {
        return new McpCallContext(null, null, uri == null ? Map.of() : Map.of("uri", uri));
    }

    @Test
    public void testGetMethod() {
        assertEquals("resources/read", handler.getMethod());
    }

    @Test
    public void testMissingUriIsInvalidParams() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri(null)));
        assertEquals(200, error.getHttpStatus());
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testBlankUriIsInvalidParams() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("   ")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testUnknownSchemeIsInvalidParamsNotEmptyContents() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("http://example.com/resource")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertEquals(200, error.getHttpStatus(), "not-found is an application-level error, HTTP 200");
    }

    @Test
    public void testPartialUriIsInvalidParams() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("fess://index")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testCaseMismatchUriIsInvalidParams() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("FESS://INDEX/STATS")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testExtraPathSegmentIsInvalidParams() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("fess://index/stats/extra")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testDocumentUriEmptyDocIdDoesNotMatchTheTemplate() {
        // fess://document/ has nothing after the slash, and the template requires at least one
        // character -- this must not fall through to buildDocumentResource("").
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("fess://document/")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testDocumentUriWithPathTraversalDoesNotMatchTheTemplate() {
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("fess://document/../../etc/passwd")));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
    }

    @Test
    public void testDocumentUriAcceptsADocIdThatIsNotPlainAlphanumeric() {
        // SystemHelper#generateDocId's 32 hex characters are only the DEFAULT: the crawler calls it
        // only when the document does not already carry a doc_id (IndexUpdateCallbackImpl and
        // IndexUpdater both guard it with containsKey), so a data store or a script can index under
        // an id containing a dot, a colon or non-ASCII. A stricter [A-Za-z0-9_-] class rejected
        // those with "Resource not found" even though get_document resolves the very same document,
        // and even though the pre-2026-07-28 handler resolved the URI too.
        //
        // Reaching the DI container is the pass condition here: it means the URI matched the
        // template and routing got as far as the backend fetch, which is exactly what the old
        // character class prevented. A non-matching URI throws McpError long before that.
        for (final String docId : List.of("doc.id.with.dots", "urn:uuid:12345", "日本語ID", "id~with-tilde")) {
            assertThrows(IllegalStateException.class, () -> handler.handle(contextWithUri("fess://document/" + docId)),
                    "a doc_id a data store can legitimately index under must reach the lookup: " + docId);
        }
    }

    @Test
    public void testIndexStatsUriRequiresDiContainer() {
        // Past the URI-shape checks, buildIndexStatsResource() reaches ComponentUtil and, absent
        // a container, throws -- proving the routing itself, not the container-dependent content.
        assertThrows(IllegalStateException.class, () -> handler.handle(contextWithUri("fess://index/stats")));
    }

    @Test
    public void testDocumentUriRequiresDiContainer() {
        assertThrows(IllegalStateException.class, () -> handler.handle(contextWithUri("fess://document/doc1")));
    }

    @Test
    public void testCacheScopeIsAlwaysPrivate() {
        // getCacheScope is protected on AbstractCacheableHandler; this test class is in the same
        // package, so it can call the inherited method directly without needing a successful
        // (DI-container-backed) handle() call to observe it.
        assertEquals("private", handler.getCacheScope(contextWithUri("fess://index/stats")));
    }

    @Test
    public void testTtlDefaultsToZero() {
        // resources/read's own default (unlike the other five cacheable handlers) is 0, not
        // 3600000 -- reads are not cached by default.
        assertEquals(0L, ResourcesReadHandler.DEFAULT_TTL_MS);
    }

    @Test
    public void testTtlIsClampedToZeroWhenNegative() {
        // A not-found path never reaches putCacheHints, so it cannot prove the clamp is applied
        // there; buildIndexStatsResource is stubbed so handle() takes the real success path.
        final ResourcesReadHandler negative = new ResourcesReadHandler(new UngatedIndexStatsTool()) {
            @Override
            protected long getTtlMs() {
                return -1L;
            }

            @Override
            protected Map<String, Object> buildIndexStatsResource() {
                final Map<String, Object> stub = new LinkedHashMap<>();
                stub.put("contents", List.of(Map.of("uri", STATS_URI)));
                return stub;
            }
        };

        final Map<String, Object> result = negative.handle(contextWithUri("fess://index/stats"));

        assertEquals(0L, result.get("ttlMs"), "the spec requires ttlMs >= 0");
        assertEquals("private", result.get("cacheScope"));
    }

    @Test
    public void testUnknownResourceMessageNamesTheUri() {
        // Never an empty "contents" array for a resource that does not exist: it must fail with
        // a message identifying the requested URI instead of silently succeeding with nothing.
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithUri("fess://unknown/thing")));
        assertTrue(error.getMessage().contains("fess://unknown/thing"));
    }

    /** A handler whose document lookup is refused by the search engine. */
    private static ResourcesReadHandler refusedBySearchEngine() {
        return failingLookup(new SearchEngineUnavailableException("The search engine did not answer in time.",
                new IllegalStateException("timeout talking to es01")));
    }

    private static ResourcesReadHandler failingLookup(final RuntimeException failure) {
        return new ResourcesReadHandler(new UngatedIndexStatsTool()) {
            @Override
            protected FessConfig getFessConfig() {
                return new FessConfig.SimpleImpl() {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public String getIndexFieldTitle() {
                        return "title";
                    }

                    @Override
                    public String getIndexFieldContent() {
                        return "content";
                    }

                    @Override
                    public String getIndexFieldUrl() {
                        return "url";
                    }

                    @Override
                    public String getIndexFieldDocId() {
                        return "doc_id";
                    }
                };
            }

            @Override
            protected SearchHelper getSearchHelper() {
                return new SearchHelper() {
                    @Override
                    public OptionalEntity<Map<String, Object>> getDocumentByDocId(final String docId, final String[] fields,
                            final OptionalThing<FessUserBean> userBean) {
                        throw failure;
                    }
                };
            }
        };
    }

    @Test
    public void testDocumentReadRefusedBySearchEngineIsReportedAsUnavailable() {
        final McpError error = assertThrows(McpError.class, () -> refusedBySearchEngine().handle(contextWithUri("fess://document/doc1")));

        assertEquals(200, error.getHttpStatus());
        assertEquals(ErrorCode.InternalError, error.getErrorCode(), "not a not-found: the document may well exist");
        assertTrue(error.getMessage().contains("temporarily unavailable"), error.getMessage());
        assertTrue(error.getMessage().contains("retry later"), error.getMessage());
        assertFalse(error.getMessage().contains("es01"), "the backend's message stays in the log: " + error.getMessage());
    }

    @Test
    public void testDocumentReadRefusedBySearchEngineIsOneWarnLineWithTheStackTraceAtDebug() {
        final List<LogEvent> events = LogCapture.capture(ResourcesReadHandler.class,
                () -> assertThrows(McpError.class, () -> refusedBySearchEngine().handle(contextWithUri("fess://document/doc1"))));

        final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
        assertEquals(1, warnings.size(), events.toString());
        assertEquals(Level.WARN, warnings.get(0).getLevel());
        assertEquals("[MCP] resources/read could not be answered: The search engine did not answer in time.",
                warnings.get(0).getMessage().getFormattedMessage());
        assertEquals(null, warnings.get(0).getThrown(), "no stack trace at WARN");
        assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.DEBUG && e.getThrown() instanceof SearchEngineUnavailableException),
                "the stack trace is kept at DEBUG");
    }

    @Test
    public void testDocumentReadWithAnUnreachableSearchEngineIsReportedAsUnavailable() {
        final ResourcesReadHandler unreachable = failingLookup(new CurlException("Failed to access to http://es01:9200/fess.search/_search",
                new java.net.ConnectException("Connection refused")));

        final List<LogEvent> events = LogCapture.capture(ResourcesReadHandler.class, () -> {
            final McpError error = assertThrows(McpError.class, () -> unreachable.handle(contextWithUri("fess://document/doc1")));
            assertEquals(200, error.getHttpStatus());
            assertEquals(ErrorCode.InternalError, error.getErrorCode());
            assertTrue(error.getMessage().contains("temporarily unavailable"), error.getMessage());
            assertFalse(error.getMessage().contains("es01"), "the backend's message stays in the log: " + error.getMessage());
        });

        final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
        assertEquals(1, warnings.size(), events.toString());
        assertEquals("[MCP] resources/read could not be answered: java.net.ConnectException: Connection refused",
                warnings.get(0).getMessage().getFormattedMessage());
        assertEquals(null, warnings.get(0).getThrown(), "no stack trace at WARN");
    }
}
