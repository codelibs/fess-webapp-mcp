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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class RedirectUrisTest {

    @Test
    public void testLoopbackUrisAreAllowed() {
        for (final String uri : List.of("http://127.0.0.1/callback", "http://localhost:12345/callback", "http://[::1]:5/cb",
                "http://127.0.0.1:19876/mcp/oauth/callback", "http://127.0.0.1/caf%C3%A9?a=%E2%80%AE")) {
            assertTrue(RedirectUris.isAllowed(uri, Set.of()), uri);
        }
    }

    @Test
    public void testEverythingElseIsRefused() {
        for (final String uri : List.of("https://127.0.0.1/cb", "http://127.0.0.1.evil.example/cb", "http://localhost.evil.example/cb",
                "http://evil.example/cb", "http://127.0.0.1@evil.example/cb", "http://user@127.0.0.1/cb", "http://127.0.0.1/cb#frag",
                "http://127.1/cb", "http://0.0.0.0/cb", "http://LOCALHOST/cb", "http://%31%32%37.0.0.1/cb", "http://127.0.0.1:99999/cb",
                "http://127.0.0.1:/cb", "cursor://callback", "javascript:alert(1)", "//127.0.0.1/cb", "/cb",
                "http://127.0.0.1/cb\r\nSet-Cookie: x=y", "http://127.0.0.1/\u202Emoc.elpmaxe", "http://127.0.0.1/caf\u00e9",
                "http://127.0.0.1/cb?a=\u200B", "http://127.0.0.1/" + "a".repeat(600))) {
            assertFalse(RedirectUris.isAllowed(uri, Set.of()), uri);
        }
        assertFalse(RedirectUris.isAllowed(null, Set.of("https://claude.ai/cb")));
    }

    @Test
    public void testOnlyThePortMayDiffer() {
        assertTrue(RedirectUris.matches("http://localhost:1111/callback", "http://localhost:2222/callback"));
        assertTrue(RedirectUris.matches("http://127.0.0.1/callback", "http://127.0.0.1:2222/callback"));
        assertFalse(RedirectUris.matches("http://localhost:1/callback", "http://127.0.0.1:1/callback"));
        assertFalse(RedirectUris.matches("http://localhost:1/callback", "http://localhost:1/callback/x"));
        assertFalse(RedirectUris.matches("http://localhost:1/callback", "http://localhost:1/callback?a=1"));
        assertFalse(RedirectUris.matches("http://localhost:1/callback", "http://localhost.evil.example:1/callback"));
    }

    @Test
    public void testAListedUriHasToBeEqual() {
        final String uri = "https://claude.ai/api/mcp/auth_callback";
        final Set<String> allowed = Set.of(uri);
        assertTrue(RedirectUris.isAllowed(uri, allowed));
        assertTrue(RedirectUris.isAllowed("http://127.0.0.1:5/cb", allowed));
        assertTrue(RedirectUris.matches(uri, uri));
        for (final String other : List.of(uri + "/", uri + "?a=1", uri + "#f", "https://CLAUDE.ai/api/mcp/auth_callback",
                "https://claude.ai:443/api/mcp/auth_callback", "https://claude.ai:8443/api/mcp/auth_callback",
                "http://claude.ai/api/mcp/auth_callback", "https://x.claude.ai/api/mcp/auth_callback",
                "https://claude.ai.evil.example/api/mcp/auth_callback", "https://claude.ai/api/mcp/../mcp/auth_callback")) {
            assertFalse(RedirectUris.isAllowed(other, allowed), other);
            assertFalse(RedirectUris.matches(uri, other), other);
        }
    }

    @Test
    public void testTheListKeepsOnlyUsableHttpsUris() {
        final List<String> rejected = new ArrayList<>();
        assertEquals(Set.of("https://claude.ai/cb", "https://chatgpt.com/cb?a=1"),
                RedirectUris.parseAllowed(" https://claude.ai/cb , ,https://chatgpt.com/cb?a=1,", rejected::add));
        assertTrue(rejected.isEmpty(), rejected.toString());
        assertEquals(Set.of(), RedirectUris.parseAllowed(null, rejected::add));
        assertEquals(Set.of(), RedirectUris.parseAllowed("", rejected::add));

        final List<String> unusable = List.of("http://claude.ai/cb", "https://", "https://u@claude.ai/cb", "https://claude.ai/cb#f",
                "https://*/cb", "claude.ai", "https://claude.ai/caf\u00e9", "https://claude.ai/" + "a".repeat(600));
        assertEquals(Set.of("https://claude.ai/cb"),
                RedirectUris.parseAllowed(String.join(",", unusable) + ",https://claude.ai/cb", rejected::add));
        assertEquals(unusable, rejected);
    }
}
