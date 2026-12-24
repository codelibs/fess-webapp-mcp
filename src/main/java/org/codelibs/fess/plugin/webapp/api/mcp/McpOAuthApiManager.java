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
package org.codelibs.fess.plugin.webapp.api.mcp;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.core.misc.Pair;
import org.codelibs.fess.api.WebApiManager;
import org.codelibs.fess.entity.FessUser;
import org.codelibs.fess.mylasta.action.FessUserBean;
import org.codelibs.fess.plugin.webapp.mcp.OriginValidator;
import org.codelibs.fess.plugin.webapp.mcp.RateLimiter;
import org.codelibs.fess.plugin.webapp.mcp.json.Json;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthException;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthPages;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServer;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServerConfig;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthService;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthTokens;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthUser;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fess.util.ComponentUtil;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * The HTTP surface of the built-in authorization server under {@code /mcp-oauth/}. Every path answers 404
 * unless {@code mcp.auth.mode=fess_oauth}.
 *
 * <p>Fess's own request checks do not run for these paths, so every parameter is validated here. Errors
 * are written with {@code setStatus} and a body: {@code sendError} would turn into a redirect.</p>
 */
public class McpOAuthApiManager implements WebApiManager {

    private static final Logger logger = LogManager.getLogger(McpOAuthApiManager.class);

    static final String PATH_PREFIX = "/mcp-oauth/";

    /** The empty key set named by {@code openid-configuration}. */
    static final String JWKS = "jwks";

    static final int MAX_QUERY_LENGTH = 4096;

    static final int MAX_REGISTRATION_BYTES = 8192;

    static final long LOGIN_WINDOW_MILLIS = 600_000L;

    private static final int MAX_PENDING_LOGINS = 5;

    private static final String STARTED_ATTRIBUTE = "mcp.oauth.authorize.started";

    private static final String CSRF_ATTRIBUTE = "mcp.oauth.csrf";

    private static final int TOO_MANY_REQUESTS = 429;

    private final RateLimiter registrationLimiter = new RateLimiter(10);

    private final RateLimiter tokenLimiter = new RateLimiter(60);

    /** Per user: every authorization request of a logged-in user writes to the index. */
    private final RateLimiter authorizeLimiter = new RateLimiter(30);

    /**
     * Creates the component.
     */
    public McpOAuthApiManager() {
        // no state to set up
    }

    /**
     * Registers the component with the container's timer.
     */
    @PostConstruct
    public void register() {
        if (logger.isInfoEnabled()) {
            logger.info("Load {}", this.getClass().getSimpleName());
        }
        ComponentUtil.getWebApiManagerFactory().add(this);
    }

    @Override
    public boolean matches(final HttpServletRequest request) {
        return request.getServletPath().startsWith(PATH_PREFIX);
    }

    /**
     * Keeps a login session that must change its password on these paths, where the pages that grant access check it
     * themselves and explain what to do. The client endpoints (register, token and revoke) do not use the session.
     * <p>
     * This implements a method that Fess core added to {@link WebApiManager}; it has no {@code @Override} so that the
     * plugin also builds against a core that does not declare it.
     *
     * @return true
     */
    public boolean isPasswordChangeRequirementHandled() {
        return true;
    }

    @Override
    public void process(final HttpServletRequest request, final HttpServletResponse response, final FilterChain chain)
            throws IOException, ServletException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (!isActive()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        final String path = request.getServletPath().substring(PATH_PREFIX.length());
        final boolean browser = "authorize".equals(path) || "consent".equals(path) || "grants".equals(path);
        try {
            final OAuthServerConfig config = getOAuthServer().getConfig().orElse(null);
            if (config == null || !isEnabled()) {
                throw new OAuthException(503, "temporarily_unavailable", "The authorization server is not available.");
            }
            writeApiHeaders(response);
            if (browser) {
                browser(path, request, response, config);
            } else {
                api(path, request, response);
            }
        } catch (final OAuthException e) {
            if (browser) {
                page(response, e.getStatus(), pages(request).error(e.getMessage(), null, null), null);
            } else {
                json(response, e.getStatus(), Map.of("error", e.getError(), "error_description", e.getMessage()));
            }
        } catch (final Throwable t) {
            logger.warn("[MCP] OAuth request failed. path={}", path, t);
            json(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    Map.of("error", "temporarily_unavailable", "error_description", "The request could not be processed."));
        }
    }

