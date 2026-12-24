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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.fess.util.LogUtil;

/**
 * The built-in authorization server without its HTTP surface: client registration, consent, the
 * authorization code and refresh token grants, revocation and token verification.
 *
 * <p>A grant document is written once and only ever deleted, so a request that races a revocation cannot
 * bring the grant back. Everything that may be used once is consumed by creating a {@code used} document,
 * which is atomic across nodes.</p>
 */
public class OAuthService {

    private static final Logger logger = LogManager.getLogger(OAuthService.class);

    /** The scope that allows searching. */
    public static final String SCOPE_SEARCH = "fess:search";

    /** The scope a client asks for to get refresh tokens. */
    public static final String SCOPE_OFFLINE = "offline_access";

    /** The prefix of an access token. */
    public static final String ACCESS_TOKEN_PREFIX = "fmcp_at_";

    static final long CODE_TTL_MILLIS = 60_000L;

    static final long CONSENT_TTL_MILLIS = 600_000L;

    static final int MAX_UNAUTHORIZED_CLIENTS = 1000;

    static final long UNAUTHORIZED_CLIENT_TTL_MILLIS = 24L * 60 * 60 * 1000;

    static final long CLIENT_IDLE_TTL_MILLIS = 90L * 24 * 60 * 60 * 1000;

    static final int MAX_CONSENTS_PER_SESSION = 5;

    static final int MAX_REDIRECT_URIS = 5;

    static final int MAX_CLIENT_NAME_LENGTH = 100;

    static final int MAX_STATE_LENGTH = 512;

    private static final int MAX_LISTED_GRANTS = 1000;

    static final int MAX_GRANTS_PER_USER = 50;

    private static final int MAX_CLIENT_ID_LENGTH = 100;

    private static final int MAX_EVICTIONS = 100;

    private static final String TYPE = "type";

    private static final String EXPIRES_AT = "expires_at";

    private static final String CREATED_AT = "created_at";

    private static final String CLIENT_ID = "client_id";

    private static final String GRANT_ID = "grant_id";

    private final OAuthStore store;

    private final BiConsumer<String, Map<String, String>> audit;

    private final Function<String, Optional<OAuthUser.LocalUser>> localUsers;

    private final LongSupplier localCheckIntervalMillis;

    private final LongSupplier clock;

    /** When a local grant was last compared with its user document. */
    private final Map<String, Long> checkedGrants = new ConcurrentHashMap<>();

    /**
     * Creates the service.
     *
     * @param store where credentials are kept
     * @param localUsers looks up the stored document of a local user
     * @param localCheckIntervalMillis how long a comparison with that document is trusted
     * @param clock the current time in milliseconds
     */
    public OAuthService(final OAuthStore store, final Function<String, Optional<OAuthUser.LocalUser>> localUsers,
            final LongSupplier localCheckIntervalMillis, final LongSupplier clock) {
        this(store, localUsers, localCheckIntervalMillis, clock, (action, params) -> {});
    }

    /**
     * Creates the service with an audit trail.
     *
     * @param store where credentials are kept
     * @param localUsers looks up the stored document of a local user
     * @param localCheckIntervalMillis how long a comparison with that document is trusted
     * @param clock the current time in milliseconds
     * @param audit receives each grant and revocation
     */
    public OAuthService(final OAuthStore store, final Function<String, Optional<OAuthUser.LocalUser>> localUsers,
            final LongSupplier localCheckIntervalMillis, final LongSupplier clock, final BiConsumer<String, Map<String, String>> audit) {
        this.audit = audit;
        this.store = store;
        this.localUsers = localUsers;
        this.localCheckIntervalMillis = localCheckIntervalMillis;
        this.clock = clock;
    }

    /**
     * A registered client.
     *
     * @param clientId the client id
     * @param clientName the self-reported name, sanitized
     * @param redirectUris the registered redirect URIs
     * @param createdAt epoch milliseconds
     */
    public record Client(String clientId, String clientName, List<String> redirectUris, long createdAt) {
    }

