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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;
import java.util.Set;

/**
 * The redirect URIs a dynamically registered client may use: {@code http} on a loopback host only, so an
 * authorization code can reach nothing but the computer of the person who approved it.
 */
public final class RedirectUris {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "[::1]", "localhost");

    private static final int MAX_LENGTH = 512;

    private RedirectUris() {
        // static utility only
    }

    /**
     * Tests whether a URI host names this computer.
     *
     * @param host the host as {@link java.net.URI#getHost()} returns it
     * @return true for {@code 127.0.0.1}, {@code [::1]} and {@code localhost}
     */
    public static boolean isLoopbackHost(final String host) {
        return host != null && LOOPBACK_HOSTS.contains(host);
    }

    /**
     * Tests whether a redirect URI may be registered or requested.
     *
     * @param value the redirect URI
     * @return true for an {@code http} URI on a loopback host
     */
    public static boolean isAllowed(final String value) {
        return parse(value) != null;
    }

    /**
     * Tests a requested redirect URI against a registered one. Everything has to be equal except the port,
     * which a native client picks when it starts listening (RFC 8252 section 7.3).
     *
     * @param registered a registered redirect URI
     * @param requested the redirect URI of the request
     * @return true when only the port differs, if anything
     */
    public static boolean matches(final String registered, final String requested) {
        final URI expected = parse(registered);
        final URI actual = parse(requested);
        return expected != null && actual != null && expected.getHost().equals(actual.getHost())
                && Objects.equals(expected.getRawPath(), actual.getRawPath())
                && Objects.equals(expected.getRawQuery(), actual.getRawQuery());
    }

    private static URI parse(final String value) {
        // A URI is printable ASCII (RFC 3986), but java.net.URI also takes other characters, and one such as U+202E
        // would reverse the address that the consent page shows.
        if (value == null || value.length() > MAX_LENGTH || !value.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            return null;
        }
        try {
            final URI uri = new URI(value);
            final String host = uri.getHost();
            if (!"http".equals(uri.getScheme()) || !isLoopbackHost(host) || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                return null;
            }
            // The authority is the host, optionally followed by a port, and nothing else.
            final String authority = uri.getRawAuthority();
            return authority.equals(host) || uri.getPort() >= 0 && uri.getPort() <= 65535 && authority.equals(host + ":" + uri.getPort())
                    ? uri
                    : null;
        } catch (final URISyntaxException e) {
            return null;
        }
    }
}
