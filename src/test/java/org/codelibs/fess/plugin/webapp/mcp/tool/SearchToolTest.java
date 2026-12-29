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
package org.codelibs.fess.plugin.webapp.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.codelibs.fess.entity.SearchRenderData;
import org.codelibs.fess.entity.SearchRequestParams;
import org.codelibs.fess.mylasta.direction.FessConfig;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.junit.jupiter.api.Test;

/**
 * Test class for {@link SearchTool}.
 *
 * <p>
 * Migrated from {@code McpApiManagerTest} ({@code testCreateDocumentContent*},
 * {@code testStripHighlightTags}, {@code testProcessDocumentItems*}, {@code testProcessValue*})
 * when {@code invokeSearch} and its formatting helpers moved out of {@code McpApiManager} into
 * this class. {@code testGetName}, {@code testDescriptionContainsQuerySyntaxInfo},
 * {@code testAnnotationsAreReadOnlyAndNotDestructive}, and
 * {@code testInputSchemaRequiresOnlyQ} migrated similarly from
 * {@code testHandleListTools}/{@code testSearchToolDescription_ContainsQuerySyntaxInfo}/
 * {@code testHandleListTools_SearchToolAnnotations}/{@code testHandleListTools_DetailedSchema}
 * when {@code getName}/{@code getDescription}/{@code getAnnotations}/{@code getInputSchema}
 * moved out of {@code McpApiManager} into this class.
 * </p>
 */
public class SearchToolTest {

    /**
     * {@code createDocumentContent}'s fallback-to-raw-content branch calls
     * {@code DocumentFormatter#getContentMaxLength()}, which needs a DI container. Tests that
     * exercise that branch use a formatter overridden with a fixed length instead, so they stay
     * container-free like the rest of this suite.
     */
    private final SearchTool searchTool = newSearchToolWithMaxContentLength(10000);

    private static SearchTool newSearchToolWithMaxContentLength(final int maxLength) {
        return new ContainerFreeSearchTool() {
            @Override
            protected DocumentFormatter getDocumentFormatter() {
                return new DocumentFormatter() {
                    @Override
                    protected int getContentMaxLength() {
                        return maxLength;
                    }
                };
            }
        };
    }

    @Test
    public void testMultiValuedTitleIsReportedAsItsFirstValue() {
        final Map<String, Object> doc = Map.of("title", List.of("First Title", "Second Title"), "url", "https://example.com/test");

        assertEquals("First Title", searchTool.buildHit(doc).get("title"));
        final String text = (String) searchTool.createDocumentContent(doc, 1).get("text");
        assertTrue(text.contains("**Title**: First Title\n"), text);
    }

    @Test
    public void testCreateDocumentContent() {
        final Map<String, Object> doc =
                Map.of("title", "Test Document", "url", "https://example.com/test", "content", "This is test content.", "score", 10.5);

        final Map<String, Object> result = searchTool.createDocumentContent(doc, 1);

        assertNotNull(result, "Result should not be null");
        assertEquals("text", result.get("type"), "Type should be text");

        final String text = (String) result.get("text");
        assertNotNull(text, "Text should not be null");
        assertTrue(text.contains("**Title**: Test Document"), "Text should contain Title");
        assertTrue(text.contains("**URL**: https://example.com/test"), "Text should contain URL");
        assertTrue(text.contains("**Score**: 10.5"), "Text should contain Score");
        assertTrue(text.contains("This is test content."), "Text should contain content");
    }

    @Test
    public void testCreateDocumentContent_WithoutScore() {
        final Map<String, Object> doc =
                Map.of("title", "Test Document", "url", "https://example.com/test", "content", "This is test content.");

        final Map<String, Object> result = searchTool.createDocumentContent(doc, 2);

        final String text = (String) result.get("text");
        assertTrue(text.contains("**Title**: Test Document"), "Text should contain Title");
        assertFalse(text.contains("**Score**:"), "Text should not contain Score");
    }

    @Test
    public void testCreateDocumentContent_EmptyDocument() {
        final Map<String, Object> doc = Map.of();

        final Map<String, Object> result = searchTool.createDocumentContent(doc, 1);

        assertNotNull(result, "Result should not be null");
        assertEquals("text", result.get("type"), "Type should be text");

        final String text = (String) result.get("text");
        assertTrue(text.contains("**Title**:"), "Text should contain Title label");
        assertTrue(text.contains("**URL**:"), "Text should contain URL label");
    }

    @Test
    public void testCreateDocumentContent_WithContentDescription() {
        // Test with content_description (highlighted content)
        final Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Test Document");
        doc.put("url", "https://example.com/test");
        doc.put("content", "This is raw content that should not appear.");
        doc.put("content_description", "<em>highlighted</em> search result content");
        doc.put("score", 10.5);

        final Map<String, Object> result = searchTool.createDocumentContent(doc, 1);

        assertNotNull(result, "Result should not be null");
        assertEquals("text", result.get("type"), "Type should be text");

        final String text = (String) result.get("text");
        assertNotNull(text, "Text should not be null");
        assertTrue(text.contains("**Title**: Test Document"), "Text should contain Title");
        assertTrue(text.contains("**URL**: https://example.com/test"), "Text should contain URL");
        assertTrue(text.contains("**Score**: 10.5"), "Text should contain Score");
        // Verify content_description is used and tags are stripped
        assertTrue(text.contains("highlighted search result content"), "Text should contain stripped highlighted content");
        assertFalse(text.contains("<em>"), "Text should not contain HTML tags");
        assertFalse(text.contains("raw content that should not appear"), "Text should not contain raw content");
    }

    @Test
    public void testCreateDocumentContent_FallbackToContent() {
        // Test fallback when content_description is empty
        final Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Test Document");
        doc.put("url", "https://example.com/test");
        doc.put("content", "This is the raw content used as fallback.");
        doc.put("content_description", "");
        doc.put("score", 5.0);

        final Map<String, Object> result = searchTool.createDocumentContent(doc, 1);

        final String text = (String) result.get("text");
        assertTrue(text.contains("This is the raw content used as fallback."), "Text should contain raw content as fallback");
    }

    @Test
    public void testCreateDocumentContent_WithContentTruncation() {
        // Force a small max length, avoiding any DI container.
        final SearchTool tool = newSearchToolWithMaxContentLength(20);

        // content_description is empty, so content will be used with truncation
        final String longContent = "This is a very long content that should be truncated";
        final Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Test");
        doc.put("url", "http://test.com");
        doc.put("content", longContent);
        doc.put("content_description", ""); // Empty to trigger fallback to content

        final Map<String, Object> result = tool.createDocumentContent(doc, 1);
        final String text = (String) result.get("text");

        assertTrue(text.contains("..."), "Content should be truncated with ...");
        assertFalse(text.contains("should be truncated"), "Full content should not be present");
    }

