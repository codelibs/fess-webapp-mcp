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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.codelibs.core.misc.Pair;
import org.codelibs.fess.plugin.webapp.mcp.auth.FessOAuthAuthenticator;
import org.codelibs.fess.plugin.webapp.mcp.auth.McpPrincipal;
import org.codelibs.fess.plugin.webapp.mcp.json.Json;
import org.codelibs.fess.plugin.webapp.mcp.oauth.InMemoryOAuthStore;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServer;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServerConfig;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthService;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.dbflute.utflute.mocklet.MockletHttpServletRequestImpl;
import org.dbflute.utflute.mocklet.MockletHttpServletResponseImpl;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletResponse;

/** {@code mcp.auth.mode=fess_oauth} on {@code /mcp} and its two metadata documents. */
public class McpFessOAuthModeTest {

    private static final String ISSUER = "https://fess.example.com";

    private final InMemoryOAuthStore store = new InMemoryOAuthStore();

    private String issuer = ISSUER;

    private final OAuthServer server = new OAuthServer() {
        private final OAuthService service = new OAuthService(store, name -> Optional.empty(), () -> 0L, System::currentTimeMillis);

        @Override
        public OAuthService getService() {
            return service;
        }

        @Override
        public Optional<OAuthServerConfig> getConfig() {
            return Optional.ofNullable(issuer).map(i -> new OAuthServerConfig(i, 3600, 604800, 28800, Set.of()));
        }
    };

    private final FessOAuthAuthenticator authenticator = new FessOAuthAuthenticator(() -> server);

    private McpError authenticate(final String authorization, final MockletHttpServletResponseImpl[] out) {
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        out[0] = McpHttpTestSupport.newResponse(request);
        return assertThrows(McpError.class, () -> authenticator.authenticate(request, out[0]));
    }

    private void putToken(final String token) {
        final long later = System.currentTimeMillis() + 60_000L;
        store.put("token:" + org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthTokens.hash(token),
                Map.of("type", "access", "grant_id", "g", "expires_at", later));
        store.put("grant:g", Map.of("type", "grant", "grant_id", "g", "user_type", "LdapUser", "user_id", "bob", "permissions",
                List.of("1bob"), "scope", "fess:search", "resource", ISSUER + "/mcp", "expires_at", later));
    }

    @Test
    public void testAValidTokenGivesThePrincipalOfTheGrant() {
        putToken("fmcp_at_good");
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer fmcp_at_good");
        final McpPrincipal principal = authenticator.authenticate(request, McpHttpTestSupport.newResponse(request));
        assertEquals("fess_oauth:LdapUser:bob", principal.getSubject());
        assertEquals(java.util.Set.of("1bob"), principal.getPermissions());
        assertTrue(authenticator.ownsRoleResolution());
    }

    @Test
    public void testChallenges() {
        final MockletHttpServletResponseImpl[] response = new MockletHttpServletResponseImpl[1];
        assertEquals(401, authenticate(null, response).getHttpStatus());
        assertEquals("Bearer resource_metadata=\"" + ISSUER + "/.well-known/oauth-protected-resource/mcp\", scope=\"fess:search\"",
                response[0].getHeader("WWW-Authenticate"));
        assertEquals(401, authenticate("Bearer fmcp_at_forged", response).getHttpStatus());
        assertTrue(response[0].getHeader("WWW-Authenticate").endsWith("error=\"invalid_token\""));
    }

    @Test
    public void testItClosesRatherThanOpens() {
        final MockletHttpServletResponseImpl[] response = new MockletHttpServletResponseImpl[1];
        putToken("fmcp_at_good");
        store.failure = new IllegalStateException("down");
        assertEquals(503, authenticate("Bearer fmcp_at_good", response).getHttpStatus());
        store.failure = null;
        issuer = null;
        assertEquals(503, authenticate("Bearer fmcp_at_good", response).getHttpStatus());
    }

    private McpApiManager manager(final String mode) {
        return new McpApiManager() {
            @Override
            protected String getAuthMode() {
                return mode;
            }

            @Override
            protected OAuthServer getOAuthServer() {
                return server;
            }
        };
    }

