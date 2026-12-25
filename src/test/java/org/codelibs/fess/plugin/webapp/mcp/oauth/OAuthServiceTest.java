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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class OAuthServiceTest {

    private static final String ISSUER = "https://fess.example.com";

    private static final String REDIRECT = "http://127.0.0.1:5000/cb";

    private static final String VERIFIER = "v".repeat(43);

    private final InMemoryOAuthStore store = new InMemoryOAuthStore();

    private final OAuthServerConfig config = new OAuthServerConfig(ISSUER, 3600, 604800, 28800, Set.of());

    private OAuthUser.LocalUser stored = new OAuthUser.LocalUser("doc1", 0L, List.of("r1"), List.of("g1"));

    private long now = 1_000_000_000_000L;

    private long checkInterval = 0L;

    private final OAuthService service = new OAuthService(store, name -> Optional.ofNullable(stored), () -> checkInterval, () -> now);

    private final OAuthUser local = new OAuthUser(OAuthUser.TYPE_LOCAL, "alice", List.of("1alice", "Rr1"), stored);

    private final OAuthUser external = new OAuthUser("LdapUser", "bob", List.of("1bob", "Ddeny"), null);

    private static String challenge() {
        try {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String register() {
        return (String) service.register(Map.of("redirect_uris", List.of("http://127.0.0.1/cb"), "client_name", "test"), config)
                .get("client_id");
    }

    private Map<String, String> authorizeParams(final String clientId) {
        final Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", clientId);
        params.put("redirect_uri", REDIRECT);
        params.put("response_type", "code");
        params.put("code_challenge", challenge());
        params.put("code_challenge_method", "S256");
        params.put("resource", ISSUER + "/mcp");
        params.put("state", "s 1&x");
        return params;
    }

    private String consent(final String clientId, final OAuthUser user, final String session) {
        final OAuthService.Client client = service.requireClient(authorizeParams(clientId), config);
        return service.createConsent(service.parseAuthorization(client, authorizeParams(clientId), config), user, session);
    }

    private static Map<String, String> query(final String url) {
        final Map<String, String> params = new LinkedHashMap<>();
        for (final String pair : URI.create(url).getRawQuery().split("&")) {
            final String[] kv = pair.split("=", 2);
            params.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return params;
    }

    private String code(final String clientId, final OAuthUser user) {
        return query(service.decide(consent(clientId, user, "sid"), true, user, "sid", config)).get("code");
    }

    private Map<String, String> codeForm(final String clientId, final String code) {
        return new LinkedHashMap<>(Map.of("grant_type", "authorization_code", "client_id", clientId, "code", code, "redirect_uri", REDIRECT,
                "code_verifier", VERIFIER, "resource", ISSUER + "/mcp"));
    }

    private static Map<String, String> refreshForm(final String clientId, final Object token) {
        return Map.of("grant_type", "refresh_token", "client_id", clientId, "refresh_token", (String) token);
    }

    private static String errorOf(final Runnable runnable) {
        return assertThrows(OAuthException.class, runnable::run).getError();
    }

    private Map<String, Object> tokens(final String clientId, final OAuthUser user) {
        return service.token(codeForm(clientId, code(clientId, user)), config);
    }

    private void assertUnusable(final Object accessToken) {
        assertEquals("invalid_token", errorOf(() -> service.authenticate((String) accessToken, config)));
    }

    // ----- registration

    @Test
    public void testRegistrationRefusesAnythingButAPublicLoopbackClient() {
        for (final Map<String, Object> metadata : List.<Map<String, Object>> of(Map.of(), Map.of("redirect_uris", List.of()),
                Map.of("redirect_uris", List.of("https://evil.example/cb")),
                Map.of("redirect_uris", List.of("http://127.0.0.1/cb", "https://evil.example/cb")),
                Map.of("redirect_uris", List.of("http://127.0.0.1/1", "http://127.0.0.1/2", "http://127.0.0.1/3", "http://127.0.0.1/4",
                        "http://127.0.0.1/5", "http://127.0.0.1/6")))) {
            assertEquals("invalid_redirect_uri", errorOf(() -> service.register(metadata, config)), metadata.toString());
        }
        final List<String> uris = List.of("http://127.0.0.1/cb");
        for (final Map<String, Object> extra : List.<Map<String, Object>> of(Map.of("token_endpoint_auth_method", "client_secret_post"),
                Map.of("grant_types", List.of("client_credentials")), Map.of("response_types", List.of("token")),
                Map.of("jwks_uri", "https://evil.example/jwks"), Map.of("software_statement", "x"), Map.of("client_name", 1))) {
            final Map<String, Object> metadata = new LinkedHashMap<>(extra);
            metadata.put("redirect_uris", uris);
            assertEquals("invalid_client_metadata", errorOf(() -> service.register(metadata, config)), extra.toString());
        }
        assertTrue(store.docs.isEmpty());
    }

    @Test
    public void testAWebClientRegistersOnlyWithListedUris() {
        final String listed = "https://claude.ai/api/mcp/auth_callback";
        final OAuthServerConfig web = new OAuthServerConfig(ISSUER, 3600, 604800, 28800, Set.of(listed));
        assertEquals("invalid_redirect_uri",
                errorOf(() -> service.register(Map.of("redirect_uris", List.of(listed, "https://evil.example/cb")), web)));
        final Object clientId = service.register(Map.of("redirect_uris", List.of(listed, "http://127.0.0.1/cb")), web).get("client_id");

        final Map<String, String> params = authorizeParams((String) clientId);
        assertEquals(clientId, service.requireClient(params, web).clientId());
        params.put("redirect_uri", listed);
        assertEquals(clientId, service.requireClient(params, web).clientId());
        final OAuthService.AuthorizationRequest request = service.parseAuthorization(service.requireClient(params, web), params, web);
        final Map<String, String> answer = query(service.decide(service.createConsent(request, local, "sid"), true, local, "sid", web));
        assertEquals("s 1&x", answer.get("state"));
        assertEquals(ISSUER, answer.get("iss"));
        final Map<String, String> form = codeForm((String) clientId, answer.get("code"));
        form.put("redirect_uri", listed);
        assertTrue(service.token(form, web).containsKey("access_token"));

        // No longer listed: neither a new request nor a consent page that is still open.
        assertEquals("invalid_request", errorOf(() -> service.requireClient(params, config)));
        for (final boolean allow : new boolean[] { true, false }) {
            final String open = service.createConsent(request, local, "sid");
            assertEquals("invalid_request", errorOf(() -> service.decide(open, allow, local, "sid", config)));
        }
        assertEquals(0, store.count(Map.of("type", "consent")));
    }

    @Test
    public void testClientNameCannotDisguiseItself() {
        assertEquals("abcd", OAuthService.sanitizeName("a‮b\nc d"));
        assertEquals(100, OAuthService.sanitizeName("x".repeat(500)).length());
    }

    @Test
    public void testAFullSetOfPendingRegistrationsDropsTheOldestInsteadOfRefusing() {
        final String oldest = register();
        now++;
        final String second = register();
        now++;
        for (int i = 2; i < OAuthService.MAX_UNAUTHORIZED_CLIENTS; i++) {
            register();
        }
        final String latest = register();
        assertTrue(service.findClient(oldest).isEmpty());
        assertTrue(service.findClient(second).isPresent());
        assertTrue(service.findClient(latest).isPresent());
    }

    @Test
    public void testAClientIsKeptFromEvictionOnlyOnceItHasTokens() {
        final String consented = register();
        final OAuthService.Client client = service.requireClient(authorizeParams(consented), config);
        service.decide(service.createConsent(service.parseAuthorization(client, authorizeParams(consented), config), local, "sid"), true,
                local, "sid", config);
        assertEquals(1, store.count(Map.of("type", "client", "authorized", false)));
        final String exchanged = register();
        tokens(exchanged, local);
        assertEquals(1, store.count(Map.of("type", "client", "authorized", true)));
    }

    @Test
    public void testAnOverlongClientIdIsNotLookedUp() {
        store.failure = new IllegalStateException("not to be called");
        assertTrue(service.findClient("x".repeat(101)).isEmpty());
    }

    @Test
    public void testAUserKeepsOnlyTheNewestGrants() {
        final String clientId = register();
        final Object first = tokens(clientId, local).get("access_token");
        Object last = null;
        for (int i = 0; i < OAuthService.MAX_GRANTS_PER_USER; i++) {
            now++;
            last = tokens(clientId, local).get("access_token");
        }
        assertUnusable(first);
        service.authenticate((String) last, config);
        assertEquals(OAuthService.MAX_GRANTS_PER_USER, store.count(Map.of("type", "grant")));
    }

    @Test
    public void testGrantsAreListedNewestFirst() {
        final String clientId = register();
        tokens(clientId, local);
        now += 1000;
        tokens(clientId, local);
        final List<OAuthService.Grant> grants = service.listGrants(local, false);
        assertTrue(grants.get(0).createdAt() > grants.get(1).createdAt());
    }

    @Test
    public void testGrantAndRevocationAreAudited() {
        final List<String> records = new ArrayList<>();
        final OAuthService audited = new OAuthService(store, name -> Optional.ofNullable(stored), () -> 0L, () -> now, (action,
                params) -> records.add(action + " " + params.get("user") + " " + params.get("client_id") + " " + params.get("reason")));
        final String clientId = register();
        final OAuthService.Client client = audited.requireClient(authorizeParams(clientId), config);
        final String code = query(
                audited.decide(audited.createConsent(audited.parseAuthorization(client, authorizeParams(clientId), config), local, "sid"),
                        true, local, "sid", config)).get("code");
        audited.token(codeForm(clientId, code), config);
        assertEquals("invalid_grant", errorOf(() -> audited.token(codeForm(clientId, code), config)));
        assertEquals(List.of("mcp_oauth_grant " + local.id() + " " + clientId + " null",
                "mcp_oauth_revoke " + local.id() + " " + clientId + " authorization code was presented again"), records);
    }

    @Test
    public void testBlankAndRepeatedNamesDoNotCountAsAChange() {
        assertEquals(new OAuthUser.LocalUser("d", 1, List.of("a", "b"), List.of()),
                new OAuthUser.LocalUser("d", 1, List.of("b", "", "a", "a"), List.of(" ")));
    }

    // ----- authorization

    @Test
    public void testUnknownClientOrRedirectUriIsNotRedirected() {
        final String clientId = register();
        assertEquals("invalid_client", errorOf(() -> service.requireClient(authorizeParams("nope"), config)));
        final Map<String, String> params = authorizeParams(clientId);
        params.put("redirect_uri", "http://127.0.0.1:5000/other");
        assertEquals("invalid_request", errorOf(() -> service.requireClient(params, config)));
    }

    @Test
    public void testAuthorizationParametersAreRequired() {
        final OAuthService.Client client = service.requireClient(authorizeParams(register()), config);
        for (final Map.Entry<String, String> bad : List.of(Map.entry("response_type", "token"), Map.entry("code_challenge_method", "plain"),
                Map.entry("code_challenge", "short"), Map.entry("resource", "https://evil.example/mcp"),
                Map.entry("state", "x".repeat(513)))) {
            final Map<String, String> params = authorizeParams(client.clientId());
            params.put(bad.getKey(), bad.getValue());
            assertThrows(OAuthException.class, () -> service.parseAuthorization(client, params, config), bad.getKey());
        }
        final Map<String, String> noResource = authorizeParams(client.clientId());
        noResource.remove("resource");
        assertThrows(OAuthException.class, () -> service.parseAuthorization(client, noResource, config));
    }

    @Test
    public void testConsentIsBoundToTheSessionAndTheUserAndUsedOnce() {
        final String clientId = register();
        final String consentId = consent(clientId, local, "sid");
        assertEquals("invalid_request", errorOf(() -> service.decide(consentId, true, local, "other", config)));
        assertEquals("invalid_request", errorOf(() -> service.decide(consentId, true, external, "sid", config)));
        assertEquals("invalid_request", errorOf(() -> service.decide("fmcp_cs_forged", true, local, "sid", config)));
        final Map<String, String> response = query(service.decide(consentId, true, local, "sid", config));
        assertEquals("s 1&x", response.get("state"));
        assertEquals(ISSUER, response.get("iss"));
        assertEquals("invalid_request", errorOf(() -> service.decide(consentId, true, local, "sid", config)));
    }

    @Test
    public void testConsentExpiresAndDenyGrantsNothing() {
        final String clientId = register();
        final String consentId = consent(clientId, local, "sid");
        now += OAuthService.CONSENT_TTL_MILLIS;
        assertEquals("invalid_request", errorOf(() -> service.decide(consentId, true, local, "sid", config)));
        final Map<String, String> denied = query(service.decide(consent(clientId, local, "sid"), false, local, "sid", config));
        assertEquals("access_denied", denied.get("error"));
        assertFalse(denied.containsKey("code"));
        assertEquals(0, store.count(Map.of("type", "grant")));
    }

    @Test
    public void testPendingConsentsOfASessionAreLimited() {
        final String clientId = register();
        for (int i = 0; i < 20; i++) {
            now++;
            consent(clientId, local, "sid");
        }
        assertEquals(OAuthService.MAX_CONSENTS_PER_SESSION, store.count(Map.of("type", "consent")));
    }

    // ----- tokens

    @Test
    public void testCodeGivesATokenWithThePermissionsOfTheUser() {
        final String clientId = register();
        final Map<String, Object> tokens = tokens(clientId, external);
        final OAuthService.Grant grant = service.authenticate((String) tokens.get("access_token"), config);
        assertEquals(List.of("1bob", "Ddeny"), grant.permissions());
        assertEquals("bob", grant.userId());
        assertEquals(3600L, ((Number) tokens.get("expires_in")).longValue());
        assertEquals("fess:search", tokens.get("scope"));
        // Nothing usable is stored in the clear.
        final String stored = store.docs.toString();
        assertFalse(stored.contains((String) tokens.get("access_token")));
        assertFalse(stored.contains((String) tokens.get("refresh_token")));
    }

    @Test
    public void testCodeNeedsItsVerifierClientRedirectAndResource() {
        final String clientId = register();
        final String other = register();
        for (final Map.Entry<String, String> bad : List.of(Map.entry("code_verifier", "w".repeat(43)), Map.entry("client_id", other),
                Map.entry("redirect_uri", "http://127.0.0.1:5001/cb"), Map.entry("resource", "https://evil.example/mcp"),
                Map.entry("code", "fmcp_ac_forged"))) {
            final Map<String, String> form = codeForm(clientId, code(clientId, local));
            form.put(bad.getKey(), bad.getValue());
            assertThrows(OAuthException.class, () -> service.token(form, config), bad.getKey());
        }
        final Map<String, String> late = codeForm(clientId, code(clientId, local));
        now += OAuthService.CODE_TTL_MILLIS;
        assertEquals("invalid_grant", errorOf(() -> service.token(late, config)));
    }

    @Test
    public void testReusingACodeRevokesTheGrant() {
        final String clientId = register();
        final Map<String, String> form = codeForm(clientId, code(clientId, local));
        final Map<String, Object> tokens = service.token(form, config);
        assertEquals("invalid_grant", errorOf(() -> service.token(form, config)));
        assertUnusable(tokens.get("access_token"));
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, tokens.get("refresh_token")), config)));
    }

    @Test
    public void testRefreshRotatesAndReuseRevokesEvenAfterCleanup() {
        final String clientId = register();
        final Map<String, Object> first = tokens(clientId, local);
        final Map<String, Object> second = service.token(refreshForm(clientId, first.get("refresh_token")), config);
        assertNotEquals(first.get("refresh_token"), second.get("refresh_token"));
        now += 7200_000L;
        service.cleanup();
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, first.get("refresh_token")), config)));
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, second.get("refresh_token")), config)));
    }

    @Test
    public void testRefreshNeverOutlivesTheGrant() {
        final String clientId = register();
        Map<String, Object> tokens = tokens(clientId, external);
        now += 28000_000L;
        tokens = service.token(refreshForm(clientId, tokens.get("refresh_token")), config);
        assertEquals(800L, ((Number) tokens.get("expires_in")).longValue());
        now += 800_000L;
        assertUnusable(tokens.get("access_token"));
        final Object refresh = tokens.get("refresh_token");
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, refresh), config)));
    }

    @Test
    public void testRefreshOfAnotherClientIsRefused() {
        final String clientId = register();
        final String other = register();
        final Map<String, Object> tokens = tokens(clientId, local);
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(other, tokens.get("refresh_token")), config)));
        service.token(refreshForm(clientId, tokens.get("refresh_token")), config);
    }

    @Test
    public void testExpiredWrongKindAndOtherResourceTokensAreRefused() {
        final String clientId = register();
        final Map<String, Object> tokens = tokens(clientId, local);
        assertUnusable(tokens.get("refresh_token"));
        assertUnusable("fmcp_at_forged");
        assertUnusable(null);
        final OAuthServerConfig moved = new OAuthServerConfig("https://other.example.com", 3600, 604800, 28800, Set.of());
        assertEquals("invalid_token", errorOf(() -> service.authenticate((String) tokens.get("access_token"), moved)));
        now += 3600_000L;
        assertUnusable(tokens.get("access_token"));
    }

    @Test
    public void testAChangedLocalUserLosesTheGrant() {
        final String clientId = register();
        for (final OAuthUser.LocalUser changed : new OAuthUser.LocalUser[] { null,
                new OAuthUser.LocalUser("doc2", 0L, List.of("r1"), List.of("g1")),
                new OAuthUser.LocalUser("doc1", 5L, List.of("r1"), List.of("g1")),
                new OAuthUser.LocalUser("doc1", 0L, List.of(), List.of("g1")),
                new OAuthUser.LocalUser("doc1", 0L, List.of("r1"), List.of("g1", "g2")) }) {
            stored = local.local();
            final Map<String, Object> tokens = tokens(clientId, local);
            stored = changed;
            assertUnusable(tokens.get("access_token"));
            stored = local.local();
            assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, tokens.get("refresh_token")), config)));
        }
    }

    @Test
    public void testTheCheckIsCachedForTheIntervalButNotOnRefresh() {
        checkInterval = 60_000L;
        final String clientId = register();
        final Map<String, Object> tokens = tokens(clientId, local);
        service.authenticate((String) tokens.get("access_token"), config);
        stored = null;
        service.authenticate((String) tokens.get("access_token"), config);
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(clientId, tokens.get("refresh_token")), config)));
        assertUnusable(tokens.get("access_token"));
    }

    @Test
    public void testRevocationByTheClient() {
        final String clientId = register();
        final String other = register();
        final Map<String, Object> tokens = tokens(clientId, local);
        final String access = (String) tokens.get("access_token");
        service.revoke(Map.of("client_id", other, "token", access));
        service.authenticate(access, config);
        service.revoke(Map.of("client_id", clientId, "token", access));
        assertUnusable(access);
        final Map<String, Object> next = service.token(refreshForm(clientId, tokens.get("refresh_token")), config);
        service.revoke(Map.of("client_id", clientId, "token", (String) next.get("refresh_token")));
        assertUnusable(next.get("access_token"));
        assertEquals("invalid_request", errorOf(() -> service.revoke(Map.of("token", access))));
    }

    @Test
    public void testUsersSeeAndRevokeOnlyTheirOwnGrants() {
        final String clientId = register();
        final Map<String, Object> mine = tokens(clientId, local);
        final Map<String, Object> theirs = tokens(clientId, external);
        final OAuthUser sameNameElsewhere = new OAuthUser("LdapUser", "alice", List.of(), null);
        assertEquals(0, service.listGrants(sameNameElsewhere, false).size());
        assertEquals(1, service.listGrants(local, false).size());
        assertEquals(2, service.listGrants(local, true).size());
        final String grantId = service.listGrants(external, false).get(0).grantId();
        service.revokeGrant(grantId, local, false);
        service.authenticate((String) theirs.get("access_token"), config);
        service.revokeGrant(grantId, local, true);
        assertUnusable(theirs.get("access_token"));
        service.authenticate((String) mine.get("access_token"), config);
    }

    @Test
    public void testCleanupRemovesUnusedClients() {
        final String unused = register();
        final String used = register();
        tokens(used, local);
        now += OAuthService.UNAUTHORIZED_CLIENT_TTL_MILLIS + 1;
        service.cleanup();
        assertFalse(service.findClient(unused).isPresent());
        assertTrue(service.findClient(used).isPresent());
        now += OAuthService.CLIENT_IDLE_TTL_MILLIS;
        service.cleanup();
        assertFalse(service.findClient(used).isPresent());
        assertTrue(store.docs.isEmpty(), store.docs.keySet().toString());
    }

    @Test
    public void testAReplayByAnotherClientStillRevokesTheGrant() {
        final String clientId = register();
        final String other = register();
        final Map<String, Object> first = tokens(clientId, local);
        final Map<String, Object> second = service.token(refreshForm(clientId, first.get("refresh_token")), config);
        assertEquals("invalid_grant", errorOf(() -> service.token(refreshForm(other, first.get("refresh_token")), config)));
        assertUnusable(second.get("access_token"));
    }

    /** Two nodes that both read "not used yet": only the atomic create decides. */
    @Test
    public void testARacingSecondUseIsRefusedByTheAtomicConsume() {
        final InMemoryOAuthStore stale = new InMemoryOAuthStore() {
            @Override
            public Optional<Map<String, Object>> get(final String id) {
                return id.startsWith("used:") ? Optional.empty() : super.get(id);
            }
        };
        final OAuthService racing = new OAuthService(stale, name -> Optional.ofNullable(stored), () -> 0L, () -> now);
        final String clientId = (String) racing.register(Map.of("redirect_uris", List.of("http://127.0.0.1/cb")), config).get("client_id");
        final OAuthService.Client client = racing.requireClient(authorizeParams(clientId), config);
        final String consentId = racing.createConsent(racing.parseAuthorization(client, authorizeParams(clientId), config), local, "sid");
        final String code = query(racing.decide(consentId, true, local, "sid", config)).get("code");
        assertEquals("invalid_request", errorOf(() -> racing.decide(consentId, true, local, "sid", config)));
        final Map<String, Object> tokens = racing.token(codeForm(clientId, code), config);
        assertEquals("invalid_grant", errorOf(() -> racing.token(codeForm(clientId, code), config)));
        assertEquals("invalid_token", errorOf(() -> racing.authenticate((String) tokens.get("access_token"), config)));
    }

    /** An omitted method means "plain" (RFC 7636 4.3), so it has to be refused like an explicit one. */
    @Test
    public void testOnlyAnExplicitS256ChallengeIsAccepted() {
        final String clientId = register();
        final OAuthService.Client client = service.requireClient(authorizeParams(clientId), config);
        final Map<String, String> params = new HashMap<>(authorizeParams(clientId));
        params.remove("code_challenge_method");
        assertEquals("invalid_request", errorOf(() -> service.parseAuthorization(client, params, config)));
        params.put("code_challenge_method", "plain");
        assertEquals("invalid_request", errorOf(() -> service.parseAuthorization(client, params, config)));
    }

}