    /**
     * A validated authorization request.
     *
     * @param clientId the client id
     * @param redirectUri the requested redirect URI
     * @param state the client state, or null
     * @param codeChallenge the PKCE S256 challenge
     * @param scope the scope to grant
     */
    public record AuthorizationRequest(String clientId, String redirectUri, String state, String codeChallenge, String scope) {
    }

    /**
     * What a user has granted to a client.
     *
     * @param grantId the grant id
     * @param userType the kind of user
     * @param userId the user name
     * @param permissions the permissions searches run with
     * @param clientId the client id
     * @param clientName the self-reported client name
     * @param scope the granted scope
     * @param createdAt epoch milliseconds
     * @param expiresAt epoch milliseconds
     */
    public record Grant(String grantId, String userType, String userId, List<String> permissions, String clientId, String clientName,
            String scope, long createdAt, long expiresAt) {
    }

    // ----- registration

    /**
     * Registers a public client (RFC 7591) and returns the registration response.
     *
     * @param metadata the client metadata
     * @param config the server settings
     * @return the registration response
     */
    public Map<String, Object> register(final Map<String, Object> metadata, final OAuthServerConfig config) {
        final List<String> redirectUris = strings(metadata.get("redirect_uris"));
        if (redirectUris == null || redirectUris.isEmpty() || redirectUris.size() > MAX_REDIRECT_URIS
                || !redirectUris.stream().allMatch(uri -> RedirectUris.isAllowed(uri, config.allowedRedirectUris()))) {
            throw new OAuthException("invalid_redirect_uri",
                    "redirect_uris must be 1 to 5 URLs, each http on 127.0.0.1, [::1] or localhost, or listed in "
                            + "mcp.oauth.server.allowed.redirect.uris.");
        }
        final Object authMethod = metadata.get("token_endpoint_auth_method");
        if (authMethod != null && !"none".equals(authMethod)) {
            throw invalidMetadata("Only public clients (token_endpoint_auth_method=none) are supported.");
        }
        requireSubset(metadata.get("grant_types"), List.of("authorization_code", "refresh_token"), "grant_types");
        requireSubset(metadata.get("response_types"), List.of("code"), "response_types");
        for (final String key : List.of("jwks", "jwks_uri", "software_statement")) {
            if (metadata.containsKey(key)) {
                throw invalidMetadata(key + " is not supported.");
            }
        }
        final Object name = metadata.get("client_name");
        if (name != null && !(name instanceof String)) {
            throw invalidMetadata("client_name must be a string.");
        }

        final long now = clock.getAsLong();
        final Map<String, Object> unauthorized = Map.of(TYPE, "client", "authorized", false);
        final long excess = store.count(unauthorized) - MAX_UNAUTHORIZED_CLIENTS + 1;
        if (excess > 0) {
            // The oldest go first: refusing instead would let anyone lock every new client out.
            store.find(unauthorized, (int) Math.min(excess, MAX_EVICTIONS)).forEach(s -> store.delete("client:" + string(s, CLIENT_ID)));
        }

        final String clientId = OAuthTokens.random("fmcp_cl_");
        final String clientName = sanitizeName((String) name);
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put(TYPE, "client");
        source.put(CLIENT_ID, clientId);
        source.put("client_name", clientName);
        source.put("redirect_uris", redirectUris);
        source.put(CREATED_AT, now);
        source.put("authorized", false);
        source.put("last_used_at", now);
        store.put("client:" + clientId, source);
        logger.info("[MCP] Registered an OAuth client. client_id={}", clientId);

        final Map<String, Object> response = new LinkedHashMap<>();
        response.put(CLIENT_ID, clientId);
        response.put("client_id_issued_at", now / 1000);
        response.put("client_name", clientName);
        response.put("redirect_uris", redirectUris);
        response.put("token_endpoint_auth_method", "none");
        response.put("grant_types", List.of("authorization_code", "refresh_token"));
        response.put("response_types", List.of("code"));
        return response;
    }

