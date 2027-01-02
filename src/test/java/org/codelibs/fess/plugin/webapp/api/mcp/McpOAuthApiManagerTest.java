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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.codelibs.curl.CurlException;
import org.codelibs.fess.entity.FessUser;
import org.codelibs.fess.mylasta.action.FessUserBean;
import org.codelibs.fess.plugin.webapp.mcp.handler.LogCapture;
import org.codelibs.fess.plugin.webapp.mcp.json.Json;
import org.codelibs.fess.plugin.webapp.mcp.oauth.InMemoryOAuthStore;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServer;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServerConfig;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthService;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthUser;
import org.dbflute.utflute.mocklet.MockletHttpServletRequestImpl;
import org.dbflute.utflute.mocklet.MockletHttpServletResponseImpl;
import org.junit.jupiter.api.Test;

public class McpOAuthApiManagerTest {

    private static final String ISSUER = "https://fess.example.com/fess";

    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    private final InMemoryOAuthStore store = new InMemoryOAuthStore();

    private long now = 1_000_000_000_000L;

    private final OAuthService service = new OAuthService(store, name -> Optional.empty(), () -> 0L, () -> now);

    private final TestManager manager = new TestManager();

    private final MockletHttpServletRequestImpl sessionHolder = McpHttpTestSupport.newRequest("GET", "/mcp-oauth/authorize");

    private static FessUserBean user(final FessUser.PermissionState state) {
        return new FessUserBean(new FessUser() {
            private static final long serialVersionUID = 1L;

            @Override
            public String getName() {
                return "alice";
            }

            @Override
            public String[] getRoleNames() {
                return new String[0];
            }

            @Override
            public String[] getGroupNames() {
                return new String[0];
            }

            @Override
            public String[] getPermissions() {
                return new String[] { "1alice" };
            }

            @Override
            public PermissionState getPermissionState() {
                return state;
            }
        });
    }

    class TestManager extends McpOAuthApiManager {
        boolean active = true;

        boolean enabled = true;

        String issuer = ISSUER;

        Set<String> allowedOrigins = Set.of();

        Set<String> allowedRedirectUris = Set.of();

        FessUserBean loginUser;

        boolean admin;

        int savedRedirects;

        String body = "";

        String clientIp = "192.0.2.1";

        @Override
        protected boolean isActive() {
            return active;
        }

        @Override
        protected boolean isEnabled() {
            return enabled;
        }

        @Override
        protected Set<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        @Override
        protected OAuthServer getOAuthServer() {
            return new OAuthServer() {
                @Override
                public OAuthService getService() {
                    return service;
                }

                @Override
                public Optional<OAuthServerConfig> getConfig() {
                    return Optional.ofNullable(issuer).map(i -> new OAuthServerConfig(i, 3600, 604800, 28800, allowedRedirectUris));
                }
            };
        }

        @Override
        protected FessUserBean getLoginUser() {
            return loginUser;
        }

        @Override
        protected OAuthUser toOAuthUser(final FessUserBean user) {
            return new OAuthUser("LdapUser", user.getUserId(), Arrays.asList(user.getPermissions()), null);
        }

        @Override
        protected boolean isAdmin(final FessUserBean user) {
            return admin;
        }

        @Override
        protected void saveLoginRedirect() {
            savedRedirects++;
        }

        @Override
        protected String getClientIp(final jakarta.servlet.http.HttpServletRequest request) {
            return clientIp;
        }

        @Override
        protected int getRateLimitIpv6PrefixLength() {
            return 64;
        }

        @Override
        protected long currentTimeMillis() {
            return now;
        }

        @Override
        protected void writeApiHeaders(final jakarta.servlet.http.HttpServletResponse response) {
            // needs the container
        }

        @Override
        protected byte[] readBody(final jakarta.servlet.http.HttpServletRequest request, final int length) {
            final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            return Arrays.copyOf(bytes, Math.min(bytes.length, length));
        }
    }

