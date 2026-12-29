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

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.fess.helper.SearchHelper;
import org.codelibs.fess.mylasta.direction.FessConfig;
import org.codelibs.fess.plugin.webapp.exception.McpApiException;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fess.util.ComponentUtil;
import org.codelibs.fess.util.DocumentUtil;
import org.dbflute.optional.OptionalThing;

/**
 * The {@code get_document} MCP tool: retrieve a single Fess document by its document ID.
 */
public class GetDocumentTool implements McpTool {

    private static final Logger logger = LogManager.getLogger(GetDocumentTool.class);

    /**
     * Creates a {@code get_document} tool.
     */
    public GetDocumentTool() {
        // nothing to initialize
    }

    @Override
    public String getName() {
        return "get_document";
    }

    @Override
    public String getDescription() {
        return "Retrieve a document by its document ID";
    }

    @Override
    public Map<String, Object> getInputSchema() {
        final Map<String, Object> properties = new HashMap<>();
        properties.put("doc_id", Map.of("type", "string", "description", "document ID to retrieve"));

        final Map<String, Object> schema = new HashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("doc_id"));
        return schema;
    }

    @Override
    public Map<String, Object> getOutputSchema() {
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties",
                Map.of("doc_id", Map.of("type", "string"), "title", Map.of("type", "string"), "url", Map.of("type", "string"), "content",
                        Map.of("type", "string"), "truncated",
                        Map.of("type", "boolean", "description", "whether content was cut at mcp.content.max.length"), "content_length",
                        Map.of("type", "integer", "description",
                                "number of characters of the extracted text before truncation; not the content_length "
                                        + "search sorts by, which is the size of the original file in bytes")));
        // Once a document is found, doc_id echoes the (already validated, non-empty) request
        // argument, and title/url/content are always present -- possibly as an empty string,
        // never absent -- because the lookup falls back to "" for each. This schema only
        // describes the found case: the not-found result carries no structuredContent.
        schema.put("required", List.of("doc_id", "title", "url", "content", "truncated", "content_length"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Map<String, Object> getAnnotations() {
        return Map.of("title", "Get Document", "readOnlyHint", true, "destructiveHint", false, "openWorldHint", false);
    }

    @Override
    public Set<String> getRequiredPermissions() {
        return Collections.emptySet();
    }

    @Override
    public Map<String, Object> call(final Map<String, Object> arguments, final McpCallContext context) {
        // getInputSchema() declares doc_id as a string and is applied nowhere, so this cast used
        // to fail with a raw JVM message ("class java.lang.Integer cannot be cast to class
        // java.lang.String ...") reported as an isError:true result, instead of the -32602 the
        // MCP specification requires ("Servers MUST: Validate all tool inputs"). The type is
        // checked before the cast; whether the (correctly-typed) value is usable stays below.
        //
        // The two exception types here are both HTTP 200 / -32602 on the wire: ToolsCallHandler
        // propagates McpError unchanged and bridges McpApiException into exactly that same
        // McpError. McpError is the go-forward contract, so new checks use it; the existing
        // McpApiException below is left alone because migrating it is the separate, deliberately
        // deferred piece of work its "pre-2026-07-28 exception type" comment describes.
        final Object docIdArg = arguments.get("doc_id");
        if (docIdArg != null && !(docIdArg instanceof String)) {
            throw new McpError(HttpServletResponse.SC_OK, ErrorCode.InvalidParams,
                    "Invalid type for parameter: doc_id (expected a string)");
        }
        final String docId = (String) docIdArg;
        if (docId == null || docId.isEmpty()) {
            throw new McpApiException(ErrorCode.InvalidParams, "Missing required parameter: doc_id");
        }

        final Map<String, Object> doc = executeGetDocument(docId);
        if (doc == null) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", "Document not found: " + docId)));
            result.put("isError", true);
            return result;
        }

        final String title = (String) doc.get("title");
        final String url = (String) doc.get("url");
        final String content = (String) doc.get("content");
        // Defaulted rather than copied straight through: the schema declares both required, and a
        // lookup override that predates them would otherwise put a null into structuredContent --
        // the one thing this channel promises never to contain. Absent means "nothing was cut",
        // which makes content_length the length of what we have.
        final Boolean truncated = doc.get("truncated") instanceof final Boolean b ? b : Boolean.FALSE;
        final Integer contentLength = doc.get("content_length") instanceof final Integer i ? i : Integer.valueOf(content.length());

        final StringBuilder sb = new StringBuilder();
        sb.append("**Title**: ").append(title).append("\n");
        sb.append("**URL**: ").append(url).append("\n");
        sb.append("**Doc ID**: ").append(docId).append("\n");
        if (Boolean.TRUE.equals(truncated)) {
            // Deliberately does not compute how many characters were shown: that would duplicate
            // DocumentFormatter's knowledge of its own ellipsis and drift the moment it changes.
            sb.append("**Truncated**: content was cut at mcp.content.max.length; the document is ")
                    .append(contentLength)
                    .append(" characters\n");
        }
        sb.append("\n");
        sb.append(content);

        final Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("doc_id", docId);
        structured.put("title", title);
        structured.put("url", url);
        structured.put("content", content);
        structured.put("truncated", truncated);
        structured.put("content_length", contentLength);

        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", sb.toString())));
        result.put("structuredContent", structured);
        return result;
    }

    /**
     * Looks up the document and returns its title, URL, and (truncated) content.
     * <p>
     * This is the seam a container-free test overrides to exercise {@link #call} end to end
     * without a DI container: everything below this point (resolving field names via
     * {@link #getFessConfig()} and looking the document up via {@link #getSearchHelper()}) needs
     * one. The returned map's values are never {@code null} -- each falls back to {@code ""} --
     * and always carries {@code title}, {@code url}, {@code content}, {@code truncated} and
     * {@code content_length}. An override that omits the last two is tolerated by {@link #call}
     * (they default to "not truncated"), but should supply them so the report stays accurate.
     * </p>
     *
     * @param docId the non-empty document ID to look up
     * @return a map with {@code title}, {@code url}, and (already truncated) {@code content}, or
     *         {@code null} when no document has this ID
     */
    protected Map<String, Object> executeGetDocument(final String docId) {
        if (logger.isDebugEnabled()) {
            logger.debug("[MCP] Retrieving document: doc_id={}", docId);
        }

        final FessConfig fessConfig = getFessConfig();
        final String[] fields = new String[] { fessConfig.getIndexFieldTitle(), fessConfig.getIndexFieldContent(),
                fessConfig.getIndexFieldUrl(), fessConfig.getIndexFieldDocId(), fessConfig.getIndexFieldLastModified() };

        return getSearchHelper().getDocumentByDocId(docId, fields, OptionalThing.empty()).<Map<String, Object>> map(doc -> {
            final String title = DocumentUtil.getValue(doc, fessConfig.getIndexFieldTitle(), String.class, "");
            final String url = String.valueOf(doc.getOrDefault(fessConfig.getIndexFieldUrl(), ""));
            final String content = getDocumentFormatter().toContentText(doc.get(fessConfig.getIndexFieldContent()));

            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("title", title);
            result.put("url", url);
            result.putAll(buildContentFields(content));
            return result;
        }).orElse(null);
    }

    /**
     * Applies the {@code mcp.content.max.length} bound to a document's content.
     *
     * @param content the document's untruncated content
     * @return the fields describing the content this tool will report
     */
    protected Map<String, Object> buildContentFields(final String content) {
        final DocumentFormatter formatter = getDocumentFormatter();
        final int maxLength = formatter.getContentMaxLength();
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("content", formatter.truncateContent(content, maxLength));
        // The trailing "..." cannot carry this: it is indistinguishable from a document that
        // genuinely ends in an ellipsis, and this tool is the one a client reaches for when it
        // wants the whole document. content_length is the untruncated length, so a client can
        // say how much it is missing rather than only that something is.
        fields.put("truncated", Boolean.valueOf(content.length() > maxLength));
        fields.put("content_length", Integer.valueOf(content.length()));
        return fields;
    }

    /**
     * Returns the Fess configuration component.
     *
     * @return the Fess configuration
     */
    protected FessConfig getFessConfig() {
        return ComponentUtil.getFessConfig();
    }

    /**
     * Returns the search helper component used to look up the document.
     *
     * @return the search helper
     */
    protected SearchHelper getSearchHelper() {
        return ComponentUtil.getSearchHelper();
    }

    /**
     * Returns the {@link DocumentFormatter} used to truncate document content.
     *
     * @return a document formatter
     */
    protected DocumentFormatter getDocumentFormatter() {
        return new DocumentFormatter();
    }
}
