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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Random credentials, their stored form and PKCE S256. */
public final class OAuthTokens {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private OAuthTokens() {
        // static utility only
    }

    /**
     * Returns {@code prefix} followed by 256 random bits in base64url.
     *
     * @param prefix the prefix that marks the kind of credential
     * @return the credential
     */
    public static String random(final String prefix) {
        final byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Returns the hex SHA-256 of a credential, the only form in which one is stored.
     *
     * @param value the value to test
     * @return the hash
     */
    public static String hash(final String value) {
        return HexFormat.of().formatHex(sha256(value));
    }

    /**
     * Tests the shape of an S256 {@code code_challenge}.
     *
     * @param challenge the {@code code_challenge}
     * @return true for 43 base64url characters
     */
    public static boolean isValidChallenge(final String challenge) {
        return challenge != null && CHALLENGE.matcher(challenge).matches();
    }

    /**
     * Tests an RFC 7636 {@code code_verifier} against the S256 challenge it must produce.
     *
     * @param verifier the {@code code_verifier}
     * @param challenge the {@code code_challenge}
     * @return true when they match
     */
    public static boolean verifyPkce(final String verifier, final String challenge) {
        if (verifier == null || challenge == null || !VERIFIER.matcher(verifier).matches()) {
            return false;
        }
        final String actual = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier));
        return MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII), challenge.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] sha256(final String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