    // ----- client endpoints

    private void api(final String path, final HttpServletRequest request, final HttpServletResponse response) throws IOException {
        if (JWKS.equals(path)) {
            if (requireMethod("GET", request, response)) {
                json(response, HttpServletResponse.SC_OK, Map.of("keys", List.of()));
            }
            return;
        }
        final boolean registration = "register".equals(path);
        if (!registration && !"token".equals(path) && !"revoke".equals(path)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (!requireMethod("POST", request, response)) {
            return;
        }
        // Before the limiter, so that a refused page does not spend the budget of the visitor's address.
        if (registration) {
            requireAllowedOrigin(request);
        }
        final RateLimiter limiter = registration ? registrationLimiter : tokenLimiter;
        final String clientIp = getClientIp(request);
        if (!limiter.tryAcquire(rateLimitKey(clientIp))) {
            response.setHeader("Retry-After", String.valueOf(limiter.getRetryAfterSeconds()));
            throw new OAuthException(TOO_MANY_REQUESTS, "temporarily_unavailable", "Too many requests.");
        }
        final OAuthServerConfig config = getOAuthServer().getConfig().orElseThrow();
        if (registration) {
            requireContentType(request, "application/json");
            json(response, HttpServletResponse.SC_CREATED, getOAuthServer().getService().register(readJson(request), config));
            return;
        }
        final Map<String, String> form = form(request);
        if ("token".equals(path)) {
            json(response, HttpServletResponse.SC_OK, getOAuthServer().getService().token(form, config));
        } else {
            getOAuthServer().getService().revoke(form);
            response.setStatus(HttpServletResponse.SC_OK);
        }
    }

    /** An IPv6 user holds a whole /64, so the addresses in one share a limit. */
    static String rateLimitKey(final String clientIp) {
        if (clientIp == null) {
            return "unknown";
        }
        if (clientIp.indexOf(':') < 0) {
            return clientIp;
        }
        try {
            // A name with a colon is never looked up: it is an address literal or an error.
            final byte[] address = InetAddress.getByName(clientIp).getAddress();
            return address.length == 16 ? HexFormat.of().formatHex(address, 0, 8) + "/64" : clientIp;
        } catch (final UnknownHostException e) {
            return clientIp;
        }
    }

    private static void requireContentType(final HttpServletRequest request, final String expected) {
        final String contentType = request.getContentType();
        if (contentType == null || !expected.equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
            throw new OAuthException("invalid_request", "Content-Type must be " + expected + ".");
        }
    }

    /**
     * Refuses a registration from a web page whose origin is not listed in {@code mcp.allowed.origins}. Fess's CORS
     * answers every origin by default, so any web page could otherwise register clients from its visitors' addresses.
     * Native clients send no {@code Origin}.
     */
    private void requireAllowedOrigin(final HttpServletRequest request) {
        if (request.getHeader("Origin") == null) {
            return;
        }
        try {
            OriginValidator.validate(request, getAllowedOrigins());
        } catch (final McpError e) {
            throw new OAuthException(403, "invalid_request", "This origin is not listed in mcp.allowed.origins.");
        }
    }

    /**
     * Returns the origins that {@code mcp.allowed.origins} lists.
     *
     * @return the allowed origins
     */
    protected Set<String> getAllowedOrigins() {
        return OriginValidator.parseAllowedOrigins(ComponentUtil.getFessConfig().getSystemProperty("mcp.allowed.origins"));
    }

    private Map<String, Object> readJson(final HttpServletRequest request) throws IOException {
        final byte[] bytes = readBody(request, MAX_REGISTRATION_BYTES + 1);
        if (bytes.length > MAX_REGISTRATION_BYTES) {
            throw new OAuthException(413, "invalid_client_metadata", "The request is too large.");
        }
        try {
            return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (final McpError e) {
            throw new OAuthException("invalid_client_metadata", "The body must be a JSON object.");
        }
    }

    /**
     * Reads a form body. A query string is refused: {@code getParameter} would mix it in, and a secret sent
     * that way stays in access logs.
     */
    private static Map<String, String> form(final HttpServletRequest request) {
        requireContentType(request, "application/x-www-form-urlencoded");
        if (request.getQueryString() != null) {
            throw new OAuthException("invalid_request", "Parameters must be sent in the request body only.");
        }
        return singleValued(request);
    }

    private static Map<String, String> singleValued(final HttpServletRequest request) {
        final Map<String, String> params = new LinkedHashMap<>();
        request.getParameterMap().forEach((key, values) -> {
            if (values.length != 1) {
                throw new OAuthException("invalid_request", "A parameter is repeated.");
            }
            params.put(key, values[0]);
        });
        return params;
    }

    // ----- browser pages

    private void browser(final String path, final HttpServletRequest request, final HttpServletResponse response,
            final OAuthServerConfig config) throws IOException {
        final String origin = request.getHeader("Origin");
        if (origin != null && !config.origin().equals(OAuthServerConfig.originOf(origin))) {
            throw new OAuthException(403, "invalid_request", "This request came from another site.");
        }
        switch (path) {
        case "authorize" -> {
            if (requireMethod("GET", request, response)) {
                authorize(request, response, config);
            }
        }
        case "consent" -> {
            if (requireMethod("POST", request, response)) {
                consent(request, response, config);
            }
        }
        default -> grants(request, response, config);
        }
    }

    private void authorize(final HttpServletRequest request, final HttpServletResponse response, final OAuthServerConfig config)
            throws IOException {
        final String query = request.getQueryString();
        if (query == null || query.length() > MAX_QUERY_LENGTH) {
            throw new OAuthException("invalid_request", "The authorization request is missing or too long.");
        }
        final OAuthService service = getOAuthServer().getService();
        final Map<String, String> params = singleValued(request);
        final OAuthService.Client client = service.requireClient(params, config);
        final OAuthService.AuthorizationRequest authorization;
        try {
            authorization = service.parseAuthorization(client, params, config);
        } catch (final OAuthException e) {
            redirect(response, 303, service.errorRedirect(params.get("redirect_uri"), params.get("state"), e, config));
            return;
        }

        final String queryHash = OAuthTokens.hash(query);
        final FessUserBean user = getLoginUser();
        if (user == null) {
            // The saved page survives until a login, however much later that is, so its start is noted.
            rememberStart(request.getSession(), queryHash);
            saveLoginRedirect();
            redirect(response, HttpServletResponse.SC_FOUND, config.issuer() + "/sso/");
            return;
        }
        final Long started = forgetStart(request.getSession(), queryHash);
        if (started != null && currentTimeMillis() - started > LOGIN_WINDOW_MILLIS) {
            throw new OAuthException("invalid_request", "error.retry");
        }
        if (!canGrant(request, response, user, config)) {
            return;
        }
        final OAuthUser owner = toOAuthUser(user);
        if (!authorizeLimiter.tryAcquire(owner.type() + ":" + owner.id())) {
            response.setHeader("Retry-After", String.valueOf(authorizeLimiter.getRetryAfterSeconds()));
            throw new OAuthException(TOO_MANY_REQUESTS, "temporarily_unavailable", "Too many requests.");
        }
        final String consentId = service.createConsent(authorization, owner, request.getSession().getId());
        page(response, HttpServletResponse.SC_OK,
                pages(request).consent(config.issuer() + PATH_PREFIX + "consent", config.issuer() + PATH_PREFIX + "grants", consentId,
                        user.getUserId(), client, authorization.redirectUri()),
                OAuthPages.contentSecurityPolicy(config.issuer(), authorization.redirectUri()));
    }

    /** Shows why a logged-in user cannot grant access now, and returns false, or returns true. */
    private boolean canGrant(final HttpServletRequest request, final HttpServletResponse response, final FessUserBean user,
            final OAuthServerConfig config) throws IOException {
        if (user.isPasswordChangeRequired()) {
            // Fess enforces the change in its own actions only, which these paths are not.
            page(response, HttpServletResponse.SC_FORBIDDEN,
                    pages(request).error("error.passwordChange", config.issuer() + "/login/", "error.passwordChange.link"), null);
            return false;
        }
        // Permissions that are still loading would lack the denying ones too.
        final FessUser.PermissionState state = user.getFessUser().getPermissionState();
        if (state != FessUser.PermissionState.RESOLVED) {
            page(response, HttpServletResponse.SC_OK,
                    pages(request).error(state == FessUser.PermissionState.PENDING ? "error.pending" : "error.permissions", null, null),
                    null);
            return false;
        }
        return true;
    }

    private void consent(final HttpServletRequest request, final HttpServletResponse response, final OAuthServerConfig config)
            throws IOException {
        final Map<String, String> form = form(request);
        final String decision = form.get("decision");
        final FessUserBean user = getLoginUser();
        final HttpSession session = request.getSession(false);
        if (user == null || session == null) {
            throw new OAuthException("invalid_request", "error.signIn");
        }
        if (!"allow".equals(decision) && !"deny".equals(decision)) {
            throw new OAuthException("invalid_request", "error.retry");
        }
        if (!canGrant(request, response, user, config)) {
            return;
        }
        redirect(response, 303, getOAuthServer().getService()
                .decide(form.get("consent_id"), "allow".equals(decision), toOAuthUser(user), session.getId(), config));
    }

    private void grants(final HttpServletRequest request, final HttpServletResponse response, final OAuthServerConfig config)
            throws IOException {
        final boolean post = "POST".equals(request.getMethod());
        if (!post && !requireMethod("GET", request, response)) {
            return;
        }
        final FessUserBean user = getLoginUser();
        if (user == null) {
            if (post) {
                throw new OAuthException("invalid_request", "error.signIn");
            }
            saveLoginRedirect();
            redirect(response, HttpServletResponse.SC_FOUND, config.issuer() + "/sso/");
            return;
        }
        if (user.isPasswordChangeRequired()) {
            page(response, HttpServletResponse.SC_FORBIDDEN,
                    pages(request).error("error.passwordChange", config.issuer() + "/login/", "error.passwordChange.link"), null);
            return;
        }
        final OAuthService service = getOAuthServer().getService();
        final OAuthUser owner = toOAuthUser(user);
        final boolean admin = isAdmin(user);
        final HttpSession session = request.getSession();
        if (post) {
            final Map<String, String> form = form(request);
            final String expected = (String) session.getAttribute(CSRF_ATTRIBUTE);
            final String actual = form.get("csrf_token");
            if (expected == null || actual == null
                    || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8))) {
                throw new OAuthException(403, "invalid_request", "error.retry");
            }
            service.revokeGrant(form.get("grant_id"), owner, admin);
            redirect(response, 303, config.issuer() + PATH_PREFIX + "grants");
            return;
        }
        String csrfToken = (String) session.getAttribute(CSRF_ATTRIBUTE);
        if (csrfToken == null) {
            csrfToken = OAuthTokens.random("");
            session.setAttribute(CSRF_ATTRIBUTE, csrfToken);
        }
        page(response, HttpServletResponse.SC_OK,
                pages(request).grants(config.issuer() + PATH_PREFIX + "grants", csrfToken, service.listGrants(owner, admin)),
                OAuthPages.contentSecurityPolicy(config.issuer(), null));
    }