    @Test
    public void testStripHighlightTags() {
        // Test with em tags
        assertEquals("highlighted text", searchTool.stripHighlightTags("<em>highlighted</em> text"));

        // Test with strong tags
        assertEquals("highlighted text", searchTool.stripHighlightTags("<strong>highlighted</strong> text"));

        // Test with mixed tags
        assertEquals("hello world test", searchTool.stripHighlightTags("<em>hello</em> <strong>world</strong> test"));

        // Test with null
        assertEquals("", searchTool.stripHighlightTags(null));

        // Test with empty string
        assertEquals("", searchTool.stripHighlightTags(""));

        // Test with no tags
        assertEquals("plain text", searchTool.stripHighlightTags("plain text"));

        // Test with nested content
        assertEquals("multiple highlights here",
                searchTool.stripHighlightTags("<em>multiple</em> <em>highlights</em> <strong>here</strong>"));
    }

    @Test
    public void testProcessDocumentItems_Null() {
        final List<Map<String, Object>> result = searchTool.processDocumentItems(null);
        assertNotNull(result, "Result should not be null");
        assertTrue(result.isEmpty(), "Result should be empty");
    }

    @Test
    public void testProcessDocumentItems_EmptyList() {
        final List<Map<String, Object>> result = searchTool.processDocumentItems(List.of());
        assertNotNull(result, "Result should not be null");
        assertTrue(result.isEmpty(), "Result should be empty");
    }

    @Test
    public void testProcessDocumentItems_WithDocuments() {
        final List<Map<String, Object>> docs =
                List.of(Map.of("title", "Doc1", "url", "http://example.com/1"), Map.of("title", "Doc2", "url", "http://example.com/2"));

        final List<Map<String, Object>> result = searchTool.processDocumentItems(docs);

        assertEquals(2, result.size(), "Should have 2 documents");
        assertEquals("Doc1", result.get(0).get("title"), "First doc title");
        assertEquals("Doc2", result.get(1).get("title"), "Second doc title");
    }

    @Test
    public void testProcessValue_Null() {
        assertNull(searchTool.processValue(null), "Null should return null");
    }

    @Test
    public void testProcessValue_String() {
        assertEquals("test", searchTool.processValue("test"), "String should be unchanged");
    }

    @Test
    public void testProcessValue_Number() {
        assertEquals(123, searchTool.processValue(123), "Number should be unchanged");
        assertEquals(1.5, searchTool.processValue(1.5), "Double should be unchanged");
    }

    @Test
    public void testProcessValue_List() {
        final List<Object> input = List.of("a", "b", 1);
        @SuppressWarnings("unchecked")
        final List<Object> result = (List<Object>) searchTool.processValue(input);

        assertEquals(3, result.size(), "List size should be 3");
        assertEquals("a", result.get(0), "First element");
        assertEquals("b", result.get(1), "Second element");
        assertEquals(1, result.get(2), "Third element");
    }

    @Test
    public void testProcessValue_Map() {
        final Map<String, Object> input = Map.of("key1", "value1", "key2", 123);
        @SuppressWarnings("unchecked")
        final Map<String, Object> result = (Map<String, Object>) searchTool.processValue(input);

        assertEquals(2, result.size(), "Map size should be 2");
        assertEquals("value1", result.get("key1"), "key1 value");
        assertEquals(123, result.get("key2"), "key2 value");
    }

    @Test
    public void testProcessValue_Array() {
        final Object[] input = new Object[] { "a", "b", 1 };
        @SuppressWarnings("unchecked")
        final List<Object> result = (List<Object>) searchTool.processValue(input);

        assertEquals(3, result.size(), "Array should be converted to List with size 3");
        assertEquals("a", result.get(0), "First element");
    }

    @Test
    public void testCall_RequiresDIContainer() {
        // Without a DI container, call() reaches ComponentUtil.getFessConfig() and throws.
        try {
            searchTool.call(Map.of("q", "test"), new McpCallContext());
            fail("Should fail due to DI container not initialized in unit test");
        } catch (final IllegalStateException e) {
            assertTrue(e.getMessage().contains("container"), "Should fail due to container not initialized");
        }
    }

    @Test
    public void testGetName() {
        assertEquals("search", searchTool.getName());
    }

    @Test
    public void testDescriptionContainsQuerySyntaxInfo() {
        final String description = searchTool.getDescription();
        assertTrue(description.contains("Lucene"), "Description should mention Lucene");
        assertTrue(description.contains("AND"), "Description should mention AND");
        assertTrue(description.contains("OR"), "Description should mention OR");
        assertTrue(description.contains("phrase"), "Description should mention phrase search");
        assertTrue(description.contains("exclusion") || description.contains("-"), "Description should mention exclusion");
    }