    private MockletHttpServletResponseImpl send(final MockletHttpServletRequestImpl request) {
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);
        try {
            manager.process(request, response, null);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
        return response;
    }

    private int registerStatus() {
        manager.body = "{\"redirect_uris\":[\"http://127.0.0.1/cb\"]}";
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        request.setContentType("application/json");
        return send(request).getStatus();
    }

    private String register() {
        manager.body = "{\"redirect_uris\":[\"http://127.0.0.1/cb\"],\"client_name\":\"<script>alert(1)</script>\"}";
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        request.setContentType("application/json");
        final MockletHttpServletResponseImpl response = send(request);
        assertEquals(201, response.getStatus());
        return (String) Json.parseObject(McpHttpTestSupport.bodyOf(response)).get("client_id");
    }

    private MockletHttpServletRequestImpl authorizeRequest(final Map<String, String> overrides) {
        final Map<String, String> params = new java.util.LinkedHashMap<>(Map.of("redirect_uri", "http://127.0.0.1:5000/cb", "response_type",
                "code", "code_challenge", CHALLENGE, "code_challenge_method", "S256", "resource", ISSUER + "/mcp"));
        params.putAll(overrides);
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("GET", "/mcp-oauth/authorize");
        params.forEach(request::addParameter);
        request.setQueryString(params.toString());
        // one browser session across requests
        final var session = sessionHolder.getSession();
        final MockletHttpServletRequestImpl shared = request;
        session.getAttributeNames()
                .asIterator()
                .forEachRemaining(name -> shared.getSession().setAttribute(name, session.getAttribute(name)));
        return shared;
    }

    private void keepSession(final MockletHttpServletRequestImpl request) {
        request.getSession()
                .getAttributeNames()
                .asIterator()
                .forEachRemaining(name -> sessionHolder.getSession().setAttribute(name, request.getSession().getAttribute(name)));
    }

    private static MockletHttpServletRequestImpl formRequest(final String path, final Map<String, String> params) {
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", path);
        request.setContentType("application/x-www-form-urlencoded; charset=UTF-8");
        params.forEach(request::addParameter);
        return request;
    }

    private static String hidden(final String html, final String name) {
        final Matcher matcher = Pattern.compile("name=\"" + name + "\" value=\"([^\"]+)\"").matcher(html);
        assertTrue(matcher.find(), html);
        return matcher.group(1);
    }

    @Test
    public void testNothingIsServedInAnotherMode() {
        manager.active = false;
        for (final String path : List.of("authorize", "consent", "register", "token", "revoke", "grants", "jwks")) {
            assertEquals(404, send(McpHttpTestSupport.newRequest("POST", "/mcp-oauth/" + path)).getStatus(), path);
        }
        assertTrue(store.docs.isEmpty());
    }

    @Test
    public void testAMissingIssuerClosesEveryEndpoint() {
        manager.issuer = null;
        for (final String path : List.of("authorize", "register", "token")) {
            assertEquals(503, send(McpHttpTestSupport.newRequest("POST", "/mcp-oauth/" + path)).getStatus(), path);
        }
        manager.issuer = ISSUER;
        manager.enabled = false;
        assertEquals(503, send(McpHttpTestSupport.newRequest("POST", "/mcp-oauth/token")).getStatus());
    }

    @Test
    public void testTheKeySetNamedByOpenIdConfigurationIsEmpty() {
        final MockletHttpServletResponseImpl response = send(McpHttpTestSupport.newRequest("GET", "/mcp-oauth/jwks"));
        assertEquals(200, response.getStatus());
        assertEquals(Map.of("keys", List.of()), Json.parseObject(McpHttpTestSupport.bodyOf(response)));
        assertEquals(405, send(McpHttpTestSupport.newRequest("POST", "/mcp-oauth/jwks")).getStatus());
    }