    /** Notes in the session when an authorization request was sent to log in, keeping the newest few. */
    private void rememberStart(final HttpSession session, final String queryHash) {
        final Map<String, Long> starts = readStarts(session);
        starts.remove(queryHash);
        while (starts.size() >= MAX_PENDING_LOGINS) {
            starts.remove(starts.keySet().iterator().next());
        }
        starts.put(queryHash, currentTimeMillis());
        writeStarts(session, starts);
    }

    private Long forgetStart(final HttpSession session, final String queryHash) {
        final Map<String, Long> starts = readStarts(session);
        final Long started = starts.remove(queryHash);
        if (started != null) {
            writeStarts(session, starts);
        }
        return started;
    }

    // Kept as one string, which every session store can serialize.
    private static Map<String, Long> readStarts(final HttpSession session) {
        final Map<String, Long> starts = new LinkedHashMap<>();
        if (session.getAttribute(STARTED_ATTRIBUTE) instanceof final String value && !value.isEmpty()) {
            for (final String entry : value.split(",")) {
                final int separator = entry.indexOf('=');
                starts.put(entry.substring(0, separator), Long.valueOf(entry.substring(separator + 1)));
            }
        }
        return starts;
    }

    private static void writeStarts(final HttpSession session, final Map<String, Long> starts) {
        session.setAttribute(STARTED_ATTRIBUTE,
                String.join(",", starts.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()));
    }