    private static OAuthException invalidMetadata(final String description) {
        return new OAuthException("invalid_client_metadata", description);
    }

    private static void requireSubset(final Object value, final List<String> supported, final String key) {
        if (value == null) {
            return;
        }
        final List<String> values = strings(value);
        if (values == null || !supported.containsAll(values)) {
            throw invalidMetadata("Unsupported " + key + ".");
        }
    }

    private static List<String> strings(final Object value) {
        if (!(value instanceof final List<?> list) || !list.stream().allMatch(String.class::isInstance)) {
            return null;
        }
        return list.stream().map(String.class::cast).toList();
    }

    /** Removes characters that could disguise the name on the consent page and limits its length. */
    static String sanitizeName(final String name) {
        if (name == null) {
            return "";
        }
        final StringBuilder buf = new StringBuilder();
        name.codePoints().filter(c -> {
            final int type = Character.getType(c);
            return type != Character.CONTROL && type != Character.FORMAT && type != Character.LINE_SEPARATOR
                    && type != Character.PARAGRAPH_SEPARATOR && type != Character.SURROGATE && type != Character.UNASSIGNED;
        }).limit(MAX_CLIENT_NAME_LENGTH).forEach(buf::appendCodePoint);
        return buf.toString().trim();
    }

    /**
     * Looks up a registered client.
     *
     * @param clientId the client id
     * @return the client, or empty
     */
    public Optional<Client> findClient(final String clientId) {
        if (clientId == null || clientId.isEmpty() || clientId.length() > MAX_CLIENT_ID_LENGTH) {
            return Optional.empty();
        }
        return store.get("client:" + clientId)
                .map(s -> new Client(clientId, string(s, "client_name"), strings(s.get("redirect_uris")), number(s, CREATED_AT)));
    }

    private void touchClient(final String clientId) {
        store.get("client:" + clientId).ifPresent(source -> {
            final Map<String, Object> updated = new LinkedHashMap<>(source);
            updated.put("last_used_at", clock.getAsLong());
            updated.put("authorized", true);
            store.put("client:" + clientId, updated);
        });
    }

    // ----- authorization

    /**
     * Returns the client of an authorization request. A failure here must be shown to the user and never
     * be redirected, because the redirect URI is not yet trusted.
     *
     * @param params the request parameters
     * @param config the server settings
     * @return the client
     */
    public Client requireClient(final Map<String, String> params, final OAuthServerConfig config) {
        final Client client = findClient(params.get(CLIENT_ID))
                .orElseThrow(() -> new OAuthException("invalid_client", "Unknown client_id. Sign in again from your MCP client."));
        final String redirectUri = params.get("redirect_uri");
        // The list may have changed since the registration.
        if (!RedirectUris.isAllowed(redirectUri, config.allowedRedirectUris())
                || client.redirectUris().stream().noneMatch(registered -> RedirectUris.matches(registered, redirectUri))) {
            throw new OAuthException("invalid_request", "redirect_uri is not registered for this client.");
        }
        return client;
    }

    /**
     * Validates the rest of an authorization request. A failure here is redirected to the client.
     *
     * @param client the client of the request
     * @param params the request parameters
     * @param config the server settings
     * @return the validated request
     */
    public AuthorizationRequest parseAuthorization(final Client client, final Map<String, String> params, final OAuthServerConfig config) {
        final String state = params.get("state");
        if (state != null && state.length() > MAX_STATE_LENGTH) {
            throw new OAuthException("invalid_request", "state is too long.");
        }
        if (!"code".equals(params.get("response_type"))) {
            throw new OAuthException("unsupported_response_type", "Only response_type=code is supported.");
        }
        if (!"S256".equals(params.get("code_challenge_method")) || !OAuthTokens.isValidChallenge(params.get("code_challenge"))) {
            throw new OAuthException("invalid_request", "PKCE with code_challenge_method=S256 is required.");
        }
        if (!config.isResource(params.get("resource"))) {
            throw new OAuthException("invalid_target", "resource must be " + config.resource() + ".");
        }
        final String requested = params.get("scope");
        final boolean offline = requested != null && List.of(requested.split(" ")).contains(SCOPE_OFFLINE);
        return new AuthorizationRequest(client.clientId(), params.get("redirect_uri"), state, params.get("code_challenge"),
                offline ? SCOPE_SEARCH + " " + SCOPE_OFFLINE : SCOPE_SEARCH);
    }