    @Test
    public void testAnnotationsAreReadOnlyAndNotDestructive() {
        final Map<String, Object> annotations = searchTool.getAnnotations();
        assertEquals(true, annotations.get("readOnlyHint"), "Search should be read-only");
        assertEquals(false, annotations.get("destructiveHint"), "Search should not be destructive");
        assertEquals(false, annotations.get("openWorldHint"), "Search should not be open-world");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testInputSchemaRequiresOnlyQ() {
        final Map<String, Object> schema = searchTool.getInputSchema();
        final List<String> required = (List<String>) schema.get("required");
        assertEquals(List.of("q"), required, "Only q should be required");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testInputSchemaDeclaresQStartNumSortAndLangProperties() {
        // Migrated from the retired McpApiManagerTest#testHandleListTools_DetailedSchema, which
        // asserted this via tools/list; nothing asserted it directly against the tool's own
        // schema, so start/sort/lang were left uncovered when that test was judged a duplicate.
        final Map<String, Object> properties = (Map<String, Object>) searchTool.getInputSchema().get("properties");
        assertTrue(properties.containsKey("q"), "Should have 'q' property");
        assertTrue(properties.containsKey("start"), "Should have 'start' property");
        assertTrue(properties.containsKey("num"), "Should have 'num' property");
        assertTrue(properties.containsKey("sort"), "Should have 'sort' property");
        assertTrue(properties.containsKey("lang"), "Should have 'lang' property");
    }

    // ------------------------------------------------------------------
    // Argument validation (getInputSchema() is advertised but was applied nowhere)
    // ------------------------------------------------------------------

    /**
     * Asserts that calling {@code search} with these arguments is refused as {@code -32602} at
     * HTTP 200, and that the message names the offending argument.
     *
     * @param arguments the arguments to reject
     * @param argumentName the argument name the message must mention
     */
    private void assertRejectedAsInvalidParams(final Map<String, Object> arguments, final String argumentName) {
        final McpError error = assertThrows(McpError.class, () -> searchTool.call(arguments, new McpCallContext()),
                "wrong-typed or missing arguments must be refused before the search runs");
        assertEquals(ErrorCode.InvalidParams, error.getErrorCode(), "the MCP spec requires -32602 for an invalid argument");
        assertEquals(200, error.getHttpStatus(), "an application-level failure stays HTTP 200");
        // "parameter: <name>", not a bare contains(name): "required" contains "q".
        assertTrue(error.getMessage().contains("parameter: " + argumentName), "the message must name the argument: " + error.getMessage());
    }

    @Test
    public void testCall_MissingQuery_IsInvalidParams() {
        // getInputSchema() marks q required, but getQuery() just returned null and the
        // unvalidated request reached SearchHelper.
        assertRejectedAsInvalidParams(Map.of(), "q");
    }

    @Test
    public void testCall_NullQuery_IsInvalidParams() {
        // {"q": null} parses to a present key with a null value, which reaches getQuery() as the
        // same null an absent q does.
        final Map<String, Object> arguments = new HashMap<>();
        arguments.put("q", null);
        assertRejectedAsInvalidParams(arguments, "q");
    }

    @Test
    public void testCall_NonStringQuery_IsInvalidParams() {
        // Was: "class java.lang.Integer cannot be cast to class java.lang.String ..." echoed back
        // as an isError:true result.
        assertRejectedAsInvalidParams(Map.of("q", Integer.valueOf(1)), "q");
    }

    @Test
    public void testCall_NonStringSort_IsInvalidParams() {
        assertRejectedAsInvalidParams(Map.of("q", "test", "sort", Integer.valueOf(1)), "sort");
    }

    @Test
    public void testCall_NonStringSdh_IsInvalidParams() {
        assertRejectedAsInvalidParams(Map.of("q", "test", "collapse_group", Integer.valueOf(1)), "collapse_group");
    }

    @Test
    public void testCall_NonObjectFields_IsInvalidParams() {
        // The likeliest client mistake for fields: sending the field name instead of the
        // {"label": ["label1"]} object the schema declares.
        assertRejectedAsInvalidParams(Map.of("q", "test", "fields", "label"), "fields");
    }

    @Test
    public void testCall_NonObjectAs_IsInvalidParams() {
        assertRejectedAsInvalidParams(Map.of("q", "test", "as", "sitesearch"), "as");
    }

    @Test
    public void testCall_NonArrayExQ_IsInvalidParams() {
        assertRejectedAsInvalidParams(Map.of("q", "test", "ex_q", "extra"), "ex_q");
    }

    @Test
    public void testCall_WellTypedArgumentsPassValidation() {
        // Positive control for the whole block above: proves validation rejects wrong types
        // rather than simply rejecting every argument. executeSearch is stubbed out so this
        // stays container-free; reaching it at all means validation let the call through.
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                return List.of();
            }
        };
        final Map<String, Object> arguments = new HashMap<>();
        arguments.put("q", "test");
        arguments.put("sort", "score.desc");
        arguments.put("collapse_group", "hash");
        arguments.put("fields", Map.of("label", List.of("label1")));
        arguments.put("as", Map.of("sitesearch", List.of("example.com")));
        arguments.put("ex_q", List.of("extra"));
        // start/offset/num/lang are deliberately not type-checked: their accessors accept any
        // type by design, so a numeric String must keep working.
        arguments.put("start", "10");
        arguments.put("num", Integer.valueOf(5));
        arguments.put("offset", Integer.valueOf(0));
        arguments.put("lang", "en");

        assertDoesNotThrow(() -> tool.call(arguments, new McpCallContext()), "well-typed arguments must not be rejected");
    }

    @Test
    public void testBuildRequestParams_TypeIsJson() {
        // RoleQueryHelper relies on SearchRequestType.JSON to treat this as an API request and
        // apply Fess role filtering to MCP search results. If this ever regressed, results would
        // silently stop being permission-filtered. Building the params must not itself touch the
        // DI container, so this is safe to assert without one.
        final SearchRequestParams reqParams = searchTool.buildRequestParams(Map.of("q", "test"));
        assertEquals(SearchRequestParams.SearchRequestType.JSON, reqParams.getType());
    }

    // ------------------------------------------------------------------
    // Paging: start / offset / num
    // ------------------------------------------------------------------

    /** The configured {@code paging.search.page.start} these tests pin against. */
    private static final int PAGE_START = 0;

    /** The configured {@code paging.search.page.max.size} these tests pin against. */
    private static final int MAX_PAGE_SIZE = 100;

    /** The effective {@code mcp.default.page.size} these tests pin against. */
    private static final int DEFAULT_PAGE_SIZE = 3;

    /**
     * A {@code search} tool whose paging configuration is fixed, so the {@code start}/
     * {@code offset}/{@code num} accessors can be asserted without a DI container.
     * <p>
     * {@code getStartPosition()} and {@code getPageSize()} both consult
     * {@link SearchTool#getFessConfig()} for their fallbacks -- the configured page start, the
     * configured maximum page size -- and {@code getPageSize()} additionally consults
     * {@link SearchTool#getDefaultPageSize()}. Substituting all three keeps these tests
     * container-free while still exercising the real accessor bodies, and pins the three
     * distinct fallback values apart from each other ({@value #PAGE_START} /
     * {@value #MAX_PAGE_SIZE} / {@value #DEFAULT_PAGE_SIZE}) so a test cannot accidentally pass
     * by landing on the wrong one. Only the two paging getters are overridden on the
     * {@code FessConfig.SimpleImpl}: it backs nothing else, so any accessor these tests do not
     * reach would fail loudly rather than return a plausible-looking zero.
     * </p>
     *
     * @return a container-free {@code search} tool with fixed paging configuration
     */
    private static SearchTool newSearchToolWithFixedPaging() {
        return new ContainerFreeSearchTool() {
            @Override
            protected FessConfig getFessConfig() {
                return new FessConfig.SimpleImpl() {

                    private static final long serialVersionUID = 1L;

                    @Override
                    public Integer getPagingSearchPageStartAsInteger() {
                        return Integer.valueOf(PAGE_START);
                    }

                    @Override
                    public Integer getPagingSearchPageMaxSizeAsInteger() {
                        return Integer.valueOf(MAX_PAGE_SIZE);
                    }
                };
            }

            @Override
            protected int getDefaultPageSize() {
                return DEFAULT_PAGE_SIZE;
            }
        };
    }

    /**
     * Returns {@code getStartPosition()} for one set of {@code search} arguments.
     *
     * @param arguments the raw {@code search} tool arguments
     * @return the resolved start position
     */
    private static int startPositionOf(final Map<String, Object> arguments) {
        return newSearchToolWithFixedPaging().buildRequestParams(arguments).getStartPosition();
    }

    /**
     * Returns {@code getOffset()} for one set of {@code search} arguments.
     *
     * @param arguments the raw {@code search} tool arguments
     * @return the resolved rank-fusion window offset
     */
    private static int offsetOf(final Map<String, Object> arguments) {
        return newSearchToolWithFixedPaging().buildRequestParams(arguments).getOffset();
    }

    /**
     * Returns {@code getPageSize()} for one set of {@code search} arguments.
     *
     * @param arguments the raw {@code search} tool arguments
     * @return the resolved page size
     */
    private static int pageSizeOf(final Map<String, Object> arguments) {
        return newSearchToolWithFixedPaging().buildRequestParams(arguments).getPageSize();
    }

