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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.fess.api.v2.V2EnvelopeWriter;
import org.codelibs.fess.exception.InvalidQueryException;
import org.codelibs.fess.exception.ResultOffsetExceededException;
import org.codelibs.fess.exception.SearchEngineUnavailableException;
import org.codelibs.fess.mylasta.action.FessMessages;
import org.codelibs.fess.plugin.webapp.exception.McpApiException;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.RootCause;
import org.codelibs.fess.plugin.webapp.mcp.auth.PermissionGate;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fess.plugin.webapp.mcp.tool.McpTool;
import org.codelibs.fess.util.ComponentUtil;
import org.lastaflute.core.message.UserMessages;
import org.lastaflute.web.validation.VaMessenger;

/**
 * The {@code tools/call} handler.
 *
 * <p>
 * Not a {@code CacheableResult}: {@code CallToolResult} is explicitly excluded from the schema's
 * cacheable-result union, so this result never carries {@code ttlMs} or {@code cacheScope}.
 * </p>
 *
 * <h2>What a failing tool is allowed to tell the caller</h2>
 * <p>
 * A tool failure reaches the caller through one of four shapes, and none may echo an
 * exception message this plugin did not author:
 * </p>
 * <ul>
 *   <li><b>Deliberate, caller-directed failures are passed through verbatim.</b> An
 *       {@link McpApiException} carrying a request-side JSON-RPC code (-32700/-32600/-32601/
 *       -32602) is a tool telling the caller what is wrong with the caller's own request --
 *       {@code "Missing required parameter: doc_id"}, {@code "Missing required parameter: q"}.
 *       Those strings are written here, contain nothing but the argument name, and are the
 *       whole point of the error, so they are bridged to {@link McpError} unchanged.</li>
 *   <li><b>A rejected query is answered from Fess's own end-user message bundle.</b> An
 *       {@link InvalidQueryException} always describes the caller's input -- an unparseable
 *       query string, a sort field that does not exist, an offset past the ceiling -- but its
 *       {@code getMessage()} is written for an operator and cannot be forwarded (see the DSL
 *       leak below). It also carries a {@link VaMessenger}, the channel {@code SearchAction}
 *       and {@code ApiAdminSearchlistAction} already use to tell an end user what was wrong.
 *       Those strings are caller-facing by construction and interpolate nothing but the
 *       caller's own input, so {@link #resolveCallerMessage} returns that instead, as the text
 *       of an {@code isError: true} result: MCP 2026-07-28 files an input validation error
 *       ("date in wrong format, value out of range") under tool execution errors, which a
 *       client should hand to the model so it can correct itself, not under protocol errors,
 *       which it may drop. A wrong-typed or missing argument is different -- the call does not
 *       satisfy the advertised inputSchema at all -- and stays a -32602. The DSL-bearing case
 *       resolves to {@code "Could not process the specified query."}, so the leak below stays
 *       closed. These are logged at DEBUG rather
 *       than WARN: the stack trace is not evidence of a server fault, and an unauthenticated
 *       caller could otherwise drive an unbounded volume of it by sending {@code "foo AND"}.</li>
 *   <li><b>A search the search engine cannot serve right now is answered with fixed text.</b> A
 *       failure {@link V2EnvelopeWriter#isSearchEngineUnavailable} recognises (the engine cannot be
 *       reached, refuses the search, or does not answer in time) is neither the caller's fault nor
 *       a bug, so the {@code isError: true} result carries {@value #SEARCH_UNAVAILABLE_TEXT} and the log gets
 *       one WARN line, with the stack trace at DEBUG.</li>
 *   <li><b>Everything else is replaced with a correlation id.</b> An {@code InternalError}
 *       (-32603) or an exception that escaped a tool entirely is describing a *server-side*
 *       failure, and its message routinely embeds text this plugin never wrote. Two verified
 *       examples: {@code IndexStatsTool} builds its message as
 *       {@code "Failed to serialize index stats: " + e.getMessage()}, and Fess's
 *       {@code SearchEngineClient} throws {@code InvalidQueryException("Invalid query: " +
 *       searchRequestBuilder)}, whose {@code toString()} is the fully serialized OpenSearch
 *       DSL -- including the role/permission filter terms that were already merged into it at
 *       throw time. A caller can trigger that one with nothing but a {@code start} between
 *       {@code index.max_result_window} and {@code query.max.search.result.offset} -- which is
 *       why that one is now answered by the arm above, from its message code rather than its
 *       message. Anything that reaches this arm gets a fixed message plus
 *       {@code error_code:<uuid>}; the real message and stack trace go to the WARN log under
 *       the same id.</li>
 * </ul>
 * <p>
 * The redaction is unconditional -- it deliberately does not consult Fess's
 * {@code api.json.response.exception.included} flag. That flag is read through
 * {@code ComponentUtil}, which this container-free handler otherwise never touches, and it is
 * not an established contract for this shape of leak anyway: Fess's own v2 {@code SearchHandler}
 * leaks the same {@code InvalidQueryException} text without consulting it. Resolving the message
 * code instead of the message keeps that disclosure closed without making it a configuration
 * mistake away, and without leaving the caller nothing to act on.
 * </p>
 * <p>
 * This leak is pre-existing rather than introduced here: the same {@code "Error: " +
 * e.getMessage()} lived in {@code McpApiManager} before this handler was extracted, and was
 * relocated unchanged. It is fixed here because this is where that code now lives.
 * </p>
 */