    @Test
    public void testRegistrationNeedsJsonAndIsRateLimited() {
        final MockletHttpServletRequestImpl simple = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        simple.setContentType("text/plain");
        manager.body = "{\"redirect_uris\":[\"http://127.0.0.1/cb\"]}";
        assertEquals(400, send(simple).getStatus());
        manager.body = "{\"client_name\":\"" + "x".repeat(9000) + "\"}";
        final MockletHttpServletRequestImpl large = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        large.setContentType("application/json");
        assertEquals(413, send(large).getStatus());
        for (int i = 0; i < 8; i++) {
            register();
        }
        assertEquals(429, send(large).getStatus());
    }

    @Test
    public void testAWebPageRegistersOnlyFromAListedOrigin() {
        manager.body = "{\"redirect_uris\":[\"http://127.0.0.1/cb\"]}";
        final Function<String, Integer> register = origin -> {
            final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
            request.setContentType("application/json");
            if (origin != null) {
                request.addHeader("Origin", origin);
            }
            return send(request).getStatus();
        };
        // more refusals than the limit allows: they must not count against it
        for (int i = 0; i < 11; i++) {
            assertEquals(403, register.apply("https://evil.example"));
        }
        assertEquals(403, register.apply("null"));
        assertEquals(201, register.apply(null));
        manager.allowedOrigins = Set.of("http://localhost:6274");
        assertEquals(201, register.apply("http://localhost:6274"));
        assertEquals(403, register.apply("https://evil.example"));
    }

    @Test
    public void testTokenRefusesAQueryStringAndRepeatedParameters() {
        final MockletHttpServletRequestImpl query = formRequest("/mcp-oauth/token", Map.of("grant_type", "refresh_token"));
        query.setQueryString("refresh_token=secret");
        final MockletHttpServletResponseImpl response = send(query);
        assertEquals(400, response.getStatus());
        assertEquals("invalid_request", Json.parseObject(McpHttpTestSupport.bodyOf(response)).get("error"));
        final MockletHttpServletRequestImpl repeated = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/token");
        repeated.setContentType("application/x-www-form-urlencoded");
        repeated.addParameter("client_id", new String[] { "a", "b" });
        assertEquals(400, send(repeated).getStatus());
        assertEquals(405, send(McpHttpTestSupport.newRequest("GET", "/mcp-oauth/token")).getStatus());
    }

    @Test
    public void testAnUnknownClientGetsAPageAndNoRedirect() {
        final MockletHttpServletResponseImpl response =
                send(authorizeRequest(Map.of("client_id", "nope", "redirect_uri", "http://evil.example/cb")));
        assertEquals(400, response.getStatus());
        assertNull(response.getHeader("Location"));
        assertEquals("DENY", response.getHeader("X-Frame-Options"));
    }

    @Test
    public void testLoginThenConsentThenCode() {
        final String clientId = register();
        MockletHttpServletRequestImpl request = authorizeRequest(Map.of("client_id", clientId));
        MockletHttpServletResponseImpl response = send(request);
        keepSession(request);
        assertEquals(302, response.getStatus());
        assertEquals(ISSUER + "/sso/", response.getHeader("Location"));
        assertEquals(1, manager.savedRedirects);
        assertEquals(0, store.count(Map.of("type", "consent")));

        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        now += McpOAuthApiManager.LOGIN_WINDOW_MILLIS;
        request = authorizeRequest(Map.of("client_id", clientId));
        response = send(request);
        assertEquals(200, response.getStatus());
        final String html = McpHttpTestSupport.bodyOf(response);
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("<dd>http://127.0.0.1:5000/cb</dd>"), html);
        assertTrue(html.contains("action=\"" + ISSUER + "/mcp-oauth/consent\""));
        final String policy = response.getHeader("Content-Security-Policy");
        assertTrue(policy.contains("frame-ancestors 'none'"), policy);
        assertTrue(policy.endsWith("form-action 'self' https://fess.example.com http://127.0.0.1:5000"), policy);
        assertEquals("no-store", response.getHeader("Cache-Control"));