    /**
     * Keeps a validated request until the user answers the consent page, and returns the random id that the
     * page posts back. The id also serves as the CSRF token.
     *
     * @param request the validated authorization request
     * @param user the logged-in user
     * @param sessionId the id of the browser session
     * @return the random consent id
     */
    public String createConsent(final AuthorizationRequest request, final OAuthUser user, final String sessionId) {
        final long now = clock.getAsLong();
        final Map<String, Object> ofSession = Map.of(TYPE, "consent", "session_hash", OAuthTokens.hash(sessionId));
        final List<Map<String, Object>> pending = store.find(ofSession, MAX_CONSENTS_PER_SESSION * 2);
        for (int i = 0; i <= pending.size() - MAX_CONSENTS_PER_SESSION; i++) {
            store.delete("consent:" + string(pending.get(i), "consent_hash"));
        }
        final String consentId = OAuthTokens.random("fmcp_cs_");
        final String hash = OAuthTokens.hash(consentId);
        final Map<String, Object> source = new LinkedHashMap<>(ofSession);
        source.put("consent_hash", hash);
        source.put("user_type", user.type());
        source.put("user_id", user.id());
        source.put(CLIENT_ID, request.clientId());
        source.put("redirect_uri", request.redirectUri());
        source.put("state", request.state());
        source.put("code_challenge", request.codeChallenge());
        source.put("scope", request.scope());
        source.put(CREATED_AT, now);
        source.put(EXPIRES_AT, now + CONSENT_TTL_MILLIS);
        store.put("consent:" + hash, source);
        return consentId;
    }

    /**
     * Applies the answer to a consent page and returns the URL to send the browser to.
     *
     * @param consentId the id the consent page posted
     * @param allow whether the user allowed the access
     * @param user the logged-in user
     * @param sessionId the id of the browser session
     * @param config the server settings
     * @return the URL to send the browser to
     */
    public String decide(final String consentId, final boolean allow, final OAuthUser user, final String sessionId,
            final OAuthServerConfig config) {
        final long now = clock.getAsLong();
        final OAuthException expired = new OAuthException("invalid_request", "error.retry");
        if (consentId == null) {
            throw expired;
        }
        final String hash = OAuthTokens.hash(consentId);
        final Map<String, Object> consent = store.get("consent:" + hash).orElseThrow(() -> expired);
        if (number(consent, EXPIRES_AT) <= now || !OAuthTokens.hash(sessionId).equals(string(consent, "session_hash"))
                || !user.type().equals(string(consent, "user_type")) || !user.id().equals(string(consent, "user_id"))) {
            throw expired;
        }
        if (!consume(hash, null, number(consent, EXPIRES_AT))) {
            throw expired;
        }
        store.delete("consent:" + hash);

        final String redirectUri = string(consent, "redirect_uri");
        if (!RedirectUris.isAllowed(redirectUri, config.allowedRedirectUris())) {
            // Taken off the list while the page was open.
            throw expired;
        }
        final String state = string(consent, "state");
        if (!allow) {
            return errorRedirect(redirectUri, state, new OAuthException("access_denied", "The user denied the request."), config);
        }
        final String clientId = string(consent, CLIENT_ID);
        final Client client =
                findClient(clientId).orElseThrow(() -> new OAuthException("invalid_client", "The client is no longer registered."));

        final String grantId = OAuthTokens.random("fmcp_gr_");
        final long grantExpiresAt = now + (user.isLocal() ? config.grantTtl() : config.externalGrantTtl()) * 1000;
        final Map<String, Object> grant = new LinkedHashMap<>();
        grant.put(TYPE, "grant");
        grant.put(GRANT_ID, grantId);
        grant.put("user_type", user.type());
        grant.put("user_id", user.id());
        grant.put("permissions", user.permissions());
        grant.put(CLIENT_ID, clientId);
        grant.put("client_name", client.clientName());
        grant.put("resource", config.resource());
        grant.put("scope", string(consent, "scope"));
        grant.put(CREATED_AT, now);
        grant.put(EXPIRES_AT, grantExpiresAt);
        if (user.isLocal()) {
            grant.put("doc_id", user.local().docId());
            grant.put("password_changed_at", user.local().passwordChangedAt());
            grant.put("roles", user.local().roles());
            grant.put("groups", user.local().groups());
        }
        limitGrants(user);
        store.put("grant:" + grantId, grant);

        final String code = OAuthTokens.random("fmcp_ac_");
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put(TYPE, "code");
        source.put(GRANT_ID, grantId);
        source.put(CLIENT_ID, clientId);
        source.put("redirect_uri", redirectUri);
        source.put("code_challenge", string(consent, "code_challenge"));
        source.put(CREATED_AT, now);
        source.put("code_expires_at", now + CODE_TTL_MILLIS);
        source.put(EXPIRES_AT, grantExpiresAt);
        store.put("code:" + OAuthTokens.hash(code), source);
        logger.info("[MCP] Granted access. user={}, userType={}, client_id={}", LogUtil.sanitize(user.id()), user.type(), clientId);
        audit("mcp_oauth_grant", grant, null);

        final Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        params.put("state", state);
        params.put("iss", config.issuer());
        return appendQuery(redirectUri, params);
    }