public class ToolsCallHandler implements McpMethodHandler {

    private static final Logger logger = LogManager.getLogger(ToolsCallHandler.class);

    /** Returned when an {@link InvalidQueryException} carries no resolvable message code. */
    protected static final String FALLBACK_INVALID_QUERY = "The given query is invalid.";

    /** Returned when the search engine cannot serve a request now: a server-side failure that a retry may clear. */
    protected static final String SEARCH_UNAVAILABLE_TEXT = "Search is temporarily unavailable: the search engine could not "
            + "complete the request. This is a server-side failure, not an empty result; retry later.";

    /** The tools this handler can invoke. */
    private final List<McpTool> tools;

    /**
     * Resolves the localized, caller-facing text an {@link InvalidQueryException} carries.
     * <p>
     * Deliberately not {@code e.getMessage()}: that string is written for an operator and, in
     * the {@code SearchEngineClient} case, contains the executed OpenSearch DSL together with
     * the role filters derived from this caller's own principal. The {@link VaMessenger} is the
     * channel Fess already uses to tell an end user what was wrong with their query, so every
     * message it can resolve to is safe to hand back by construction.
     * </p>
     * <p>
     * Isolated behind this seam because it reads {@link ComponentUtil}, and the handler test
     * suite is container-free -- the same discipline the other {@code ComponentUtil} callers in
     * this package follow.
     * </p>
     *
     * @param messageCode the message code the exception carried, may be null
     * @return the resolved text, never null and never empty
     */
    protected String resolveCallerMessage(final VaMessenger<FessMessages> messageCode) {
        if (messageCode == null) {
            return FALLBACK_INVALID_QUERY;
        }
        try {
            final FessMessages messages = new FessMessages();
            messageCode.message(messages);
            // Locale.ROOT, not the servlet request's locale. MCP negotiates no locale, so the
            // request's is whatever Tomcat defaulted to: on a Japanese-default host this returned
            // a Japanese sentence while every other message this plugin emits ("Missing required
            // parameter: q") stayed English, which is worse than either language alone. SearchTool
            // already declares Locale.ROOT for the search request itself; this matches it.
            final List<String> texts = ComponentUtil.getMessageManager().toMessageList(Locale.ROOT, messages);
            if (!texts.isEmpty()) {
                return String.join(" ", texts);
            }
        } catch (final RuntimeException e) {
            // A missing bundle key or an unresolvable locale must not turn a caller's bad query
            // into a 500. Fall through to the fixed text.
            if (logger.isDebugEnabled()) {
                logger.debug("[MCP] Could not resolve the message for a rejected query", e);
            }
        }
        return FALLBACK_INVALID_QUERY;
    }