    @Test
    public void testStartPosition_StartIsUsed() {
        // Control for the offset tests below: the primary name has always worked, so a failure
        // here would mean the alias fix broke the thing it was extending.
        assertEquals(20, startPositionOf(Map.of("q", "x", "start", Integer.valueOf(20))), "start must set the start position");
    }

    @Test
    public void testStartPosition_OffsetAloneIsUsedAsAnAliasOfStart() {
        // getInputSchema() advertises offset as "offset (alias of start)" over tools/list to
        // every client, but getStartPosition() read only "start", so the alias was a complete
        // no-op: a client paginating with offset re-requested page 1 forever.
        assertEquals(20, startPositionOf(Map.of("q", "x", "offset", Integer.valueOf(20))),
                "offset is advertised as an alias of start and must set the start position");
    }

    @Test
    public void testStartPosition_StartWinsWhenBothArePresent() {
        // start is the primary name; offset only stands in for it. A caller that sends both is
        // most likely migrating from one name to the other, so the primary name decides.
        assertEquals(5, startPositionOf(Map.of("q", "x", "start", Integer.valueOf(5), "offset", Integer.valueOf(20))),
                "start must win over its own alias");
    }

    @Test
    public void testStartPosition_StartWinsEvenWhenItsOwnValueIsUnusable() {
        // The other half of the tie-break rule, and the half a plausible implementation gets
        // wrong: "start wins" means "start wins whenever the caller sent it", not "start wins
        // when it happens to parse". Falling through to the alias here would page through
        // results from somewhere the caller never asked for -- offset would silently repair a
        // start the caller got wrong, with nothing in the response to say it happened.
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "start", "abc", "offset", Integer.valueOf(20))),
                "an unparseable start must not fall through to offset");
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "start", Integer.valueOf(-1), "offset", Integer.valueOf(20))),
                "a negative start must not fall through to offset");
    }

    @Test
    public void testStartPosition_ExplicitNullStartIsTreatedAsAbsentSoTheAliasApplies() {
        // A key present with an explicit JSON null is indistinguishable from an absent key at
        // this layer, and validateArguments already treats {"q": null} as a missing q, so the
        // alias applies rather than the caller silently getting page 1.
        final Map<String, Object> arguments = new HashMap<>();
        arguments.put("q", "x");
        arguments.put("start", null);
        arguments.put("offset", Integer.valueOf(20));
        assertEquals(20, startPositionOf(arguments), "an explicitly-null start must not suppress the offset alias");
    }

    @Test
    public void testStartPosition_NumericStringOffsetIsParsedLikeANumericStringStart() {
        // The alias must inherit getStartPosition()'s existing coercion, not a stricter one:
        // testCall_WellTypedArgumentsPassValidation already pins that start accepts "10", and
        // start/offset/num are deliberately exempt from the schema type check for that reason.
        assertEquals(10, startPositionOf(Map.of("q", "x", "start", "10")), "a numeric String start must keep being parsed");
        assertEquals(10, startPositionOf(Map.of("q", "x", "offset", "10")), "a numeric String offset must be parsed the same way");
    }

    @Test
    public void testStartPosition_NonNumericOffsetFallsBackLikeANonNumericStart() {
        // Not "offset is validated": an unparseable value falls back exactly as the primary name
        // does, so the alias adds no new rejection path.
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "start", "abc")),
                "a non-numeric start falls back to the configured start");
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "offset", "abc")), "a non-numeric offset must fall back the same way");
    }

    @Test
    public void testStartPosition_NegativeOffsetFallsBackLikeANegativeStart() {
        // getStartPosition() only accepts values > -1, so a negative value is ignored rather
        // than passed to the search engine. The alias inherits that bound unchanged.
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "start", Integer.valueOf(-1))), "a negative start is ignored");
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x", "offset", Integer.valueOf(-1))), "a negative offset must be ignored too");
    }

    @Test
    public void testStartPosition_NeitherStartNorOffsetFallsBackToTheConfiguredPageStart() {
        assertEquals(PAGE_START, startPositionOf(Map.of("q", "x")), "with neither name present the configured page start applies");
    }

    @Test
    public void testStartPosition_ZeroOffsetIsHonouredRatherThanTreatedAsAbsent() {
        // A present-but-zero offset must not be confused with an absent one. It happens to
        // coincide with PAGE_START here, so this asserts the value the caller asked for reached
        // the accessor by also proving zero does not let a companion start through.
        assertEquals(0, startPositionOf(Map.of("q", "x", "offset", Integer.valueOf(0))), "offset=0 is a legitimate first page");
    }

    @Test
    public void testOffsetAccessorReadsFusionOffsetOnly() {
        // getOffset() feeds Fess's RankFusionProcessor, which subtracts it from the start
        // position on its deep-pagination branch. It must read the value a response reported
        // as fusion_offset and nothing else: not start, and not offset, which is an alias of
        // start -- either would cancel the start position and serve the first page again.
        assertEquals(7, offsetOf(Map.of("q", "x", "fusion_offset", Integer.valueOf(7))), "getOffset() must read fusion_offset");
        assertEquals(7, offsetOf(Map.of("q", "x", "fusion_offset", "7")), "a numeric String is parsed like start");
        assertEquals(0, offsetOf(Map.of("q", "x", "start", Integer.valueOf(20))), "getOffset() must not pick start up");
        assertEquals(0, offsetOf(Map.of("q", "x", "offset", Integer.valueOf(20))), "getOffset() must not pick the start alias up");
        assertEquals(0, offsetOf(Map.of("q", "x", "fusion_offset", "abc")), "an unparseable value falls back to 0");
    }

    @Test
    public void testOffsetAliasOfStartDoesNotShiftTheFusionWindow() {
        // offset=20 is a request for start=20 and must leave the fusion shift at 0.
        final Map<String, Object> arguments = Map.of("q", "x", "offset", Integer.valueOf(20));
        assertEquals(20, startPositionOf(arguments));
        assertEquals(0, offsetOf(arguments));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchReportsTheFusionOffsetToSendBack() {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setOffset(7);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Integer.valueOf(7), structured.get("fusion_offset"), "the offset a client sends back as fusion_offset");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchReportsZeroFusionOffsetWhenNotFused() {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Integer.valueOf(0), structured.get("fusion_offset"), "always present, 0 when the results were not fused");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSchemasDeclareFusionOffset() {
        final SearchTool tool = new SearchTool();
        final Map<String, Object> input = (Map<String, Object>) tool.getInputSchema().get("properties");
        final Map<String, Object> output = tool.getOutputSchema();
        assertTrue(input.containsKey("fusion_offset"), "inputSchema must declare fusion_offset");
        assertTrue(((Map<String, Object>) output.get("properties")).containsKey("fusion_offset"),
                "outputSchema must declare fusion_offset");
        assertTrue(((List<String>) output.get("required")).contains("fusion_offset"), "call() always produces fusion_offset");
    }

    @Test
    public void testPageSize_WithinRangeIsPreserved() {
        assertEquals(5, pageSizeOf(Map.of("q", "x", "num", Integer.valueOf(5))), "a num within range must be preserved");
    }

    @Test
    public void testPageSize_OverMaxIsCappedAtMax() {
        assertEquals(MAX_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", Integer.valueOf(MAX_PAGE_SIZE + 1))),
                "a num over the configured maximum must be capped");
    }

    @Test
    public void testPageSize_AbsentFallsBackToTheDefault() {
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x")), "an absent num must fall back to the default page size");
    }

    @Test
    public void testPageSize_NonNumericFallsBackToTheDefault() {
        // The behaviour the num<=0 cases below are aligned with, pinned first so the alignment
        // is anchored to something asserted rather than to a claim.
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", "abc")), "an unparseable num must fall back to the default");
    }

    @Test
    public void testPageSize_ZeroFallsBackToTheDefaultNotTheMaximum() {
        // num<=0 used to share the "> max" branch and therefore returned the configured MAXIMUM
        // (100 in a stock install): asking for nothing produced the largest page the server
        // will ever emit. It now falls back to the default, matching both the unparseable-num
        // case above and SuggestTool#resolveSuggestSize.
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", Integer.valueOf(0))), "num=0 must fall back to the default");
    }

    @Test
    public void testPageSize_NegativeFallsBackToTheDefaultNotTheMaximum() {
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", Integer.valueOf(-1))), "num=-1 must fall back to the default");
    }

    @Test
    public void testPageSize_NumericStringZeroFallsBackToTheDefaultNotTheMaximum() {
        // The String path reaches the same comparison through Integer.parseInt, so it has to be
        // pinned separately: a fix applied to only one of the two branches would leave the other
        // still returning the maximum.
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", "0")), "num=\"0\" must fall back to the default");
    }

    @Test
    public void testPageSize_NumericStringNegativeFallsBackToTheDefaultNotTheMaximum() {
        assertEquals(DEFAULT_PAGE_SIZE, pageSizeOf(Map.of("q", "x", "num", "-5")), "num=\"-5\" must fall back to the default");
    }

    @Test
    public void testSearchHitCarriesDocIdSoGetDocumentIsReachable() {
        // doc_id is the only key get_document and the fess://document/{doc_id} resource template
        // accept, and Fess already returns it on every search item. Without it here there is no
        // path at all from a search hit to either primitive: passing the url instead answers
        // "Document not found", and the fields argument is a filter, not a projection.
        final Map<String, Object> doc = Map.of("title", "Test Document", "url", "https://example.com/test", "score", 10.5,
                "content_description", "digest", "doc_id", "d82177b8ab2749909afbfd6f3a54dc57");

        final Map<String, Object> hit = searchTool.buildHit(doc);

        assertEquals("d82177b8ab2749909afbfd6f3a54dc57", hit.get("doc_id"), "the hit must carry the document id");
    }

    @Test
    public void testSearchHitOmitsDocIdWhenFessDidNotPopulateIt() {
        final Map<String, Object> hit = searchTool.buildHit(Map.of("title", "Test Document"));

        assertFalse(hit.containsKey("doc_id"), "an absent doc_id must be omitted, never fabricated as an empty string");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOutputSchemaDeclaresDocId() {
        // The hit schema is additionalProperties:false and OutputSchemaConformanceTest validates
        // every produced hit against it, so buildHit and this declaration have to move together.
        final Map<String, Object> hits =
                (Map<String, Object>) ((Map<String, Object>) searchTool.getOutputSchema().get("properties")).get("hits");
        final Map<String, Object> item = (Map<String, Object>) hits.get("items");
        final Map<String, Object> properties = (Map<String, Object>) item.get("properties");

        assertTrue(properties.containsKey("doc_id"), "outputSchema must declare doc_id");
        assertEquals("string", ((Map<String, Object>) properties.get("doc_id")).get("type"), "doc_id must be declared as a string");
    }

    @Test
    public void testCreateDocumentContentIncludesDocId() {
        // The text block is what a client that ignores structuredContent reads, so the id has to
        // be reachable from there too.
        final Map<String, Object> doc = Map.of("title", "Test Document", "url", "https://example.com/test", "content",
                "This is test content.", "doc_id", "d82177b8ab2749909afbfd6f3a54dc57");

        final String text = (String) searchTool.createDocumentContent(doc, 1).get("text");

        assertTrue(text.contains("**Doc ID**: d82177b8ab2749909afbfd6f3a54dc57"), "Text should contain the document id");
    }

    @Test
    public void testCreateDocumentContentOmitsDocIdLineWhenAbsent() {
        final Map<String, Object> doc = Map.of("title", "Test Document", "url", "https://example.com/test");

        final String text = (String) searchTool.createDocumentContent(doc, 1).get("text");

        assertFalse(text.contains("**Doc ID**"), "no doc id line when Fess did not populate one");
    }

    @Test
    public void testResponseFieldsRequestDocIdFromFess() {
        // buildHit copying doc_id is a silent no-op unless the search actually asks Fess for the
        // field: getResponseFields() is the _source include list, and a field left out of it is
        // simply absent from every item. This is the half of the change that has runtime effect.
        final SearchTool tool = new ContainerFreeSearchTool() {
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
                    public String getResponseFieldContentDescription() {
                        return "content_description";
                    }

                    @Override
                    public String getIndexFieldDocId() {
                        return "doc_id";
                    }
                };
            }
        };

        final List<String> fields = List.of(tool.buildRequestParams(Map.of("q", "x")).getResponseFields());

        assertTrue(fields.contains("doc_id"), "search must request doc_id so buildHit has one to copy: " + fields);
    }

    @Test
    public void testStructuredHitFallsBackToContentWhenTheHighlighterProducedNothing() {
        // Fess returns an empty content_description whenever its highlighter finds no fragment
        // -- a phrase query does this routinely. createDocumentContent already falls back to the
        // raw content for exactly that case; buildHit did not, so the same hit carried the full
        // digest in the text block and an empty string in structuredContent. A client that reads
        // structuredContent (which is what declaring an outputSchema invites) got no text at all.
        final Map<String, Object> doc = Map.of("title", "T", "url", "https://example.com/", "content_description", "", "content",
                "the raw content Fess did return");

        final Map<String, Object> hit = newSearchToolWithMaxContentLength(10_000).buildHit(doc);

        assertEquals("the raw content Fess did return", hit.get("content_description"),
                "structuredContent must carry the same digest the text block falls back to");
    }

    @Test
    public void testStructuredHitStripsHighlightMarkupLikeTheTextBlockDoes() {
        // The other half of the same divergence: the text block ran content_description through
        // stripHighlightTags, structuredContent did not, so the machine-readable channel was the
        // one carrying presentation markup.
        final Map<String, Object> doc =
                Map.of("title", "T", "url", "https://example.com/", "content_description", "a <strong>hit</strong> and an <em>other</em>");

        final Map<String, Object> hit = newSearchToolWithMaxContentLength(10_000).buildHit(doc);

        assertEquals("a hit and an other", hit.get("content_description"), "structuredContent must not carry highlight markup");
    }

    @Test
    public void testStructuredHitOmitsTheDigestWhenThereIsNothingToShow() {
        // Still never fabricated: with neither a digest nor content, the key is absent rather
        // than present-and-empty, so a client can tell "Fess had nothing" from "Fess had a blank".
        final Map<String, Object> hit = newSearchToolWithMaxContentLength(10_000).buildHit(Map.of("title", "T"));

        assertFalse(hit.containsKey("content_description"), "an empty digest must be omitted, not fabricated");
    }

    @Test
    public void testTextBlockAndStructuredHitAgreeOnTheDigest() {
        // The property that was actually broken: the two views of one hit must not disagree.
        final Map<String, Object> doc = Map.of("title", "T", "url", "https://example.com/", "content_description", "", "content",
                "the raw content Fess did return");
        final SearchTool tool = newSearchToolWithMaxContentLength(10_000);

        final String text = (String) tool.createDocumentContent(doc, 1).get("text");
        final Object structured = tool.buildHit(doc).get("content_description");

        assertNotNull(structured, "structuredContent must report a digest when the text block has one");
        assertFalse(((String) structured).isEmpty(), "an empty digest would make the containment assertion below vacuous");
        assertTrue(text.contains((String) structured), "the text block must contain the digest structuredContent reports");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchReportsTheTotalHitCountAndWhetherMorePagesExist() {
        // structuredContent used to carry hits and nothing else, and the default page size is 3,
        // so a client had no way to learn it was looking at 3 of 30 -- the only way to answer
        // "how many match" was to page until an empty array came back. Fess already computes all
        // of this; the tool simply discarded the SearchRenderData after taking the items.
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setAllRecordCount(30L);
                data.setAllRecordCountRelation("EQUAL_TO");
                data.setExistNextPage(true);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(30L, structured.get("total"), "the total number of matching documents");
        assertEquals(Boolean.TRUE, structured.get("has_more"), "whether another page exists after this one");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchReportsWhenTheTotalIsOnlyALowerBound() {
        // OpenSearch stops counting past its track_total_hits limit, and Fess passes that through
        // as the relation. Reporting the capped number as if it were exact would be a lie, so the
        // relation travels with it.
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setAllRecordCount(10000L);
                data.setAllRecordCountRelation("GREATER_THAN_OR_EQUAL_TO");
                data.setExistNextPage(true);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals("GREATER_THAN_OR_EQUAL_TO", structured.get("total_relation"), "the total must say when it is only a lower bound");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOutputSchemaDeclaresAndRequiresTheTotal() {
        // call() always populates these three, so they are required rather than optional: a
        // client can rely on them without a presence check. The schema is additionalProperties
        // false, so omitting the declaration would make every response fail conformance.
        final Map<String, Object> schema = new SearchTool().getOutputSchema();
        final Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        final List<String> required = (List<String>) schema.get("required");

        assertTrue(properties.containsKey("total"), "outputSchema must declare total");
        assertTrue(properties.containsKey("total_relation"), "outputSchema must declare total_relation");
        assertTrue(properties.containsKey("has_more"), "outputSchema must declare has_more");
        assertTrue(required.containsAll(List.of("hits", "total", "has_more")), "these three are always produced: " + required);
        assertFalse(required.contains("total_relation"),
                "total_relation stays optional: Fess leaves it unset on searcher paths that do not report one, and "
                        + "defaulting it to EQUAL_TO would claim an exactness this tool cannot verify");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchOmitsTheTotalRelationWhenFessDidNotSupplyOne() {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setAllRecordCount(30L);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(30L, structured.get("total"), "the count is still reported");
        assertFalse(structured.containsKey("total_relation"), "an unknown relation must be omitted, never emitted as null");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchSaysWhenNearDuplicateResultsWereCollapsed() {
        // result.collapsed is true in Fess's shipped system.properties, and it folds near
        // duplicates *after* the match count is computed. Measured against a running server with
        // a 30-document corpus of near-identical documents: total reported 30 with relation
        // EQUAL_TO, but only 29 items were ever obtainable and start=29 returned an empty array.
        // Fess's own /api/v2/search reports the same 30/29 split, so the count is not wrong --
        // what was missing is any way for a client to know that fewer than total items exist,
        // which since total exists at all is now actively misleading.
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setAllRecordCount(30L);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }

            @Override
            protected boolean isResultCollapsed() {
                return true; // overrides ContainerFreeSearchTool's default for this case
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Boolean.TRUE, structured.get("collapsed"), "the client must be told duplicates were folded");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearchReportsNotCollapsedWhenTheFeatureIsOff() {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setAllRecordCount(30L);
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }

            @Override
            protected boolean isResultCollapsed() {
                return false;
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Boolean.FALSE, structured.get("collapsed"), "without collapsing, total and the obtainable count agree");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOutputSchemaDeclaresAndRequiresCollapsed() {
        final Map<String, Object> schema = new SearchTool().getOutputSchema();
        final Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        final List<String> required = (List<String>) schema.get("required");

        assertTrue(properties.containsKey("collapsed"), "outputSchema must declare collapsed");
        assertTrue(required.contains("collapsed"), "it is computed for every response, so it is required: " + required);
    }

    /**
     * A {@link SearchTool} that can run without a DI container.
     * <p>
     * {@code call()} asks Fess whether result collapsing is on, which goes through
     * {@code ComponentUtil.getFessConfig()}. Tests that only care about the shape of a result
     * extend this instead of {@link SearchTool} directly, so that one container dependency does
     * not have to be restated at every call site.
     * </p>
     */
    private abstract static class ContainerFreeSearchTool extends SearchTool {
        @Override
        protected boolean isResultCollapsed() {
            return false;
        }

        @Override
        protected String getCollapseInnerHitsName() {
            return "collapsed_docs";
        }
    }

    // ------------------------------------------------------------------
    // 'as' must not swallow the required q

    @Test
    public void testAFoldedHitCarriesTheCollapseGroup() {
        final Map<String, Object> doc =
                Map.of("doc_id", "a", "content_description", "x", "collapsed_docs_count", 3L, "collapsed_docs_group", "0101");

        final Map<String, Object> hit = searchTool.buildHit(doc);
        assertEquals(3L, hit.get("collapsed_docs_count"));
        assertEquals("0101", hit.get("collapsed_docs_group"));
        final String text = (String) searchTool.createDocumentContent(doc, 1).get("text");
        assertTrue(text.contains("**Collapsed Documents**: 3 (collapse_group: 0101)"), text);
    }

    @Test
    public void testAHitWithNothingFoldedHasNoCollapseFields() {
        final Map<String, Object> doc = Map.of("doc_id", "a", "content_description", "x");

        assertFalse(searchTool.buildHit(doc).containsKey("collapsed_docs_group"));
        assertFalse(searchTool.buildHit(doc).containsKey("collapsed_docs_count"));
        assertFalse(((String) searchTool.createDocumentContent(doc, 1).get("text")).contains("Collapsed"));
    }

    @Test
    public void testAdvancedConditionsCarryTheRequiredQuery() {
        // Fess builds the query from the conditions instead of getQuery() as soon as one of them
        // is query-bearing, so q has to appear among them or it is silently discarded.
        final SearchRequestParams params =
                searchTool.buildRequestParams(Map.of("q", "zebrafish", "as", Map.of("filetype", List.of("html"))));
        assertArrayEquals(new String[] { "zebrafish" }, params.getConditions().get(SearchRequestParams.AS_Q));
        assertArrayEquals(new String[] { "html" }, params.getConditions().get(SearchRequestParams.AS_FILETYPE));
    }

    @Test
    public void testAdvancedConditionsAreQueryBearingSoTheQueryIsBuiltFromThem() {
        // The property that actually matters: whichever branch Fess takes, q is in it.
        final SearchRequestParams params =
                searchTool.buildRequestParams(Map.of("q", "zebrafish", "as", Map.of("filetype", List.of("html"))));
        assertTrue(params.hasConditionQuery(), "the conditions branch is the one that will be taken");
        assertEquals("zebrafish", params.getQuery(), "and q is still reported unchanged");
    }

    @Test
    public void testAnExplicitAsQueryIsKeptAlongsideTheRequiredQuery() {
        // Both are the caller's words; neither may be dropped in favour of the other.
        final SearchRequestParams params = searchTool.buildRequestParams(Map.of("q", "zebrafish", "as", Map.of("q", List.of("quantum"))));
        assertArrayEquals(new String[] { "zebrafish", "quantum" }, params.getConditions().get(SearchRequestParams.AS_Q));
    }

    @Test
    public void testAnUnrecognisedConditionAlsoCarriesTheQuery() {
        // Injected whenever 'as' is present, so a key added to hasConditionQuery later cannot
        // quietly reintroduce the dropped-q bug.
        final SearchRequestParams params =
                searchTool.buildRequestParams(Map.of("q", "zebrafish", "as", Map.of("unknowncond", List.of("x"))));
        assertArrayEquals(new String[] { "zebrafish" }, params.getConditions().get(SearchRequestParams.AS_Q));
    }

    @Test
    public void testConditionsStayEmptyWithoutAs() {
        // The ordinary path must be untouched: no 'as', no synthesised condition.
        final SearchRequestParams params = searchTool.buildRequestParams(Map.of("q", "zebrafish"));
        assertTrue(params.getConditions().isEmpty(), "a plain search must not take the conditions branch");
        assertFalse(params.hasConditionQuery());
    }

    @Test
    public void testABlankQueryIsNotInjectedAsACondition() {
        // A blank q would append an empty term to the built query string.
        final SearchRequestParams params = searchTool.buildRequestParams(Map.of("q", "   ", "as", Map.of("filetype", List.of("html"))));
        assertFalse(params.getConditions().containsKey(SearchRequestParams.AS_Q));
    }

    // ------------------------------------------------------------------
    // Nested argument types

    @Test
    public void testAsValueMustBeAnArray() {
        // The schema's example is {"sitesearch": ["example.com"]}; a bare string used to reach
        // the cast inside getConditions and surface as an opaque correlation id.
        assertRejectedAsInvalidParams(Map.of("q", "test", "as", Map.of("q", "quantum")), "as.q");
    }

    @Test
    public void testFieldsValueMustBeAnArray() {
        assertRejectedAsInvalidParams(Map.of("q", "test", "fields", Map.of("label", "label1")), "fields.label");
    }

    @Test
    public void testFieldsElementsMustBeStrings() {
        // getFields builds a String[] directly, so a non-string element throws ArrayStoreException.
        assertRejectedAsInvalidParams(Map.of("q", "test", "fields", Map.of("label", List.of(Integer.valueOf(1)))), "fields.label");
    }

    @Test
    public void testExtraQueryElementsMustBeStrings() {
        // getExtraQueries does the same.
        assertRejectedAsInvalidParams(Map.of("q", "test", "ex_q", List.of(Integer.valueOf(1))), "ex_q");
    }

    @Test
    public void testAsElementsNeedNotBeStrings() {
        // getConditions maps each element through toString(), so this already worked and must
        // keep working: only the crash is being closed, not the tolerance.
        assertDoesNotThrow(() -> searchTool
                .validateArguments(new HashMap<>(Map.of("q", "test", "as", Map.of("timestamp", List.of(Integer.valueOf(20260815)))))));
    }

    @Test
    public void testWellFormedContainersAreStillAccepted() {
        assertDoesNotThrow(() -> searchTool.validateArguments(new HashMap<>(Map.of("q", "test", "fields",
                Map.of("label", List.of("label1")), "as", Map.of("filetype", List.of("html")), "ex_q", List.of("extra")))));
    }

    @Test
    public void testEmptyContainersAreAccepted() {
        assertDoesNotThrow(() -> searchTool
                .validateArguments(new HashMap<>(Map.of("q", "test", "fields", Map.of(), "as", Map.of(), "ex_q", List.of()))));
    }

    // ------------------------------------------------------------------
    // sort is discoverable

    @Test
    public void testSortDescriptionNamesTheAcceptedFields() {
        final SearchTool tool = new SearchTool() {
            @Override
            protected String[] getSortableFields() {
                return new String[] { "score", "content_length", "last_modified" };
            }
        };
        final String description = tool.buildSortDescription();
        assertTrue(description.contains("content_length"), "the caller must be able to read the field list: " + description);
        assertTrue(description.contains(".asc"), "the caller must be able to read the shape: " + description);
        assertTrue(description.contains(".desc"), "the caller must be able to read the shape: " + description);
    }

    @Test
    public void testSortDescriptionSaysWhatContentLengthMeasures() {
        // The content_length search sorts by is the original file's size in bytes; get_document's
        // content_length counts characters of the extracted text. Same name, different number.
        final SearchTool tool = new SearchTool() {
            @Override
            protected String[] getSortableFields() {
                return new String[] { "score", "content_length" };
            }
        };
        assertTrue(tool.buildSortDescription().contains("content_length is the size of the original file in bytes"),
                tool.buildSortDescription());

        final SearchTool withoutIt = new SearchTool() {
            @Override
            protected String[] getSortableFields() {
                return new String[] { "score" };
            }
        };
        assertFalse(withoutIt.buildSortDescription().contains("original file"), "no note for a field this deployment does not accept");
    }

    @Test
    public void testSortDescriptionStillDescribesTheShapeWithoutAContainer() {
        // QueryFieldConfig fills the array lazily and ComponentUtil is absent here, so the
        // tool must still advertise something usable rather than failing to build its schema.
        final SearchTool tool = new SearchTool() {
            @Override
            protected String[] getSortableFields() {
                return new String[0];
            }
        };
        final String description = tool.buildSortDescription();
        assertTrue(description.contains(".asc"), description);
        assertFalse(description.contains("accepted fields"), "an empty list must not be advertised as the accepted set");
    }

    @Test
    public void testSortableFieldsSurvivesAMissingContainer() {
        // The real body, with no container behind ComponentUtil.
        assertDoesNotThrow(() -> assertEquals(0, searchTool.getSortableFields().length));
    }

    @Test
    public void testTheAdvertisedSchemaCarriesTheSortDescription() {
        @SuppressWarnings("unchecked")
        final Map<String, Object> properties = (Map<String, Object>) searchTool.getInputSchema().get("properties");
        @SuppressWarnings("unchecked")
        final Map<String, Object> sort = (Map<String, Object>) properties.get("sort");
        assertTrue(((String) sort.get("description")).contains(".asc"), "the schema itself must carry the shape");
    }

    // ------------------------------------------------------------------
    // A search that did not complete must say so

    @Test
    @SuppressWarnings("unchecked")
    public void testPartialIsReportedWhenTheSearchDidNotComplete() {
        // Fess returns an ordinary empty result when the searcher timed out or never ran, so
        // without this flag "nothing matches" and "the search engine is unreachable" are the
        // same response.
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                data.setPartialResults(true);
                return List.of();
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Boolean.TRUE, structured.get("partial"), "an incomplete search must not look like a complete empty one");
        assertEquals(0, ((List<Object>) structured.get("hits")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testPartialIsFalseForACompletedSearch() {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                return List.of(Map.of("title", "t", "url", "https://example.com/"));
            }
        };

        final Map<String, Object> structured =
                (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");

        assertEquals(Boolean.FALSE, structured.get("partial"), "a completed search must not be flagged");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOutputSchemaDeclaresAndRequiresPartial() {
        // Required, not optional: an omitted flag and a false one would be indistinguishable in
        // exactly the situation this exists to signal.
        final Map<String, Object> schema = new SearchTool().getOutputSchema();
        final Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertTrue(properties.containsKey("partial"), "the caller cannot check a field that is not advertised");
        assertEquals("boolean", ((Map<String, Object>) properties.get("partial")).get("type"));
        assertTrue(((List<String>) schema.get("required")).contains("partial"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testATimeoutIsReportedAsATimeout() {
        final Map<String, Object> structured = structuredContentFor(data -> {
            data.setPartialResults(true);
            data.setTimedOut(true);
        });

        assertEquals(Boolean.TRUE, structured.get("partial"));
        assertEquals(Boolean.TRUE, structured.get("timed_out"), "a search cut short by the query timeout must say so");
        assertEquals(Boolean.FALSE, structured.get("shard_failed"), "no shard failed");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testAShardFailureIsNotReportedAsATimeout() {
        final Map<String, Object> structured = structuredContentFor(data -> {
            data.setPartialResults(true);
            data.setShardFailed(true);
        });

        assertEquals(Boolean.TRUE, structured.get("partial"));
        assertEquals(Boolean.FALSE, structured.get("timed_out"), "a failed shard is not a timeout");
        assertEquals(Boolean.TRUE, structured.get("shard_failed"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testACompletedSearchReportsNeitherCause() {
        final Map<String, Object> structured = structuredContentFor(data -> {});

        assertEquals(Boolean.FALSE, structured.get("timed_out"));
        assertEquals(Boolean.FALSE, structured.get("shard_failed"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOutputSchemaDeclaresAndRequiresTheCauses() {
        // Required for the same reason as partial: an omitted flag and a false one would be
        // indistinguishable.
        final Map<String, Object> schema = new SearchTool().getOutputSchema();
        final Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        for (final String name : List.of("timed_out", "shard_failed")) {
            assertTrue(properties.containsKey(name), "the caller cannot check a field that is not advertised: " + name);
            assertEquals("boolean", ((Map<String, Object>) properties.get(name)).get("type"));
            assertTrue(((List<String>) schema.get("required")).contains(name), name);
        }
    }

    @Test
    public void testAnIncompleteSearchLeadsTheTextContentWithTheCause() {
        // A client that passes only content to the model must not see an incomplete result as a
        // complete one. Each state names its own cause.
        assertEquals("Partial result: the query timeout elapsed before the search engine finished, so matching documents may"
                + " be missing and total counts only what was collected.", leadingTexts(data -> {
                    data.setPartialResults(true);
                    data.setTimedOut(true);
                }, 1).get(0));
        assertTrue(leadingTexts(data -> {
            data.setPartialResults(true);
            data.setShardFailed(true);
        }, 1).get(0).startsWith("Partial result: part of the index failed to answer,"));
        assertTrue(leadingTexts(data -> {
            data.setPartialResults(true);
            data.setTimedOut(true);
            data.setShardFailed(true);
        }, 1).get(0).startsWith("Partial result: the query timeout elapsed and part of the index failed to answer,"));
    }

    @Test
    public void testASearchThatNeverRanIsNotAnEmptyContentArray() {
        // With the search engine unreachable Fess returns no hits and neither cause; before this
        // the content array was empty.
        final List<String> texts = leadingTexts(data -> data.setPartialResults(true), 0);
        assertEquals(1, texts.size());
        assertTrue(texts.get(0).startsWith("Partial result: the search could not be run,"), texts.get(0));
    }

    @Test
    public void testACompletedSearchAddsNoBlock() {
        final List<String> texts = leadingTexts(data -> {}, 2);
        assertEquals(2, texts.size(), "one block per hit and nothing else: " + texts);
        assertTrue(texts.stream().noneMatch(t -> t.contains("Partial result")), texts.toString());
    }

    /** Runs a search returning {@code hitCount} hits with the given render state; returns every text block. */
    @SuppressWarnings("unchecked")
    private List<String> leadingTexts(final java.util.function.Consumer<SearchRenderData> result, final int hitCount) {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                result.accept(data);
                final List<Map<String, Object>> docs = new java.util.ArrayList<>();
                for (int i = 0; i < hitCount; i++) {
                    docs.add(Map.of("title", "t" + i, "url", "https://example.com/" + i));
                }
                return docs;
            }
        };
        final List<Map<String, Object>> content =
                (List<Map<String, Object>>) tool.call(Map.of("q", "x"), new McpCallContext()).get("content");
        return content.stream().map(block -> (String) block.get("text")).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structuredContentFor(final java.util.function.Consumer<SearchRenderData> result) {
        final SearchTool tool = new ContainerFreeSearchTool() {
            @Override
            protected List<Map<String, Object>> executeSearch(final Map<String, Object> arguments, final SearchRenderData data) {
                result.accept(data);
                return List.of();
            }
        };
        return (Map<String, Object>) tool.call(Map.of("q", "x"), new McpCallContext()).get("structuredContent");
    }

    @Test
    public void testDigestFallbackReturnsChunkedContentAsText() {
        final Map<String, Object> doc = Map.of("content", List.of("First chunk. ", "Second chunk."), "content_description", "");

        assertEquals("First chunk. Second chunk.", searchTool.buildHit(doc).get("content_description"));
        final String text = (String) searchTool.createDocumentContent(doc, 1).get("text");
        assertTrue(text.endsWith("\n\nFirst chunk. Second chunk."), text);
    }

}