    /** Makes room for one more grant of the user by ending the oldest ones. */
    private void limitGrants(final OAuthUser user) {
        final Map<String, Object> own = Map.of(TYPE, "grant", "user_type", user.type(), "user_id", user.id());
        final long excess = store.count(own) - MAX_GRANTS_PER_USER + 1;
        if (excess > 0) {
            store.find(own, (int) Math.min(excess, MAX_EVICTIONS))
                    .forEach(g -> revokeGrant(string(g, GRANT_ID), "the user has too many grants"));
        }
    }

    private void audit(final String action, final Map<String, Object> grant, final String reason) {
        final Map<String, String> params = new LinkedHashMap<>();
        params.put("user", String.valueOf(LogUtil.sanitize(string(grant, "user_id"))));
        params.put("user_type", String.valueOf(string(grant, "user_type")));
        params.put(CLIENT_ID, String.valueOf(string(grant, CLIENT_ID)));
        params.put(GRANT_ID, String.valueOf(string(grant, GRANT_ID)));
        if (reason != null) {
            params.put("reason", String.valueOf(LogUtil.sanitize(reason)));
        }
        audit.accept(action, params);
    }

    /**
     * Returns the redirect that reports an authorization error to the client.
     *
     * @param redirectUri the redirect URI of the request, or null
     * @param state the client state, or null
     * @param e the error to report
     * @param config the server settings
     * @return the URL
     */
    public String errorRedirect(final String redirectUri, final String state, final OAuthException e, final OAuthServerConfig config) {
        final Map<String, String> params = new LinkedHashMap<>();
        params.put("error", e.getError());
        params.put("error_description", e.getMessage());
        params.put("state", state != null && state.length() > MAX_STATE_LENGTH ? null : state);
        params.put("iss", config.issuer());
        return appendQuery(redirectUri, params);
    }

