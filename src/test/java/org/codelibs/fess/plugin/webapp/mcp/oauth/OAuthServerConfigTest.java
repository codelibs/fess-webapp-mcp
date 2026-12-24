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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class OAuthServerConfigTest {

    @Test
    public void testIssuerNeedsHttpsExceptOnLoopback() {
        assertEquals("https://fess.example.com", OAuthServerConfig.normalizeIssuer(" https://fess.example.com/ ").orElse(null));
        assertEquals("https://example.com:8443/fess", OAuthServerConfig.normalizeIssuer("https://example.com:8443/fess").orElse(null));
        assertEquals("http://localhost:8080", OAuthServerConfig.normalizeIssuer("http://localhost:8080").orElse(null));
        for (final String value : List.of("", "http://fess.example.com", "http://localhost.example.com", "ftp://x", "fess.example.com",
                "https://u@fess.example.com", "https://fess.example.com?a=1", "https://fess.example.com/#f", "https://",
                "https://fess.example.com/\"x", "https://fess.example.com/;a")) {
            assertFalse(OAuthServerConfig.normalizeIssuer(value).isPresent(), value);
        }
        assertFalse(OAuthServerConfig.normalizeIssuer(null).isPresent());
    }

    @Test
    public void testOriginIgnoresPathCaseAndDefaultPort() {
        assertEquals("https://fess.example.com", OAuthServerConfig.originOf("HTTPS://Fess.Example.COM:443/fess"));
        assertEquals("http://localhost:8080", OAuthServerConfig.originOf("http://localhost:8080"));
        assertEquals("", OAuthServerConfig.originOf("null"));
    }

    @Test
    public void testResourceIgnoresOnlySchemeAndHostCase() {
        final OAuthServerConfig config = new OAuthServerConfig("https://fess.example.com/fess", 1, 1, 1, Set.of());
        assertTrue(config.isResource("https://fess.example.com/fess/mcp"));
        assertTrue(config.isResource("HTTPS://FESS.example.com/fess/mcp"));
        for (final String value : List.of("https://fess.example.com/fess/MCP", "https://fess.example.com/fess/mcp/",
                "https://fess.example.com/mcp", "https://evil.example/fess/mcp", "https://fess.example.com:8443/fess/mcp",
                "https://fess.example.com/fess/mcp?a=1", "nonsense")) {
            assertFalse(config.isResource(value), value);
        }
        assertFalse(config.isResource(null));
    }

    @Test
    public void testPkce() {
        // RFC 7636 appendix B.
        final String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        final String challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
        assertTrue(OAuthTokens.verifyPkce(verifier, challenge));
        assertTrue(OAuthTokens.isValidChallenge(challenge));
        assertFalse(OAuthTokens.verifyPkce(verifier + "x", challenge));
        assertFalse(OAuthTokens.verifyPkce("short", challenge));
        assertFalse(OAuthTokens.verifyPkce(null, challenge));
    }
}