    // ----- output

    private static boolean requireMethod(final String method, final HttpServletRequest request, final HttpServletResponse response) {
        if (method.equals(request.getMethod())) {
            return true;
        }
        response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        response.setHeader("Allow", method);
        return false;
    }

    private static void redirect(final HttpServletResponse response, final int status, final String location) {
        response.setStatus(status);
        response.setHeader("Location", location);
        response.setHeader("Referrer-Policy", "same-origin");
    }

    private static void page(final HttpServletResponse response, final int status, final String html, final String policy)
            throws IOException {
        response.setHeader("Content-Security-Policy", policy != null ? policy : OAuthPages.MESSAGE_POLICY);
        response.setHeader("X-Frame-Options", "DENY");
        // no-referrer would make the Origin of the form post "null".
        response.setHeader("Referrer-Policy", "same-origin");
        write(response, status, "text/html; charset=UTF-8", html);
    }

    private static void json(final HttpServletResponse response, final int status, final Map<String, Object> body) throws IOException {
        write(response, status, "application/json; charset=UTF-8", Json.write(body));
    }

    private static void write(final HttpServletResponse response, final int status, final String contentType, final String body)
            throws IOException {
        response.setStatus(status);
        response.setContentType(contentType);
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        response.setContentLength(bytes.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(bytes);
        }
    }