    /**
     * Tells whether a rejected query was rejected for its {@code sort} value: a malformed value,
     * a field that is not sortable, or an order other than {@code asc}/{@code desc}.
     *
     * @param messageCode the message code the exception carried, may be null
     * @return true when the rejection is about the sort value
     */
    protected static boolean isSortRejection(final VaMessenger<FessMessages> messageCode) {
        if (messageCode == null) {
            return false;
        }
        try {
            final FessMessages messages = new FessMessages();
            messageCode.message(messages);
            return messages.hasMessageOf(UserMessages.GLOBAL_PROPERTY_KEY, FessMessages.ERRORS_invalid_query_sort_value)
                    || messages.hasMessageOf(UserMessages.GLOBAL_PROPERTY_KEY, FessMessages.ERRORS_invalid_query_unsupported_sort_field)
                    || messages.hasMessageOf(UserMessages.GLOBAL_PROPERTY_KEY, FessMessages.ERRORS_invalid_query_unsupported_sort_order);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /**
     * Builds the sentence appended to a sort rejection: the accepted shape and, when this
     * deployment's sortable fields can be read, the fields themselves.
     *
     * @return the hint, never empty
     */
    protected String buildSortHint() {
        final String fields = String.join(", ", getSortableFields());
        if (fields.isEmpty()) {
            return "Use <field>.asc or <field>.desc.";
        }
        return "Use <field>.asc or <field>.desc, where <field> is one of: " + fields + ".";
    }

    /**
     * Returns the fields this deployment accepts in {@code sort}.
     * <p>
     * Isolated behind this seam because it reads {@link ComponentUtil}, which the handler tests
     * do not have. {@code QueryFieldConfig} fills the array lazily, so it can be null.
     * </p>
     *
     * @return the accepted sort fields, never null, possibly empty
     */
    protected String[] getSortableFields() {
        try {
            final String[] fields = ComponentUtil.getQueryFieldConfig().getSortFields();
            return fields == null ? new String[0] : fields;
        } catch (final RuntimeException e) {
            if (logger.isDebugEnabled()) {
                logger.debug("[MCP] Could not resolve the sortable field list", e);
            }
            return new String[0];
        }
    }

    /**
     * Creates a {@code tools/call} handler backed by this server's standard tool set.
     */
    public ToolsCallHandler() {
        this(McpTool.defaultTools());
    }

    /**
     * Creates a {@code tools/call} handler backed by an explicit tool set.
     *
     * @param tools the tools this handler can invoke
     */
    public ToolsCallHandler(final List<McpTool> tools) {
        this.tools = tools;
    }

    @Override
    public String getMethod() {
        return "tools/call";
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> handle(final McpCallContext context) {
        final Map<String, Object> params = context.getParams();

        final Object nameObj = params.get("name");
        final String name = nameObj instanceof String ? (String) nameObj : null;
        if (name == null || name.isEmpty()) {
            throw new McpError(HttpServletResponse.SC_OK, ErrorCode.InvalidParams, "Missing required parameter: name");
        }

        // params.arguments is optional, per the schema: CallToolRequestParams is
        // { name: string; arguments?: { [key: string]: unknown } }, with no "?" on name and one
        // on arguments (2026-07-28 schema.ts; it was already optional in 2024-11-05). Refusing
        // the call with -32602 when it was absent made the zero-argument call shape unusable:
        // get_index_stats declares {"type":"object","properties":{}} and takes no arguments at
        // all, so a conformant client that omitted the key -- the correct thing to send -- could
        // never reach it. The sibling PromptsGetHandler already defaults the identically-optional
        // GetPromptRequestParams.arguments? to Map.of(), and this mirrors it.
        //
        // This weakens no required-argument check. Which arguments a tool needs is the tool's own
        // business and is enforced inside McpTool#call: with an empty map, {"name":"search"} is
        // still refused as -32602 "Missing required parameter: q" by SearchTool#validateArguments.
        // What changes is only who reports it, and with which message.
        //
        // A non-Map arguments is defaulted the same way rather than rejected separately, again
        // mirroring PromptsGetHandler: it is a shape no client sends, the tools' own validation
        // still refuses whatever it actually needs, and a second differently-worded rejection
        // path would be one more thing to keep consistent for no caller's benefit.
        final Object argumentsObj = params.get("arguments");
        final Map<String, Object> arguments = argumentsObj instanceof Map ? (Map<String, Object>) argumentsObj : Map.of();

        final McpTool tool = findTool(name);
        // A single check, a single throw, and a single message for "no such tool" and "hidden by
        // the permission gate": an unauthorized caller must not be able to tell get_index_stats
        // apart from a tool that was never registered at all.
        if (tool == null || !PermissionGate.isAllowed(tool.getRequiredPermissions(), context.getPrincipal())) {
            throw new McpError(HttpServletResponse.SC_OK, ErrorCode.InvalidParams, "Unknown tool: " + name);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("[MCP] Invoking tool: name={}, arguments={}", name, arguments);
        }

        try {
            // Defensive copy: McpResponseWriter#writeResult mutates the result via putIfAbsent,
            // but several McpTool implementations still return an immutable Map.of(...).
            return new LinkedHashMap<>(tool.call(arguments, context));
        } catch (final McpApiException e) {
            // McpTool#call still throws the pre-2026-07-28 exception type (Task 7 scope). Bridge
            // it into the handler-level McpError contract -- same ErrorCode, HTTP 200 because
            // this is an application-level failure -- without changing the tool itself.
            if (isCallerDirected(e.getCode())) {
                throw new McpError(HttpServletResponse.SC_OK, e.getCode(), e.getMessage());
            }
            // A server-side failure the tool chose to report itself. Its message is not
            // guaranteed to be self-authored (IndexStatsTool concatenates a Jackson message into
            // it), so it is redacted exactly like the catch-all below.
            final String errorId = newErrorId();
            logger.warn("[MCP] Tool '{}' reported an internal failure (error_code:{}): {}", name, errorId, e.getMessage(), e);
            throw new McpError(HttpServletResponse.SC_OK, e.getCode(), failureText(errorId));
        } catch (final McpError e) {
            // McpError is the go-forward contract and the tools' argument validation already
            // throws it (SearchTool/GetDocumentTool/SuggestTool reject a wrong-typed argument
            // this way). Letting it fall into the catch-all below would silently convert a
            // deliberate protocol error into an isError:true CallToolResult. Propagate it
            // unchanged instead.
            //
            // Not redacted: an McpError is only ever constructed by this plugin's own code, with
            // a message this plugin wrote, so it is caller-directed by construction -- unlike
            // the arbitrary backend exceptions the catch-all below has to assume the worst about.
            throw e;
        } catch (final InvalidQueryException e) {
            // Fess raises this for a query the *caller* wrote: an unparseable query string, a
            // sort field that does not exist, an offset past the ceiling. The catch-all below
            // would be wrong twice over. It would answer a correlation id, leaving an agent
            // nothing to correct and no reason not to send the same argument again; and it
            // would write a stack trace at WARN for every such request, which is a log volume
            // any unauthenticated caller can drive just by sending "foo AND".
            //
            // getMessage() still may not be returned -- the SearchEngineClient variant embeds
            // the whole OpenSearch DSL, this caller's role filters included. The exception also
            // carries the VaMessenger that SearchAction and ApiAdminSearchlistAction already
            // show to end users, and every one of those strings is written for a caller and
            // interpolates nothing but the caller's own input ("The specified sort {0} is
            // unsupported."). The DSL-bearing case resolves to "Could not process the specified
            // query." -- still useless to an attacker, still enough for a caller to stop
            // retrying. Resolve that, and leave the redaction of everything else untouched.
            //
            // Answered as a tool execution error, not a JSON-RPC error. The value is well-typed and
            // the call satisfies inputSchema; Fess refused what the value says. That is the "input
            // validation error" the tools page reports with isError: true so a client passes the text
            // to the model, whereas a protocol error is one a client MAY withhold -- and both official
            // SDKs raise it as an exception instead of returning a result.
            if (logger.isDebugEnabled()) {
                logger.debug("[MCP] Tool '{}' rejected the caller's query", name, e);
            }
            String text = resolveCallerMessage(e.getMessageCode());
            if (isSortRejection(e.getMessageCode())) {
                // The message names the rejected value but not what would have been accepted. An
                // agent that reads only the error (and not the sort argument's description) has
                // nothing to correct it with, so say it here too.
                text = text + " " + buildSortHint();
            }
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", text)));
            result.put("isError", true);
            return result;
        } catch (final ResultOffsetExceededException e) {
            // start is past query.max.search.result.offset. That is the caller's own value, exactly
            // like the sort and query rejections above, and /api/v2/search already answers it with
            // invalid_request "No more results can be displayed." from the same message bundle. It is
            // not an InvalidQueryException (no message code of its own), so the catch-all below used
            // to answer a bare correlation id and write a stack trace at WARN, which an unauthenticated
            // caller could repeat at will. Resolve the same message v2 does and log at DEBUG.
            if (logger.isDebugEnabled()) {
                logger.debug("[MCP] Tool '{}' rejected a start past the result offset limit", name, e);
            }
            final String text = resolveCallerMessage(messages -> messages.addErrorsResultSizeExceeded(UserMessages.GLOBAL_PROPERTY_KEY));
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", text)));
            result.put("isError", true);
            return result;
        } catch (final Exception e) {
            if (V2EnvelopeWriter.isSearchEngineUnavailable(e)) {
                // The search engine cannot be reached, refused the search (429/503, a closed index)
                // or did not answer in time. A correlation id is something an agent cannot tell from
                // a bug, and its stack trace would be written per call for as long as the outage lasts.
                logger.warn("[MCP] Tool '{}' could not be answered: {}", name, unavailableReason(e));
                if (logger.isDebugEnabled()) {
                    logger.debug("[MCP] Tool '{}' failure", name, e);
                }
                final Map<String, Object> result = new LinkedHashMap<>();
                result.put("content", List.of(Map.of("type", "text", "text", SEARCH_UNAVAILABLE_TEXT)));
                result.put("isError", true);
                return result;
            }
            // Unexpected: whatever this is, its message was written by code outside this plugin
            // and may embed backend internals (an OpenSearch DSL with role filters, a JVM cast
            // message naming loaded classes, a file path). The caller gets the correlation id
            // only; the operator gets the real message and stack trace at WARN under that id.
            final String errorId = newErrorId();
            logger.warn("[MCP] Tool '{}' execution failed (error_code:{}): {}", name, errorId, e.getMessage(), e);
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", "Error: " + failureText(errorId))));
            result.put("isError", true);
            return result;
        }
    }

    /**
     * Tells whether a JSON-RPC code means "the caller's request was wrong" rather than "this
     * server failed".
     * <p>
     * Only the request-side codes qualify: a tool raising one of them is describing the caller's
     * own arguments, so its message is safe to return verbatim. Everything else -- including
     * {@code InternalError}, the MCP-specific transport codes, and a null code -- is treated as
     * a server-side failure whose message must be redacted. Deliberately fail-closed: a code
     * added to {@link ErrorCode} later is redacted until someone decides otherwise.
     * </p>
     *
     * @param code the JSON-RPC code the tool raised, may be null
     * @return true when the accompanying message may be returned to the caller unchanged
     */
    protected static boolean isCallerDirected(final ErrorCode code) {
        if (code == null) {
            return false;
        }
        return switch (code) {
        case ParseError, InvalidRequest, MethodNotFound, InvalidParams -> true;
        default -> false;
        };
    }

    /**
     * Returns the one-line reason to log when the search engine is unavailable. Fess words its own
     * refusal and has already logged the engine's detail; a connection failure reaches this plugin
     * unlogged, so the class and message of its innermost cause are named.
     *
     * @param e a failure {@link V2EnvelopeWriter#isSearchEngineUnavailable} recognises
     * @return the reason
     */
    protected static String unavailableReason(final Exception e) {
        return e instanceof SearchEngineUnavailableException ? e.getMessage() : RootCause.describe(e);
    }

    /**
     * Returns a fresh correlation id for one failure.
     * <p>
     * Mirrors Fess's own {@code FessApiFailureHook}, which emits {@code error_code:<uuid>} to the
     * client and logs the real cause under the same id. A new id per failure is what makes a
     * report ("I got error_code:X") pinpoint one log line.
     * </p>
     *
     * @return a random correlation id
     */
    protected static String newErrorId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Builds the caller-visible replacement for a redacted failure message.
     *
     * @param errorId the correlation id, as returned by {@link #newErrorId()}
     * @return a fixed message carrying nothing but the correlation id
     */
    protected static String failureText(final String errorId) {
        return "Tool execution failed (error_code:" + errorId + ")";
    }

    /**
     * Finds a registered tool by name.
     *
     * @param name the tool name
     * @return the matching tool, or {@code null} when no registered tool has that name
     */
    protected McpTool findTool(final String name) {
        for (final McpTool tool : tools) {
            if (tool.getName().equals(name)) {
                return tool;
            }
        }
        return null;
    }
}
