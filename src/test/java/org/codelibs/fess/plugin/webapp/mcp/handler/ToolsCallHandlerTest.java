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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.codelibs.curl.CurlException;
import org.codelibs.fess.entity.SearchRenderData;
import org.codelibs.fess.exception.InvalidQueryException;
import org.codelibs.fess.exception.ResultOffsetExceededException;
import org.codelibs.fess.exception.SearchEngineUnavailableException;
import org.codelibs.fesen.client.node.NodeUnavailableException;
import org.codelibs.fess.plugin.webapp.exception.McpApiException;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fess.plugin.webapp.mcp.tool.GetDocumentTool;
import org.codelibs.fess.plugin.webapp.mcp.tool.IndexStatsTool;
import org.codelibs.fess.plugin.webapp.mcp.tool.McpTool;
import org.codelibs.fess.plugin.webapp.mcp.tool.SearchTool;
import org.junit.jupiter.api.Test;

/**
 * Test class for {@link ToolsCallHandler}.
 */
public class ToolsCallHandlerTest {

    private static class StubTool implements McpTool {

        @Override
        public String getName() {
            return "echo";
        }

        @Override
        public String getDescription() {
            return "echo";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            return Map.of("type", "object");
        }

        @Override
        public Map<String, Object> getOutputSchema() {
            return Map.of("type", "object");
        }

        @Override
        public Map<String, Object> getAnnotations() {
            return Map.of();
        }

        @Override
        public Set<String> getRequiredPermissions() {
            return Set.of();
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            return Map.of("content", List.of(Map.of("type", "text", "text", "ok:" + arguments.get("x"))));
        }
    }

    private static final class ThrowingApiExceptionTool extends StubTool {

        @Override
        public String getName() {
            return "bad_args";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            throw new McpApiException(ErrorCode.InvalidParams, "bad argument");
        }
    }

    private static final class ThrowingRuntimeTool extends StubTool {

        @Override
        public String getName() {
            return "flaky";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            throw new IllegalStateException("container not available");
        }
    }

    /**
     * A tool whose failure carries backend internals in its message, the way Fess's
     * {@code SearchEngineClient} does: it throws
     * {@code InvalidQueryException("Invalid query: " + searchRequestBuilder)}, and
     * {@code SearchRequestBuilder#toString()} is the serialized OpenSearch DSL -- with the
     * role/permission filter already merged into it. A caller reaches that with nothing more
     * exotic than a {@code start} between {@code index.max_result_window} and
     * {@code query.max.search.result.offset}.
     */
    private static final class LeakingTool extends StubTool {

        /** An abridged copy of a real serialized request, including the role filter terms. */
        static final String LEAKY_MESSAGE =
                "Invalid query: {\"from\":50000,\"size\":3,\"query\":{\"bool\":{\"filter\":[{\"bool\":{\"must_not\":"
                        + "[{\"term\":{\"role\":{\"value\":\"1guest\"}}}]}}]}}}";

        @Override
        public String getName() {
            return "leaky";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            throw new IllegalStateException(LEAKY_MESSAGE);
        }
    }

    /**
     * A tool that reports a server-side failure through the legacy exception type, the way
     * {@code IndexStatsTool} does: it builds its message as
     * {@code "Failed to serialize index stats: " + e.getMessage()}, so the text is a backend
     * (Jackson) message wearing this plugin's prefix.
     */
    private static final class ThrowingInternalApiExceptionTool extends StubTool {

        /** The shape of IndexStatsTool's InternalError message. */
        static final String LEAKY_MESSAGE = "Failed to serialize index stats: no serializer found for class /var/lib/fess/secret";

        @Override
        public String getName() {
            return "internal_failure";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            throw new McpApiException(ErrorCode.InternalError, LEAKY_MESSAGE);
        }
    }

    /**
     * The real {@code get_index_stats} tool with its two DI-backed seams substituted, so its
     * genuine {@code call()} -- schema-conforming {@code structuredContent} included -- can run
     * without a container.
     * <p>
     * The permission gate is opened the way {@code IndexStatsGateTest} opens it (a blank
     * {@code mcp.tools.index_stats.permissions}), because what is under test here is the
     * {@code arguments} handling, not the gate.
     * </p>
     */
    private static final class StubbedIndexStatsTool extends IndexStatsTool {