    // ----- seams

    /**
     * Reads the request body.
     *
     * @param request the HTTP request
     * @param length the maximum number of bytes
     * @return up to {@code length} bytes
     * @throws IOException if the body cannot be read
     */
    protected byte[] readBody(final HttpServletRequest request, final int length) throws IOException {
        return request.getInputStream().readNBytes(length);
    }

    /**
     * Tests whether {@code mcp.auth.mode} selects the built-in authorization server.
     *
     * @return true when it does
     */
    protected boolean isActive() {
        return OAuthServer.AUTH_MODE.equals(McpApiManager
                .normalizeAuthMode(ComponentUtil.getFessConfig().getSystemProperty("mcp.auth.mode", McpApiManager.AUTH_MODE_NONE)));
    }

    /**
     * Tests {@code mcp.enabled}.
     *
     * @return true when the endpoint is enabled
     */
    protected boolean isEnabled() {
        return ComponentUtil.getFessConfig().getSystemPropertyAsBoolean("mcp.enabled", true);
    }

    /**
     * Returns the built-in authorization server component.
     *
     * @return the component
     */
    protected OAuthServer getOAuthServer() {
        return ComponentUtil.getComponent(OAuthServer.class);
    }

    /**
     * Returns the logged-in user, ending a session Fess would end.
     *
     * @return the user, or null
     */
    protected FessUserBean getLoginUser() {
        return ComponentUtil.getFessLoginAssist().getSavedUserBean().orElse(null);
    }

    /**
     * Describes the logged-in user as the owner of a grant. A local user carries the fields of the document the session's permissions came from, so a later difference from the stored document ends the grant.
     *
     * @param user the logged-in user
     * @return the user
     */
    protected OAuthUser toOAuthUser(final FessUserBean user) {
        return OAuthServer.toOAuthUser(user);
    }

    /**
     * Tests whether the user may see every grant.
     *
     * @param user the logged-in user
     * @return true for an administrator
     */
    protected boolean isAdmin(final FessUserBean user) {
        return user.hasRoles(ComponentUtil.getFessConfig().getAuthenticationAdminRolesAsArray());
    }

    /**
     * Saves this request, so that a login returns to it.
     */
    protected void saveLoginRedirect() {
        ComponentUtil.getFessLoginAssist().saveRequestedLoginRedirectInfo();
    }

    /**
     * Returns the address the rate limit is counted for.
     *
     * @param request the HTTP request
     * @return the address
     */
    protected String getClientIp(final HttpServletRequest request) {
        return ComponentUtil.getRateLimitHelper().getClientIp(request);
    }

    /**
     * Returns the current time.
     *
     * @return epoch milliseconds
     */
    protected long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    /**
     * Returns the pages in the language of the request.
     *
     * @param request the HTTP request
     * @return the pages
     */
    protected OAuthPages pages(final HttpServletRequest request) {
        return new OAuthPages(request.getLocale());
    }

    /**
     * Writes the configured API response headers.
     *
     * @param response the response
     */
    protected void writeApiHeaders(final HttpServletResponse response) {
        final List<Pair<String, String>> headers = ComponentUtil.getFessConfig().getApiJsonResponseHeaderList();
        McpApiManager.applyApiJsonResponseHeaders(response, headers);
    }
}