    @Test
    public void testTheModeSelectsTheAuthenticatorEvenWithoutAnIssuer() {
        assertTrue(manager("fess_oauth").getAuthenticator() instanceof FessOAuthAuthenticator);
        issuer = null;
        assertTrue(manager("fess_oauth").getAuthenticator() instanceof FessOAuthAuthenticator);
    }

    private MockletHttpServletResponseImpl protectedResource() throws Exception {
        final McpMetadataApiManager metadata = new McpMetadataApiManager() {
            @Override
            protected String getAuthMode() {
                return "fess_oauth";
            }

            @Override
            protected Optional<OAuthServerConfig> getServerConfig() {
                return server.getConfig();
            }

            @Override
            protected List<Pair<String, String>> getApiJsonResponseHeaderList() {
                return List.of();
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("GET", "/.well-known/oauth-protected-resource/mcp");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);
        metadata.process(request, response, null);
        return response;
    }

    private MockletHttpServletResponseImpl authorizationServer(final boolean active) throws Exception {
        return authorizationServer(active, "/.well-known/oauth-authorization-server");
    }

    private MockletHttpServletResponseImpl authorizationServer(final boolean active, final String path) throws Exception {
        final McpAuthorizationServerMetadataApiManager metadata = new McpAuthorizationServerMetadataApiManager() {
            @Override
            protected boolean isActive() {
                return active;
            }

            @Override
            protected Optional<OAuthServerConfig> getServerConfig() {
                return server.getConfig();
            }

            @Override
            protected void writeHeaders(final HttpServletResponse response) {
                // needs the container
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("GET", path);
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);
        metadata.process(request, response, null);
        return response;
    }

    @Test
    public void testMetadataIsBuiltFromTheIssuerOnly() throws Exception {
        final Map<String, Object> resource = Json.parseObject(McpHttpTestSupport.bodyOf(protectedResource()));
        assertEquals(ISSUER + "/mcp", resource.get("resource"));
        assertEquals(List.of(ISSUER), resource.get("authorization_servers"));
        assertEquals(List.of("fess:search"), resource.get("scopes_supported"));

        final Map<String, Object> as = Json.parseObject(McpHttpTestSupport.bodyOf(authorizationServer(true)));
        assertEquals(ISSUER, as.get("issuer"));
        assertEquals(ISSUER + "/mcp-oauth/authorize", as.get("authorization_endpoint"));
        assertEquals(ISSUER + "/mcp-oauth/token", as.get("token_endpoint"));
        assertEquals(List.of("S256"), as.get("code_challenge_methods_supported"));
        assertEquals(Boolean.TRUE, as.get("authorization_response_iss_parameter_supported"));
    }

    @Test
    public void testOpenIdConfigurationCarriesTheFieldsOidcDiscoveryRequires() throws Exception {
        final Map<String, Object> openid =
                Json.parseObject(McpHttpTestSupport.bodyOf(authorizationServer(true, "/.well-known/openid-configuration")));
        assertEquals(ISSUER, openid.get("issuer"));
        assertEquals(ISSUER + "/mcp-oauth/jwks", openid.get("jwks_uri"));
        assertEquals(List.of("public"), openid.get("subject_types_supported"));
        assertEquals(List.of("RS256"), openid.get("id_token_signing_alg_values_supported"));
        assertEquals(List.of("S256"), openid.get("code_challenge_methods_supported"));

        // The RFC 8414 document stays as it was.
        final Map<String, Object> as = Json.parseObject(McpHttpTestSupport.bodyOf(authorizationServer(true)));
        assertFalse(as.containsKey("jwks_uri"));
        assertFalse(as.containsKey("id_token_signing_alg_values_supported"));
    }

    @Test
    public void testMetadataWithoutAnIssuerOrInAnotherMode() throws Exception {
        assertEquals(404, authorizationServer(false).getStatus());
        issuer = null;
        assertEquals(503, authorizationServer(true).getStatus());
        assertEquals(503, protectedResource().getStatus());
    }
}