    private static String appendQuery(final String url, final Map<String, String> params) {
        final StringBuilder buf = new StringBuilder(url);
        char separator = url.indexOf('?') < 0 ? '?' : '&';
        for (final Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getValue() != null) {
                buf.append(separator)
                        .append(entry.getKey())
                        .append('=')
                        .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8).replace("+", "%20"));
                separator = '&';
            }
        }
        return buf.toString();
    }

    // ----- token endpoint

    /**
     * Handles a token request and returns the token response.
     *
     * @param form the form parameters
     * @param config the server settings
     * @return the token response
     */
    public Map<String, Object> token(final Map<String, String> form, final OAuthServerConfig config) {
        final String grantType = form.get("grant_type");
        if (!"authorization_code".equals(grantType) && !"refresh_token".equals(grantType)) {
            throw new OAuthException("unsupported_grant_type", "grant_type must be authorization_code or refresh_token.");
        }
        final String clientId = form.get(CLIENT_ID);
        if (findClient(clientId).isEmpty()) {
            throw new OAuthException(401, "invalid_client", "Unknown client_id.");
        }
        final Map<String, Object> response =
                "authorization_code".equals(grantType) ? exchangeCode(form, clientId, config) : refresh(form, clientId, config);
        touchClient(clientId);
        return response;
    }

    private Map<String, Object> exchangeCode(final Map<String, String> form, final String clientId, final OAuthServerConfig config) {
        final String code = form.get("code");
        if (code == null) {
            throw new OAuthException("invalid_request", "code is required.");
        }
        final String hash = OAuthTokens.hash(code);
        rejectReuse(hash, "authorization code");
        final Map<String, Object> source = store.get("code:" + hash).orElseThrow(OAuthService::invalidGrant);
        if (number(source, "code_expires_at") <= clock.getAsLong() || !clientId.equals(string(source, CLIENT_ID))
                || !string(source, "redirect_uri").equals(form.get("redirect_uri"))
                || !OAuthTokens.verifyPkce(form.get("code_verifier"), string(source, "code_challenge"))) {
            throw invalidGrant();
        }
        if (!config.isResource(form.get("resource"))) {
            throw new OAuthException("invalid_target", "resource must be " + config.resource() + ".");
        }
        final String grantId = string(source, GRANT_ID);
        if (!consume(hash, grantId, number(source, EXPIRES_AT))) {
            revokeGrant(grantId, "an authorization code was used twice");
            throw invalidGrant();
        }
        return issue(liveGrant(grantId, config), config);
    }

    private Map<String, Object> refresh(final Map<String, String> form, final String clientId, final OAuthServerConfig config) {
        final String token = form.get("refresh_token");
        if (token == null) {
            throw new OAuthException("invalid_request", "refresh_token is required.");
        }
        final String hash = OAuthTokens.hash(token);
        rejectReuse(hash, "refresh token");
        final Map<String, Object> source =
                store.get("token:" + hash).filter(s -> "refresh".equals(s.get(TYPE))).orElseThrow(OAuthService::invalidGrant);
        final Map<String, Object> grant = liveGrant(string(source, GRANT_ID), config);
        final String grantId = string(grant, GRANT_ID);
        if (!clientId.equals(string(grant, CLIENT_ID))) {
            throw invalidGrant();
        }
        if (form.get("resource") != null && !config.isResource(form.get("resource"))) {
            throw new OAuthException("invalid_target", "resource must be " + config.resource() + ".");
        }
        if (!userUnchanged(grant)) {
            revokeGrant(grantId, "the user was changed or removed");
            throw invalidGrant();
        }
        if (!consume(hash, grantId, number(grant, EXPIRES_AT))) {
            revokeGrant(grantId, "a refresh token was used twice");
            throw invalidGrant();
        }
        return issue(grant, config);
    }

    private static OAuthException invalidGrant() {
        return new OAuthException("invalid_grant", "The grant is invalid, expired or revoked.");
    }

    private void rejectReuse(final String hash, final String what) {
        store.get("used:" + hash).ifPresent(used -> {
            revokeGrant(string(used, GRANT_ID), what + " was presented again");
            throw invalidGrant();
        });
    }

    private boolean consume(final String hash, final String grantId, final long expiresAt) {
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put(TYPE, "used");
        source.put(GRANT_ID, grantId);
        source.put(EXPIRES_AT, expiresAt);
        return store.create("used:" + hash, source);
    }

    private Map<String, Object> liveGrant(final String grantId, final OAuthServerConfig config) {
        final Map<String, Object> grant = store.get("grant:" + grantId).orElseThrow(OAuthService::invalidGrant);
        if (number(grant, EXPIRES_AT) <= clock.getAsLong() || !config.resource().equals(string(grant, "resource"))) {
            throw invalidGrant();
        }
        return grant;
    }

    private Map<String, Object> issue(final Map<String, Object> grant, final OAuthServerConfig config) {
        final long now = clock.getAsLong();
        final String grantId = string(grant, GRANT_ID);
        final long grantExpiresAt = number(grant, EXPIRES_AT);
        final long accessExpiresAt = Math.min(now + config.accessTokenTtl() * 1000, grantExpiresAt);
        final String accessToken = OAuthTokens.random(ACCESS_TOKEN_PREFIX);
        final String refreshToken = OAuthTokens.random("fmcp_rt_");
        storeToken(accessToken, "access", grantId, accessExpiresAt);
        storeToken(refreshToken, "refresh", grantId, grantExpiresAt);
        final Map<String, Object> response = new LinkedHashMap<>();
        response.put("access_token", accessToken);
        response.put("token_type", "Bearer");
        response.put("expires_in", (accessExpiresAt - now) / 1000);
        response.put("refresh_token", refreshToken);
        response.put("scope", string(grant, "scope"));
        return response;
    }

    private void storeToken(final String token, final String type, final String grantId, final long expiresAt) {
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put(TYPE, type);
        source.put(GRANT_ID, grantId);
        source.put(EXPIRES_AT, expiresAt);
        store.put("token:" + OAuthTokens.hash(token), source);
    }

    // ----- revocation and verification

    /**
     * Revokes a token (RFC 7009): a refresh token ends the whole grant, an access token only itself.
     * A token that is unknown or belongs to another client is ignored.
     *
     * @param form the form parameters
     */
    public void revoke(final Map<String, String> form) {
        final String clientId = form.get(CLIENT_ID);
        final String token = form.get("token");
        if (clientId == null || token == null) {
            throw new OAuthException("invalid_request", "client_id and token are required.");
        }
        final String id = "token:" + OAuthTokens.hash(token);
        store.get(id).ifPresent(source -> {
            final String grantId = string(source, GRANT_ID);
            store.get("grant:" + grantId).filter(grant -> clientId.equals(string(grant, CLIENT_ID))).ifPresent(grant -> {
                if ("refresh".equals(source.get(TYPE))) {
                    revokeGrant(grantId, "the client revoked it");
                } else {
                    store.delete(id);
                }
            });
        });
    }

    private void revokeGrant(final String grantId, final String reason) {
        if (grantId == null) {
            return;
        }
        store.get("grant:" + grantId).ifPresent(grant -> {
            store.delete("grant:" + grantId);
            logger.warn("[MCP] Revoked a grant: {}. user={}, userType={}, client_id={}, grant={}", LogUtil.sanitize(reason),
                    LogUtil.sanitize(string(grant, "user_id")), string(grant, "user_type"), string(grant, CLIENT_ID), grantId);
            audit("mcp_oauth_revoke", grant, reason);
        });
        checkedGrants.remove(grantId);
    }

    /**
     * Returns the grant behind an access token.
     *
     * @param accessToken the bearer token
     * @param config the server settings
     * @return the grant
     */
    public Grant authenticate(final String accessToken, final OAuthServerConfig config) {
        final OAuthException invalid = new OAuthException(401, "invalid_token", "The access token is invalid or expired.");
        if (accessToken == null || !accessToken.startsWith(ACCESS_TOKEN_PREFIX)) {
            throw invalid;
        }
        final long now = clock.getAsLong();
        final Map<String, Object> token = store.get("token:" + OAuthTokens.hash(accessToken))
                .filter(s -> "access".equals(s.get(TYPE)) && number(s, EXPIRES_AT) > now)
                .orElseThrow(() -> invalid);
        final String grantId = string(token, GRANT_ID);
        final Map<String, Object> grant = store.get("grant:" + grantId).orElseThrow(() -> invalid);
        if (number(grant, EXPIRES_AT) <= now || !config.resource().equals(string(grant, "resource"))) {
            throw invalid;
        }
        final Long checked = checkedGrants.get(grantId);
        if (checked == null || now - checked >= localCheckIntervalMillis.getAsLong()) {
            if (!userUnchanged(grant)) {
                revokeGrant(grantId, "the user was changed or removed");
                throw invalid;
            }
            checkedGrants.put(grantId, now);
        }
        return toGrant(grant);
    }

    /** A grant of a local user ends when the password, the roles or the groups change, or the user is gone. */
    private boolean userUnchanged(final Map<String, Object> grant) {
        if (!OAuthUser.TYPE_LOCAL.equals(grant.get("user_type"))) {
            return true;
        }
        final OAuthUser.LocalUser granted = new OAuthUser.LocalUser(string(grant, "doc_id"), number(grant, "password_changed_at"),
                strings(grant.get("roles")), strings(grant.get("groups")));
        return localUsers.apply(string(grant, "user_id")).map(granted::equals).orElse(false);
    }

    /**
     * Returns the live grants of a user, or of everyone when {@code all} is true.
     *
     * @param user the logged-in user
     * @param all true to include the grants of every user
     * @return the grants
     */
    public List<Grant> listGrants(final OAuthUser user, final boolean all) {
        final long now = clock.getAsLong();
        final Map<String, Object> terms =
                all ? Map.of(TYPE, "grant") : Map.of(TYPE, "grant", "user_type", user.type(), "user_id", user.id());
        final List<Grant> grants = new ArrayList<>();
        store.findNewest(terms, MAX_LISTED_GRANTS).stream().filter(s -> number(s, EXPIRES_AT) > now).forEach(s -> grants.add(toGrant(s)));
        return grants;
    }

    /**
     * Revokes a grant of the user, or anyone's when {@code all} is true.
     *
     * @param grantId the grant id
     * @param user the logged-in user
     * @param all true to include the grants of every user
     */
    public void revokeGrant(final String grantId, final OAuthUser user, final boolean all) {
        if (grantId == null) {
            return;
        }
        store.get("grant:" + grantId)
                .filter(s -> all || user.type().equals(s.get("user_type")) && user.id().equals(s.get("user_id")))
                .ifPresent(s -> revokeGrant(grantId, "revoked by " + user.id()));
    }

    /** Removes what has expired and the clients that are no longer used. */
    public void cleanup() {
        final long now = clock.getAsLong();
        store.deleteOlder(Map.of(), EXPIRES_AT, now);
        store.deleteOlder(Map.of(TYPE, "client", "authorized", false), CREATED_AT, now - UNAUTHORIZED_CLIENT_TTL_MILLIS);
        store.deleteOlder(Map.of(TYPE, "client", "authorized", true), "last_used_at", now - CLIENT_IDLE_TTL_MILLIS);
        checkedGrants.values().removeIf(checked -> now - checked > UNAUTHORIZED_CLIENT_TTL_MILLIS);
    }

    private static Grant toGrant(final Map<String, Object> source) {
        final List<String> permissions = strings(source.get("permissions"));
        return new Grant(string(source, GRANT_ID), string(source, "user_type"), string(source, "user_id"),
                permissions == null ? List.of() : permissions, string(source, CLIENT_ID), string(source, "client_name"),
                string(source, "scope"), number(source, CREATED_AT), number(source, EXPIRES_AT));
    }

    private static String string(final Map<String, Object> source, final String key) {
        return (String) source.get(key);
    }

    private static long number(final Map<String, Object> source, final String key) {
        return source.get(key) instanceof final Number n ? n.longValue() : 0L;
    }
}
