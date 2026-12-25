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
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The redirect URIs a dynamically registered client may use: {@code http} on a loopback host, where an
 * authorization code can reach nothing but the computer of the person who approved it, and the {@code https} URIs
 * the administrator lists.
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
     * @param allowed the listed {@code https} URIs, which have to be equal
     * @return true for an {@code http} URI on a loopback host and for a listed URI
     */
    public static boolean isAllowed(final String value, final Set<String> allowed) {
        return value != null && (isLoopback(value) || allowed.contains(value));
    }

    /**
     * Tests whether a redirect URI leads to the computer of the user.
     *
     * @param value the redirect URI
     * @return true for an {@code http} URI on a loopback host
     */
    public static boolean isLoopback(final String value) {
        return parse(value) != null;
    }

    /**
     * Reads the list of {@code https} redirect URIs.
     *
     * @param value the comma-separated URIs, or null
     * @param rejected receives each entry that is not a usable {@code https} URI
     * @return the usable URIs
     */
    public static Set<String> parseAllowed(final String value, final Consumer<String> rejected) {
        final Set<String> allowed = new LinkedHashSet<>();
        for (final String entry : value == null ? new String[0] : value.split(",")) {
            final String uri = entry.trim();
            if (uri.isEmpty()) {
                continue;
            }
            if (isHttps(uri)) {
                allowed.add(uri);
            } else {
                rejected.accept(uri);
            }
        }
        return allowed;
    }

    private static boolean isHttps(final String value) {
        if (!isPrintable(value)) {
            return false;
        }
        try {
            final URI uri = new URI(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawFragment() == null && uri.getRawUserInfo() == null;
        } catch (final URISyntaxException e) {
            return false;
        }
    }

    // A URI is printable ASCII (RFC 3986), but java.net.URI also takes other characters, and one such as U+202E
    // would reverse the address that the consent page shows.
    private static boolean isPrintable(final String value) {
        return value.length() <= MAX_LENGTH && value.chars().allMatch(c -> c > 0x20 && c < 0x7f);
    }

    /**
     * Tests a requested redirect URI against a registered one. Everything has to be equal except the port of a
     * loopback URI, which a native client picks when it starts listening (RFC 8252 section 7.3).
     *
     * @param registered a registered redirect URI
     * @param requested the redirect URI of the request
     * @return true when only the port of a loopback URI differs, if anything
     */
    public static boolean matches(final String registered, final String requested) {
        if (registered.equals(requested)) {
            return true;
        }
        final URI expected = parse(registered);
        final URI actual = parse(requested);
        return expected != null && actual != null && expected.getHost().equals(actual.getHost())
                && Objects.equals(expected.getRawPath(), actual.getRawPath())
                && Objects.equals(expected.getRawQuery(), actual.getRawQuery());
    }

    private static URI parse(final String value) {
        if (value == null || !isPrintable(value)) {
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