        @Override
        protected String getIndexStatsPermissions() {
            return "";
        }

        @Override
        public Map<String, Object> collectIndexStats() {
            return Map.of("index", Map.of("index_name", "fess.search", "document_count", Long.valueOf(7L)), "config",
                    Map.of("max_page_size", Integer.valueOf(100)), "system", Map.of("memory", Map.of("total_bytes", Long.valueOf(1L),
                            "free_bytes", Long.valueOf(1L), "used_bytes", Long.valueOf(0L), "max_bytes", Long.valueOf(2L))));
        }
    }

    private static final class ThrowingMcpErrorTool extends StubTool {

        @Override
        public String getName() {
            return "already_modern";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            // McpError is the go-forward contract, and the shipped tools' argument validation
            // already throws it directly (SearchTool/GetDocumentTool/SuggestTool reject a
            // wrong-typed argument this way).
            throw new McpError(HttpServletResponse.SC_OK, ErrorCode.InvalidParams, "already an McpError");
        }
    }

    private McpCallContext contextWithParams(final Map<String, Object> params) {
        return new McpCallContext(null, null, params);
    }

    @Test
    public void testGetMethod() {
        assertEquals("tools/call", new ToolsCallHandler(List.of()).getMethod());
    }

    @Test
    public void testMissingNameIsInvalidParams() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithParams(Map.of("arguments", Map.of()))));
        assertEquals(200, error.getHttpStatus());
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertTrue(error.getMessage().contains("name"));
    }

    @Test
    public void testEmptyNameIsInvalidParams() {
        // The isEmpty() half of the name guard, which nothing exercised: the test above only
        // covers the absent/non-String half, so deleting {@code || name.isEmpty()} left the
        // suite green while {"name": ""} fell through to findTool("") and was reported as
        // "Unknown tool: " -- a different message, for what is really a malformed request.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final McpError error =
                assertThrows(McpError.class, () -> handler.handle(contextWithParams(Map.of("name", "", "arguments", Map.of()))));
        assertEquals(200, error.getHttpStatus());
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertEquals("Missing required parameter: name", error.getMessage(),
                "an empty name is a missing name, not an unknown tool: " + error.getMessage());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testMissingArgumentsIsAcceptedAsAnEmptyMap() {
        // Inverted from testMissingArgumentsIsInvalidParams, which pinned the opposite.
        //
        // params.arguments is OPTIONAL in the normative schema -- 2026-07-28
        // schema.ts declares CallToolRequestParams as { name: string; arguments?: {...} }, and it
        // was already optional in 2024-11-05 -- so refusing the call with -32602 made every
        // conformant client's zero-argument call fail. The sibling PromptsGetHandler already
        // handles the identically-optional GetPromptRequestParams.arguments? this way, with a
        // Map.of() fallback.
        //
        // "ok:null" rather than an exception is what proves the tool ran and was handed an empty
        // map: StubTool#call reads arguments.get("x") unconditionally, so a null map would NPE
        // here instead.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo")));
        final List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals("ok:null", content.get(0).get("text"), "an absent arguments must reach the tool as an empty map");
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testNonMapArgumentsIsAlsoTreatedAsAnEmptyMap() {
        // The other half of the instanceof check. A non-object arguments is malformed rather
        // than absent, but it is defaulted the same way PromptsGetHandler defaults it: the
        // alternative is a second, differently-worded rejection path for a shape no client
        // sends, and the tool's own validation still refuses the call when it actually needs an
        // argument (asserted below).
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo", "arguments", "not-an-object")));
        final List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals("ok:null", content.get(0).get("text"), "a non-object arguments must reach the tool as an empty map");
    }

    @Test
    public void testMissingArgumentsDoesNotWeakenAToolsOwnRequiredArgumentCheck() {
        // The safety half of accepting an absent arguments: defaulting it to an empty map must
        // not turn a tool's required argument into an optional one. Uses the real SearchTool,
        // whose validateArguments is container-free, rather than a stub -- a stub would prove
        // only that a stub can still throw.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new SearchTool()));
        final McpError error = assertThrows(McpError.class, () -> handler.handle(contextWithParams(Map.of("name", "search"))));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertEquals(200, error.getHttpStatus());
        assertEquals("Missing required parameter: q", error.getMessage(), "search must still refuse a call with no q");
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testZeroParameterToolRunsWithNoArgumentsKeyAtAll() {
        // Why the conformance gap mattered in practice: get_index_stats declares
        // {"type":"object","properties":{}} and takes no arguments at all, so omitting
        // params.arguments is its normal call shape -- and it was therefore unreachable for a
        // conformant client. This runs the real tool's real call() (only the two DI-backed seams
        // are substituted) to prove the whole path completes, not merely that the arguments
        // check was passed.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubbedIndexStatsTool()));

        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "get_index_stats")));

        assertFalse(result.containsKey("isError"), "a zero-argument tool must succeed, not report a failure: " + result);
        final Map<String, Object> structured = (Map<String, Object>) result.get("structuredContent");
        final Map<String, Object> index = (Map<String, Object>) structured.get("index");
        assertEquals(Long.valueOf(7L), index.get("document_count"), "the real tool's own output must come back");
    }

    @Test
    public void testUnknownToolIsInvalidParamsNotIsError() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final McpError error = assertThrows(McpError.class,
                () -> handler.handle(contextWithParams(Map.of("name", "no_such_tool", "arguments", Map.of()))));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        // Per the schema: finding-the-tool errors are MCP errors, not isError:true CallToolResults.
        assertEquals(200, error.getHttpStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testInvokesTheMatchingToolAndReturnsItsResult() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo", "arguments", Map.of("x", "hi"))));
        final List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals("ok:hi", content.get(0).get("text"));
    }

    @Test
    public void testToolLevelMcpApiExceptionIsBridgedToMcpError() {
        // McpTool#call still throws the pre-2026-07-28 McpApiException (Task 7 scope); this
        // handler bridges it into the handler-level McpError contract without touching the tool.
        // The message survives verbatim on purpose: -32602 from a tool means "your arguments are
        // wrong", and that text is written by this plugin (e.g. "Missing required parameter:
        // doc_id"), so redacting it would destroy the only useful part of the error.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new ThrowingApiExceptionTool()));
        final McpError error =
                assertThrows(McpError.class, () -> handler.handle(contextWithParams(Map.of("name", "bad_args", "arguments", Map.of()))));
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertEquals(200, error.getHttpStatus());
        assertEquals("bad argument", error.getMessage());
    }

    @Test
    public void testToolLevelInternalErrorMessageIsRedactedToACorrelationId() {
        // The other half of the rule the test above pins: a tool reporting -32603 is describing
        // a server-side failure, not the caller's request, and its message is routinely a
        // backend's own text with a prefix bolted on (IndexStatsTool concatenates a Jackson
        // message). McpResponseWriter puts McpError#getMessage() straight into the wire body, so
        // this must not reach the caller. The code and HTTP status are unchanged -- only the text.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new ThrowingInternalApiExceptionTool()));

        final McpError error = assertThrows(McpError.class,
                () -> handler.handle(contextWithParams(Map.of("name", "internal_failure", "arguments", Map.of()))));

        assertEquals(ErrorCode.InternalError, error.getErrorCode(), "the JSON-RPC code must survive redaction");
        assertEquals(200, error.getHttpStatus(), "an application-level failure stays HTTP 200");
        assertFalse(
                error.getMessage().contains("Jackson") || error.getMessage().contains("no serializer")
                        || error.getMessage().contains("/var/lib/fess"),
                "the backend message must not reach the caller: " + error.getMessage());
        assertCarriesCorrelationId(error.getMessage());
    }

    @Test
    public void testToolLevelMcpErrorPropagatesUnchangedNotAsIsErrorResult() {
        // McpError extends RuntimeException, so without a dedicated catch clause ahead of the
        // generic Exception catch-all it would be silently converted into an isError:true
        // CallToolResult instead of propagating as the protocol error it already is.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new ThrowingMcpErrorTool()));

        final McpError error = assertThrows(McpError.class,
                () -> handler.handle(contextWithParams(Map.of("name", "already_modern", "arguments", Map.of()))));

        assertEquals(ErrorCode.InvalidParams, error.getErrorCode());
        assertEquals(200, error.getHttpStatus());
        assertEquals("already an McpError", error.getMessage());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testUnexpectedToolExceptionBecomesIsErrorResultNotAnMcpError() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new ThrowingRuntimeTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "flaky", "arguments", Map.of())));
        assertEquals(true, result.get("isError"));
        final List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertTrue(((String) content.get(0).get("text")).startsWith("Error:"));
    }

    @Test
    public void testUnexpectedToolExceptionTextIsRedactedToACorrelationId() {
        // The envelope is unchanged (isError:true at HTTP 200, asserted above); what changes is
        // that the text no longer echoes the exception message. Fess's SearchEngineClient puts
        // the whole serialized OpenSearch DSL -- role filter included -- into an
        // InvalidQueryException message that propagates here untouched, so echoing it hands an
        // unauthenticated caller both the query internals and the permission terms.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new LeakingTool()));

        final String text = errorTextOf(handler.handle(contextWithParams(Map.of("name", "leaky", "arguments", Map.of()))));

        assertFalse(text.contains("role"), "the role/permission filter must not reach the caller: " + text);
        assertFalse(text.contains("1guest"), "the role/permission filter must not reach the caller: " + text);
        assertFalse(text.contains("Invalid query"), "the backend message must not reach the caller: " + text);
        assertFalse(text.contains("50000"), "the serialized DSL must not reach the caller: " + text);
        assertCarriesCorrelationId(text);
    }

    @Test
    public void testEachFailureGetsItsOwnCorrelationId() {
        // The id is only useful for pointing an operator at one log line, so it must be per
        // failure, not a constant.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new ThrowingRuntimeTool()));
        final Map<String, Object> params = Map.of("name", "flaky", "arguments", Map.of());

        final String first = correlationIdOf(errorTextOf(handler.handle(contextWithParams(params))));
        final String second = correlationIdOf(errorTextOf(handler.handle(contextWithParams(params))));

        assertNotEquals(first, second, "two failures must be distinguishable in the log");
    }

    /**
     * Returns the text of the first content block of an {@code isError:true} tool result.
     *
     * @param result the {@code CallToolResult} map the handler returned
     * @return the first content block's text
     */
    @SuppressWarnings("unchecked")
    private String errorTextOf(final Map<String, Object> result) {
        assertEquals(true, result.get("isError"), "a failed tool call must still be reported as isError:true");
        final List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        return (String) content.get(0).get("text");
    }

    /**
     * Asserts that {@code message} carries an {@code error_code:<uuid>} correlation id, without
     * which an operator cannot map a caller's complaint onto the WARN log line holding the real
     * cause.
     *
     * @param message the caller-visible message
     */
    private void assertCarriesCorrelationId(final String message) {
        assertTrue(message.contains("error_code:"), "the caller needs a correlation id to quote: " + message);
        final String id = correlationIdOf(message);
        assertDoesNotThrow(() -> UUID.fromString(id), "the correlation id must be a UUID, was: " + id);
    }

    /**
     * Extracts the {@code error_code:} value from a caller-visible message.
     *
     * @param message the caller-visible message
     * @return the correlation id, with the trailing {@code ")"} stripped
     */
    private String correlationIdOf(final String message) {
        final String tail = message.substring(message.indexOf("error_code:") + "error_code:".length());
        final int end = tail.indexOf(')');
        return end < 0 ? tail.trim() : tail.substring(0, end).trim();
    }

    @Test
    public void testResultIsMutableEvenWhenTheToolReturnsAnImmutableMap() {
        // McpResponseWriter#writeResult calls putIfAbsent on whatever is returned; several
        // existing McpTool implementations still return Map.of(...) for their success path.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo", "arguments", Map.of("x", "hi"))));
        assertDoesNotThrow(() -> result.put("resultType", "complete"));
    }

    @Test
    public void testDoesNotSetResultTypeOrServerInfo() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo", "arguments", Map.of("x", "hi"))));
        assertFalse(result.containsKey("resultType"));
        assertFalse(result.containsKey("_meta"));
    }

    @Test
    public void testDoesNotSetTtlMsOrCacheScope() {
        // CallToolResult is explicitly not a CacheableResult in the 2026-07-28 schema.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new StubTool()));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "echo", "arguments", Map.of("x", "hi"))));
        assertFalse(result.containsKey("ttlMs"));
        assertFalse(result.containsKey("cacheScope"));
    }

    /**
     * A tool that fails the way Fess fails a caller's query.
     */
    private static class RejectingTool extends StubTool {

        private final RuntimeException failure;

        RejectingTool(final RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public String getName() {
            return "search";
        }

        @Override
        public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
            throw failure;
        }
    }

    /**
     * Resolves message codes without a container, standing in for Fess's MessageManager.
     */
    private ToolsCallHandler handlerRejectingWith(final InvalidQueryException failure, final String resolved) {
        return new ToolsCallHandler(List.of(new RejectingTool(failure))) {
            @Override
            protected String resolveCallerMessage(
                    final org.lastaflute.web.validation.VaMessenger<org.codelibs.fess.mylasta.action.FessMessages> messageCode) {
                return resolved;
            }
        };
    }

    /** Calls a tool that rejects the query, returning the text of the result the caller gets. */
    private String reject(final InvalidQueryException failure, final String resolved) {
        final ToolsCallHandler handler = handlerRejectingWith(failure, resolved);
        final Map<String, Object> result =
                assertDoesNotThrow(() -> handler.handle(contextWithParams(Map.of("name", "search", "arguments", Map.of("q", "x")))),
                        "a rejected query is a tool execution error, not a JSON-RPC error");
        assertEquals(Boolean.TRUE, result.get("isError"), "a rejected query must be flagged isError: " + result);
        assertFalse(result.containsKey("structuredContent"), "an error result carries no structuredContent: " + result);
        final List<?> content = (List<?>) result.get("content");
        assertEquals(1, content.size(), result.toString());
        return (String) ((Map<?, ?>) content.get(0)).get("text");
    }

    @Test
    public void testRejectedQueryIsAToolExecutionErrorRatherThanACorrelationId() {
        // A caller who sent an unusable argument value has to be told which one, or an agent
        // retries the same call forever. MCP 2026-07-28 reports an input validation error inside
        // the result with isError: true, which a client is expected to pass to the model; as a
        // JSON-RPC error both official SDKs raised it as an exception instead.
        final String text = reject(new InvalidQueryException(messages -> {}, "Unsupported sort field: sort:nope.asc"),
                "The specified sort nope.asc is unsupported.");
        assertEquals("The specified sort nope.asc is unsupported.", text);
        assertFalse(text.contains("error_code:"), "a caller-directed failure needs no correlation id");
    }

    /** A rejecting handler whose sortable fields are fixed, standing in for QueryFieldConfig. */
    private String rejectWithSortFields(final InvalidQueryException failure, final String resolved, final String... fields) {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(new RejectingTool(failure))) {
            @Override
            protected String resolveCallerMessage(
                    final org.lastaflute.web.validation.VaMessenger<org.codelibs.fess.mylasta.action.FessMessages> messageCode) {
                return resolved;
            }

            @Override
            protected String[] getSortableFields() {
                return fields;
            }
        };
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "search", "arguments", Map.of("q", "x"))));
        assertEquals(Boolean.TRUE, result.get("isError"), result.toString());
        return (String) ((Map<?, ?>) ((List<?>) result.get("content")).get(0)).get("text");
    }

    @Test
    public void testASortRejectionNamesTheAcceptedFields() {
        // Measured with a real agent: "The specified sort nope is unsupported." named the fault
        // but not the fix, so an agent that does not read the sort argument's description had to
        // guess. Each of the three sort rejections Fess raises gets the accepted shape and fields.
        final String field = rejectWithSortFields(
                new InvalidQueryException(
                        messages -> messages.addErrorsInvalidQueryUnsupportedSortField(
                                org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY, "nope"),
                        "Unsupported sort field: sort:nope.asc"),
                "The specified sort nope is unsupported.", "score", "filename", "content_length");
        assertEquals("The specified sort nope is unsupported. Use <field>.asc or <field>.desc, where <field> is one of: "
                + "score, filename, content_length.", field);

        final String order =
                rejectWithSortFields(
                        new InvalidQueryException(
                                messages -> messages.addErrorsInvalidQueryUnsupportedSortOrder(
                                        org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY, "up"),
                                "Invalid sort order: sort:score.up"),
                        "The specified sort order up is unsupported.", "score");
        assertTrue(order.endsWith("where <field> is one of: score."), order);

        final String value = rejectWithSortFields(new InvalidQueryException(
                messages -> messages.addErrorsInvalidQuerySortValue(org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY, "a.b.c"),
                "Invalid sort field: sort:a.b.c"), "The specified sort a.b.c is invalid.", "score");
        assertTrue(value.endsWith("where <field> is one of: score."), value);
    }

    @Test
    public void testASortRejectionWithoutAFieldListStillGivesTheShape() {
        final String text =
                rejectWithSortFields(new InvalidQueryException(
                        messages -> messages.addErrorsInvalidQueryUnsupportedSortField(
                                org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY, "nope"),
                        "Unsupported sort field: sort:nope.asc"), "The specified sort nope is unsupported.");
        assertEquals("The specified sort nope is unsupported. Use <field>.asc or <field>.desc.", text);
    }

    @Test
    public void testANonSortRejectionGetsNoSortHint() {
        final String text = rejectWithSortFields(new InvalidQueryException(
                messages -> messages.addErrorsInvalidQueryParseError(org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY),
                "Cannot parse: foo AND"), "The given query is invalid.", "score");
        assertEquals("The given query is invalid.", text);
    }

    @Test
    public void testRejectedQueryNeverEchoesTheExceptionMessage() {
        // The SearchEngineClient variant carries the executed OpenSearch DSL, role filters
        // included. Only the resolved message code may reach the caller.
        final String dsl = "Failed query: {\"query\":{\"bool\":{\"filter\":[{\"term\":{\"role\":\"Rguest\"}}]}}}";
        final String text = reject(new InvalidQueryException(messages -> {}, dsl), "Could not process the specified query.");
        assertEquals("Could not process the specified query.", text);
        assertFalse(text.contains("Rguest"), "the caller's role filter must not leak");
        assertFalse(text.contains("{"), "the executed DSL must not leak");
        assertFalse(text.contains("bool"), "the executed DSL must not leak");
    }

    @Test
    public void testAnUnresolvableMessageCodeStillYieldsCallerFacingText() {
        // Whatever goes wrong resolving the bundle, the caller must not get an empty message
        // and must not get a 500.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of());
        assertEquals(ToolsCallHandler.FALLBACK_INVALID_QUERY, handler.resolveCallerMessage(null));
    }

    @Test
    public void testTheResolvedTextIsLocaleIndependent() {
        // Resolved against Locale.ROOT rather than the servlet request, so a Japanese-default
        // host does not answer one message in Japanese while the rest of this plugin's errors
        // stay English.
        final ToolsCallHandler handler = new ToolsCallHandler(List.of());
        final java.util.Locale previous = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.JAPAN);
            assertEquals(ToolsCallHandler.FALLBACK_INVALID_QUERY, handler.resolveCallerMessage(null));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test
    public void testAResolverFailureFallsBackInsteadOfPropagating() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of()) {
            @Override
            protected String resolveCallerMessage(
                    final org.lastaflute.web.validation.VaMessenger<org.codelibs.fess.mylasta.action.FessMessages> messageCode) {
                // Exercise the real body, which has no container to resolve against here.
                return super.resolveCallerMessage(messageCode);
            }
        };
        assertEquals(ToolsCallHandler.FALLBACK_INVALID_QUERY, assertDoesNotThrow(() -> handler.resolveCallerMessage(messages -> {})));
    }

    @Test
    public void testAnUnexpectedFailureIsStillRedacted() {
        // The narrower arm must not have widened the caller-directed set: anything that is not
        // an InvalidQueryException keeps its correlation id.
        final ToolsCallHandler handler =
                new ToolsCallHandler(List.of(new RejectingTool(new IllegalStateException("org.opensearch.internal detail /var/lib/fess"))));
        final Map<String, Object> result = handler.handle(contextWithParams(Map.of("name", "search", "arguments", Map.of("q", "x"))));
        assertEquals(Boolean.TRUE, result.get("isError"));
        final String text = (String) ((Map<?, ?>) ((List<?>) result.get("content")).get(0)).get("text");
        assertCarriesCorrelationId(text);
        assertFalse(text.contains("/var/lib/fess"), "an unexpected failure must stay redacted");
    }

    @Test
    public void testStartPastTheResultOffsetLimitIsAToolExecutionErrorNotACorrelationId() {
        // ResultOffsetExceededException is the caller's own start value past
        // query.max.search.result.offset. /api/v2/search answers it with invalid_request and the
        // message bundle's "No more results can be displayed."; the catch-all used to answer a bare
        // error_code and a WARN stack trace instead.
        final java.util.concurrent.atomic.AtomicReference<org.lastaflute.web.validation.VaMessenger<org.codelibs.fess.mylasta.action.FessMessages>> asked =
                new java.util.concurrent.atomic.AtomicReference<>();
        final ToolsCallHandler handler = new ToolsCallHandler(
                List.of(new RejectingTool(new ResultOffsetExceededException("The number of result size is exceeded.")))) {
            @Override
            protected String resolveCallerMessage(
                    final org.lastaflute.web.validation.VaMessenger<org.codelibs.fess.mylasta.action.FessMessages> messageCode) {
                asked.set(messageCode);
                return "No more results can be displayed.";
            }
        };
        final Map<String, Object> result =
                assertDoesNotThrow(() -> handler.handle(contextWithParams(Map.of("name", "search", "arguments", Map.of("q", "x")))));
        assertEquals(Boolean.TRUE, result.get("isError"), result.toString());
        final String text = (String) ((Map<?, ?>) ((List<?>) result.get("content")).get(0)).get("text");
        assertEquals("No more results can be displayed.", text);
        assertFalse(text.contains("error_code"), "the caller must not get a correlation id for its own start value");
        final org.codelibs.fess.mylasta.action.FessMessages messages = new org.codelibs.fess.mylasta.action.FessMessages();
        asked.get().message(messages);
        assertTrue(messages.hasMessageOf(org.lastaflute.core.message.UserMessages.GLOBAL_PROPERTY_KEY,
                org.codelibs.fess.mylasta.action.FessMessages.ERRORS_result_size_exceeded));
    }

    private static SearchEngineUnavailableException searchEngineRefused() {
        return new SearchEngineUnavailableException("The search engine is out of capacity.",
                new IllegalStateException("circuit_breaking_exception at node es01"));
    }

    private static void assertReportedAsUnavailable(final Map<String, Object> result) {
        assertEquals(Boolean.TRUE, result.get("isError"), result.toString());
        assertFalse(result.containsKey("structuredContent"), "an error result carries no structuredContent: " + result);
        final String text = (String) ((Map<?, ?>) ((List<?>) result.get("content")).get(0)).get("text");
        assertTrue(text.contains("temporarily unavailable"), text);
        assertTrue(text.contains("retry later"), text);
        assertFalse(text.contains("error_code"), "this is not an unexpected failure: " + text);
        assertFalse(text.contains("es01"), "the backend's message stays in the log: " + text);
    }

    @Test
    public void testSearchRefusedBySearchEngineIsReportedAsUnavailable() {
        final SearchTool tool = new SearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                throw searchEngineRefused();
            }
        };
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(tool));

        assertReportedAsUnavailable(handler.handle(contextWithParams(Map.of("name", "search", "arguments", Map.of("q", "fess")))));
    }

    @Test
    public void testGetDocumentRefusedBySearchEngineIsReportedAsUnavailable() {
        final GetDocumentTool tool = new GetDocumentTool() {
            @Override
            protected Map<String, Object> executeGetDocument(final String docId) {
                throw searchEngineRefused();
            }
        };
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(tool));

        assertReportedAsUnavailable(
                handler.handle(contextWithParams(Map.of("name", "get_document", "arguments", Map.of("doc_id", "abc123")))));
    }

    @Test
    public void testSearchEngineUnavailableIsOneWarnLineWithTheStackTraceAtDebug() {
        final StubTool tool = new StubTool() {
            @Override
            public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
                throw searchEngineRefused();
            }
        };
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(tool));

        final List<LogEvent> events =
                LogCapture.capture(ToolsCallHandler.class, () -> handler.handle(contextWithParams(Map.of("name", "echo"))));

        final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
        assertEquals(1, warnings.size(), events.toString());
        assertEquals(Level.WARN, warnings.get(0).getLevel());
        assertEquals("[MCP] Tool 'echo' could not be answered: The search engine is out of capacity.",
                warnings.get(0).getMessage().getFormattedMessage());
        assertEquals(null, warnings.get(0).getThrown(), "no stack trace at WARN");
        assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.DEBUG && e.getThrown() instanceof SearchEngineUnavailableException),
                "the stack trace is kept at DEBUG");
    }

    /** What the engine client throws, unwrapped and unlogged by Fess, when nothing listens on the engine's port. */
    private static CurlException connectionRefused() {
        return new CurlException("Failed to access to http://es01:9200/fess.search/_search",
                new java.net.ConnectException("Connection refused"));
    }

    private static GetDocumentTool getDocumentFailingWith(final RuntimeException failure) {
        return new GetDocumentTool() {
            @Override
            protected Map<String, Object> executeGetDocument(final String docId) {
                throw failure;
            }
        };
    }

    @Test
    public void testGetDocumentWithARefusedConnectionIsReportedAsUnavailable() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(getDocumentFailingWith(connectionRefused())));

        assertReportedAsUnavailable(
                handler.handle(contextWithParams(Map.of("name", "get_document", "arguments", Map.of("doc_id", "abc123")))));
    }

    @Test
    public void testGetDocumentWithNoAvailableNodeIsReportedAsUnavailable() {
        final ToolsCallHandler handler = new ToolsCallHandler(
                List.of(getDocumentFailingWith(new NodeUnavailableException("All nodes are unavailable: http://es01:9200"))));

        assertReportedAsUnavailable(
                handler.handle(contextWithParams(Map.of("name", "get_document", "arguments", Map.of("doc_id", "abc123")))));
    }

    @Test
    public void testUnreachableSearchEngineIsOneWarnLineNamingTheCause() {
        final ToolsCallHandler handler = new ToolsCallHandler(List.of(getDocumentFailingWith(connectionRefused())));

        final List<LogEvent> events = LogCapture.capture(ToolsCallHandler.class,
                () -> handler.handle(contextWithParams(Map.of("name", "get_document", "arguments", Map.of("doc_id", "abc123")))));

        final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
        assertEquals(1, warnings.size(), events.toString());
        assertEquals("[MCP] Tool 'get_document' could not be answered: java.net.ConnectException: Connection refused",
                warnings.get(0).getMessage().getFormattedMessage());
        assertEquals(null, warnings.get(0).getThrown(), "no stack trace at WARN");
        assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.DEBUG && e.getThrown() instanceof CurlException),
                "the stack trace is kept at DEBUG");
    }

    @Test
    public void testAnUnknownHostIsLoggedWithItsClassName() {
        // The innermost message of an unknown host is the host name alone, which does not say what failed.
        final ToolsCallHandler handler =
                new ToolsCallHandler(List.of(getDocumentFailingWith(new CurlException("Failed to access to http://search01.invalid:9200/",
                        new java.net.UnknownHostException("search01.invalid")))));

        final List<LogEvent> events = LogCapture.capture(ToolsCallHandler.class,
                () -> handler.handle(contextWithParams(Map.of("name", "get_document", "arguments", Map.of("doc_id", "abc123")))));

        assertTrue(events.stream()
                .anyMatch(e -> e.getLevel() == Level.WARN && e.getMessage()
                        .getFormattedMessage()
                        .equals("[MCP] Tool 'get_document' could not be answered: java.net.UnknownHostException: search01.invalid")),
                events.toString());
    }
}