        final Map<String, String> form = Map.of("consent_id", hidden(html, "consent_id"), "decision", "allow");
        // The consent has to come from the same session and from Fess itself.
        final MockletHttpServletRequestImpl crossSite = formRequest("/mcp-oauth/consent", form);
        crossSite.addHeader("Origin", "https://evil.example");
        assertEquals(403, send(crossSite).getStatus());
        final MockletHttpServletRequestImpl otherSession = formRequest("/mcp-oauth/consent", form);
        otherSession.getSession();
        final MockletHttpServletRequestImpl consent = formRequest("/mcp-oauth/consent", form);
        consent.addHeader("Origin", "https://fess.example.com");
        // the mock gives every request its own session, so put the consent under this one
        store.docs.values()
                .stream()
                .filter(d -> "consent".equals(d.get("type")))
                .forEach(d -> d.put("session_hash",
                        org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthTokens.hash(consent.getSession().getId())));
        response = send(consent);
        assertEquals(303, response.getStatus(), McpHttpTestSupport.bodyOf(response));
        assertTrue(response.getHeader("Location").startsWith("http://127.0.0.1:5000/cb?code=fmcp_ac_"));
    }

    @Test
    public void testConsentForAWebClientNamesTheServiceThatReceivesTheDocuments() {
        final String redirectUri = "https://claude.ai/api/mcp/auth_callback";
        manager.allowedRedirectUris = Set.of(redirectUri);
        manager.body = "{\"redirect_uris\":[\"" + redirectUri + "\"],\"client_name\":\"Claude\"}";
        final MockletHttpServletRequestImpl registration = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        registration.setContentType("application/json");
        final MockletHttpServletResponseImpl registered = send(registration);
        assertEquals(201, registered.getStatus());
        final String clientId = (String) Json.parseObject(McpHttpTestSupport.bodyOf(registered)).get("client_id");

        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        final Map<String, String> params = Map.of("client_id", clientId, "redirect_uri", redirectUri);
        MockletHttpServletResponseImpl response = send(authorizeRequest(params));
        assertEquals(200, response.getStatus());
        final String html = McpHttpTestSupport.bodyOf(response);
        assertTrue(Pattern.compile("<strong>[^<]* claude\\.ai[, ][^<]*</strong>").matcher(html).find(), html);
        assertTrue(Pattern.compile("<h1>[^<]*claude\\.ai [^<]*</h1>").matcher(html).find(), html);
        assertTrue(html.contains("href=\"" + ISSUER + "/mcp-oauth/grants\""), html);
        assertStyleAllowed(response);
        final String policy = response.getHeader("Content-Security-Policy");
        assertTrue(policy.endsWith("form-action 'self' https://fess.example.com https://claude.ai"), policy);

        // Taking the URI off the list closes it to a client that is already registered, without a redirect to it.
        manager.allowedRedirectUris = Set.of();
        response = send(authorizeRequest(params));
        assertEquals(400, response.getStatus());
        assertNull(response.getHeader("Location"));
        assertStyleAllowed(response);

        final String loopback = register();
        response = send(authorizeRequest(Map.of("client_id", loopback)));
        assertEquals(200, response.getStatus());
        assertFalse(McpHttpTestSupport.bodyOf(response).contains("<strong>"));
    }

    /** The policy blocks an inline style unless it names the hash of exactly that style. */
    private static void assertStyleAllowed(final MockletHttpServletResponseImpl response) {
        final String html = McpHttpTestSupport.bodyOf(response);
        final String style = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        final String policy = response.getHeader("Content-Security-Policy");
        assertTrue(policy.contains("style-src 'sha256-" + sha256(style) + "'"), policy);
    }

    private static String sha256(final String value) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void testAnAbandonedRequestDoesNotAskForConsentLater() {
        final String clientId = register();
        MockletHttpServletRequestImpl request = authorizeRequest(Map.of("client_id", clientId));
        send(request);
        keepSession(request);
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        now += McpOAuthApiManager.LOGIN_WINDOW_MILLIS + 1;
        final MockletHttpServletResponseImpl response = send(authorizeRequest(Map.of("client_id", clientId)));
        assertEquals(400, response.getStatus());
        assertEquals(0, store.count(Map.of("type", "consent")));
    }

    @Test
    public void testNoConsentBeforeThePasswordChangeOrThePermissions() {
        final String clientId = register();
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        manager.loginUser.setPasswordChangeRequired(true);
        assertEquals(403, send(authorizeRequest(Map.of("client_id", clientId))).getStatus());
        for (final FessUser.PermissionState state : List.of(FessUser.PermissionState.PENDING, FessUser.PermissionState.FAILED)) {
            manager.loginUser = user(state);
            assertEquals(200, send(authorizeRequest(Map.of("client_id", clientId))).getStatus());
        }
        assertEquals(0, store.count(Map.of("type", "consent")));
    }

    @Test
    public void testAValidationErrorIsRedirectedWithTheIssuer() {
        final String clientId = register();
        final MockletHttpServletResponseImpl response = send(authorizeRequest(Map.of("client_id", clientId, "response_type", "token")));
        assertEquals(303, response.getStatus());
        final String location = response.getHeader("Location");
        assertTrue(location.startsWith("http://127.0.0.1:5000/cb?error=unsupported_response_type"), location);
        assertTrue(location.contains("iss=https%3A%2F%2Ffess.example.com%2Ffess"), location);
    }

    @Test
    public void testRevokingAGrantNeedsTheSessionToken() {
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        final MockletHttpServletResponseImpl page = send(McpHttpTestSupport.newRequest("GET", "/mcp-oauth/grants"));
        assertEquals(200, page.getStatus());
        final MockletHttpServletRequestImpl forged = formRequest("/mcp-oauth/grants", Map.of("grant_id", "x", "csrf_token", "forged"));
        forged.getSession().setAttribute("mcp.oauth.csrf", "expected");
        assertEquals(403, send(forged).getStatus());
        final MockletHttpServletRequestImpl genuine = formRequest("/mcp-oauth/grants", Map.of("grant_id", "x", "csrf_token", "expected"));
        genuine.getSession().setAttribute("mcp.oauth.csrf", "expected");
        final MockletHttpServletResponseImpl response = send(genuine);
        assertEquals(303, response.getStatus());
        assertEquals(ISSUER + "/mcp-oauth/grants", response.getHeader("Location"));
        manager.loginUser = null;
        assertEquals(302, send(McpHttpTestSupport.newRequest("GET", "/mcp-oauth/grants")).getStatus());
    }

    @Test
    public void testABackendFailureIsA503() {
        store.failure = new IllegalStateException("down");
        final MockletHttpServletRequestImpl request =
                formRequest("/mcp-oauth/token", Map.of("grant_type", "refresh_token", "client_id", "a", "refresh_token", "b"));
        final AtomicReference<MockletHttpServletResponseImpl> response = new AtomicReference<>();
        final List<LogEvent> events = LogCapture.capture(McpOAuthApiManager.class, () -> response.set(send(request)));
        assertEquals(503, response.get().getStatus());
        assertNotNull(Json.parseObject(McpHttpTestSupport.bodyOf(response.get())).get("error"));
        // not an outage, so the stack trace stays at WARN
        assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.WARN && e.getThrown() == store.failure), events.toString());
    }

    @Test
    public void testAnUnavailableSearchEngineIsOneWarnLineWithTheStackTraceAtDebug() {
        final CurlException failure =
                new CurlException("Failed to access to http://search01:9200/_doc/x", new UnknownHostException("search01"));
        store.failure = failure;
        manager.body = "{\"redirect_uris\":[\"http://127.0.0.1/cb\"]}";
        final MockletHttpServletRequestImpl registration = McpHttpTestSupport.newRequest("POST", "/mcp-oauth/register");
        registration.setContentType("application/json");
        final Map<String, MockletHttpServletRequestImpl> requests = Map.of("register", registration, "token",
                formRequest("/mcp-oauth/token", Map.of("grant_type", "refresh_token", "client_id", "a", "refresh_token", "b")), "revoke",
                formRequest("/mcp-oauth/revoke", Map.of("client_id", "a", "token", "b")), "authorize",
                authorizeRequest(Map.of("client_id", "a")));

        requests.forEach((path, request) -> {
            final AtomicReference<MockletHttpServletResponseImpl> response = new AtomicReference<>();
            final List<LogEvent> events = LogCapture.capture(McpOAuthApiManager.class, () -> response.set(send(request)));

            assertEquals(503, response.get().getStatus(), path);
            assertEquals(Map.of("error", "temporarily_unavailable", "error_description", "The request could not be processed."),
                    Json.parseObject(McpHttpTestSupport.bodyOf(response.get())), path);
            final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
            assertEquals(1, warnings.size(), events.toString());
            assertEquals("[MCP] OAuth request failed. path=" + path + ": java.net.UnknownHostException: search01",
                    warnings.get(0).getMessage().getFormattedMessage());
            assertNull(warnings.get(0).getThrown(), "no stack trace at WARN");
            assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.DEBUG && e.getThrown() == failure), events.toString());
        });
    }

    @Test
    public void testAddressesOfOneIpv6NetworkShareARateLimit() throws Exception {
        for (int i = 1; i <= 10; i++) {
            manager.clientIp = "2001:db8:1:2::" + i;
            assertEquals(201, registerStatus());
        }
        manager.clientIp = "2001:db8:1:2:ffff::9";
        assertEquals(429, registerStatus());
        manager.clientIp = "2001:db8:1:3::1";
        assertEquals(201, registerStatus());
    }

    @Test
    public void testAuthorizationRequestsOfOneUserAreRateLimited() {
        final String clientId = register();
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        for (int i = 0; i < 30; i++) {
            assertEquals(200, send(authorizeRequest(Map.of("client_id", clientId))).getStatus());
        }
        assertEquals(429, send(authorizeRequest(Map.of("client_id", clientId))).getStatus());
    }

    @Test
    public void testAHeldSessionReachesThePagesThatExplainThePasswordChange() {
        assertTrue(manager.isPasswordChangeRequirementHandled());
    }

    @Test
    public void testAHeldSessionCanNeitherSeeNorRevokeGrants() {
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        manager.loginUser.setPasswordChangeRequired(true);
        assertEquals(403, send(McpHttpTestSupport.newRequest("GET", "/mcp-oauth/grants")).getStatus());
        final MockletHttpServletRequestImpl revoke = formRequest("/mcp-oauth/grants", Map.of("grant_id", "x", "csrf_token", "expected"));
        revoke.getSession().setAttribute("mcp.oauth.csrf", "expected");
        assertEquals(403, send(revoke).getStatus());
    }

    @Test
    public void testAHeldSessionCanNotGiveConsent() {
        manager.loginUser = user(FessUser.PermissionState.RESOLVED);
        manager.loginUser.setPasswordChangeRequired(true);
        final MockletHttpServletRequestImpl consent = formRequest("/mcp-oauth/consent", Map.of("consent_id", "x", "decision", "allow"));
        consent.addHeader("Origin", "https://fess.example.com");
        consent.getSession();
        final MockletHttpServletResponseImpl response = send(consent);
        assertEquals(403, response.getStatus());
        assertTrue(McpHttpTestSupport.bodyOf(response).contains(ISSUER + "/login/"));
    }

}
