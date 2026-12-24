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
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The settings of the built-in authorization server. Every URL it publishes is built from {@code issuer};
 * nothing is derived from the request.
 *
 * @param issuer the public base URL of Fess, without a trailing slash
 * @param accessTokenTtl seconds an access token lives
 * @param grantTtl seconds a grant of a local user lives
 * @param externalGrantTtl seconds a grant of any other user lives
 * @param allowedRedirectUris the {@code https} redirect URIs that may be registered besides loopback ones
 */
public record OAuthServerConfig(String issuer, long accessTokenTtl, long grantTtl, long externalGrantTtl, Set<String> allowedRedirectUris) {

    /**
     * Returns the issuer without a trailing slash, or empty when it cannot be used: it has to be an
     * {@code https} URL ({@code http} only on a loopback host) without user info, query or fragment.
     *
     * @param value the value to test
     * @return the issuer, or empty
     */
    public static Optional<String> normalizeIssuer(final String value) {
        if (value == null) {
            return Optional.empty();
        }
        String issuer = value.trim();
        while (issuer.endsWith("/")) {
            issuer = issuer.substring(0, issuer.length() - 1);
        }
        try {
            final URI uri = new URI(issuer);
            final String host = uri.getHost();
            final boolean secure = "https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) && RedirectUris.isLoopbackHost(host);
            if (!secure || host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !issuer.chars().allMatch(c -> c > 0x20 && c < 0x7f && c != '"' && c != '\\' && c != ';')) {
                return Optional.empty();
            }
            return Optional.of(issuer);
        } catch (final URISyntaxException e) {
            return Optional.empty();
        }
    }

    /**
     * The protected resource the issued tokens are for.
     *
     * @return the resource URI
     */
    public String resource() {
        return issuer + "/mcp";
    }

    /**
     * The origin of the issuer, as a browser would send it in {@code Origin}.
     *
     * @return the origin
     */
    public String origin() {
        return originOf(issuer);
    }

    /**
     * Returns {@code scheme://host[:port]} in lower case without a default port, or an empty string when
     * {@code value} is not an absolute URL with a host.
     *
     * @param value the value to test
     * @return the origin, or an empty string
     */
    public static String originOf(final String value) {
        try {
            final URI uri = new URI(value);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "";
            }
            final String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            final int port = uri.getPort();
            final boolean defaultPort = port < 0 || port == 443 && "https".equals(scheme) || port == 80 && "http".equals(scheme);
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        } catch (final URISyntaxException e) {
            return "";
        }
    }

    /**
     * Tests a {@code resource} parameter; only the case of the scheme and the host is ignored.
     *
     * @param value the value to test
     * @return true when it names this resource
     */
    public boolean isResource(final String value) {
        if (value == null) {
            return false;
        }
        try {
            final URI expected = new URI(resource());
            final URI actual = new URI(value);
            return actual.getScheme() != null && actual.getScheme().equalsIgnoreCase(expected.getScheme()) && actual.getHost() != null
                    && actual.getHost().equalsIgnoreCase(expected.getHost()) && actual.getPort() == expected.getPort()
                    && actual.getRawUserInfo() == null && actual.getRawQuery() == null && actual.getRawFragment() == null
                    && expected.getRawPath().equals(actual.getRawPath());
        } catch (final URISyntaxException e) {
            return false;
        }
    }
}
