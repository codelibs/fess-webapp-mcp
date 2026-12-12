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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * The HTML of the consent, error and grant pages: no script, one inline style whose hash the
 * {@code Content-Security-Policy} names, and every value escaped.
 */
public class OAuthPages {

    private static final String STYLE = "body{font-family:sans-serif;max-width:36em;margin:3em auto;padding:0 1em;line-height:1.5}"
            + "dt{font-weight:bold;margin-top:.8em}dd{margin:0;overflow-wrap:anywhere}"
            + "button{font-size:1em;padding:.4em 1.6em;margin-right:1em}table{border-collapse:collapse}"
            + "td,th{border:1px solid #999;padding:.3em .6em;text-align:left}";

    private static final String STYLE_HASH = styleHash();

    private final ResourceBundle messages;

    private final String language;

    /**
     * Creates the pages in the language closest to the locale.
     *
     * @param locale the language of the page
     */
    public OAuthPages(final Locale locale) {
        messages = ResourceBundle.getBundle("mcp_oauth_messages", locale == null ? Locale.ROOT : locale, OAuthPages.class.getClassLoader(),
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        language = "ja".equals(messages.getLocale().getLanguage()) ? "ja" : "en";
    }

    /**
     * Returns the {@code Content-Security-Policy} of a page whose form may end in a redirect to
     * {@code redirectUri}, or of a page without such a redirect when it is null.
     *
     * @param issuer the public base URL of Fess
     * @param redirectUri the redirect URI of the request, or null
     * @return the header value
     */
    public static String contentSecurityPolicy(final String issuer, final String redirectUri) {
        final StringBuilder formAction = new StringBuilder("'self' ").append(OAuthServerConfig.originOf(issuer));
        if (redirectUri != null) {
            final URI uri = URI.create(redirectUri);
            // A CSP host source cannot name an IPv6 address, so [::1] needs the scheme source.
            formAction.append(' ').append(uri.getHost().startsWith("[") ? "http:" : OAuthServerConfig.originOf(redirectUri));
        }
        return "default-src 'none'; style-src 'sha256-" + STYLE_HASH + "'; frame-ancestors 'none'; base-uri 'none'; form-action "
                + formAction;
    }

    /**
     * Renders the consent page.
     *
     * @param action the URL the form posts to
     * @param consentId the id the consent page posted
     * @param userId the logged-in user name
     * @param client the client of the request
     * @param redirectUri the redirect URI of the request, or null
     * @return the HTML
     */
    public String consent(final String action, final String consentId, final String userId, final OAuthService.Client client,
            final String redirectUri) {
        final URI redirect = URI.create(redirectUri);
        final String clientName = client.clientName().isEmpty() ? text("consent.unnamed") : client.clientName();
        final StringBuilder body = new StringBuilder("<dl>");
        entry(body, "consent.signedInAs", userId);
        entry(body, "consent.clientName", clientName);
        entry(body, "consent.clientId", client.clientId().substring(0, Math.min(16, client.clientId().length())));
        entry(body, "consent.registered", time(client.createdAt()));
        entry(body, "consent.redirectHost", redirect.getRawAuthority());
        entry(body, "consent.access", text("consent.accessValue"));
        body.append("</dl><p>")
                .append(escape(text("consent.warning")))
                .append("</p><form method=\"post\" action=\"")
                .append(escape(action))
                .append("\"><input type=\"hidden\" name=\"consent_id\" value=\"")
                .append(escape(consentId))
                .append("\"><button type=\"submit\" name=\"decision\" value=\"allow\">")
                .append(escape(text("consent.allow")))
                .append("</button><button type=\"submit\" name=\"decision\" value=\"deny\">")
                .append(escape(text("consent.deny")))
                .append("</button></form>");
        return page("consent.title", body.toString());
    }

    /**
     * A page that shows a message of the bundle, or the text itself when it is not a key, and a link.
     *
     * @param message a key of the message bundle, or the text to show
     * @param linkUrl the link to offer, or null
     * @param linkMessage the key of the link text
     * @return the HTML
     */
    public String error(final String message, final String linkUrl, final String linkMessage) {
        final StringBuilder body =
                new StringBuilder("<p>").append(escape(messages.containsKey(message) ? text(message) : message)).append("</p>");
        if (linkUrl != null) {
            body.append("<p><a href=\"").append(escape(linkUrl)).append("\">").append(escape(text(linkMessage))).append("</a></p>");
        }
        return page("error.title", body.toString());
    }

    /**
     * Renders the list of grants with their revoke buttons.
     *
     * @param action the URL the form posts to
     * @param csrfToken the token the form posts back
     * @param grants the grants to list
     * @return the HTML
     */
    public String grants(final String action, final String csrfToken, final List<OAuthService.Grant> grants) {
        final StringBuilder body = new StringBuilder("<p>").append(escape(text("grants.note"))).append("</p>");
        if (grants.isEmpty()) {
            body.append("<p>").append(escape(text("grants.empty"))).append("</p>");
        } else {
            body.append("<table><tr>");
            for (final String key : List.of("grants.user", "grants.client", "grants.created", "grants.expires")) {
                body.append("<th>").append(escape(text(key))).append("</th>");
            }
            body.append("<th></th></tr>");
            for (final OAuthService.Grant grant : grants) {
                body.append("<tr><td>")
                        .append(escape(grant.userId() + " (" + grant.userType() + ")"))
                        .append("</td><td>")
                        .append(escape(grant.clientName()))
                        .append("</td><td>")
                        .append(escape(time(grant.createdAt())))
                        .append("</td><td>")
                        .append(escape(time(grant.expiresAt())))
                        .append("</td><td><form method=\"post\" action=\"")
                        .append(escape(action))
                        .append("\"><input type=\"hidden\" name=\"csrf_token\" value=\"")
                        .append(escape(csrfToken))
                        .append("\"><input type=\"hidden\" name=\"grant_id\" value=\"")
                        .append(escape(grant.grantId()))
                        .append("\"><button type=\"submit\">")
                        .append(escape(text("grants.revoke")))
                        .append("</button></form></td></tr>");
            }
            body.append("</table>");
        }
        return page("grants.title", body.toString());
    }

    private String page(final String titleKey, final String body) {
        final String title = escape(text(titleKey));
        return "<!DOCTYPE html><html lang=\"" + language + "\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>" + title + "</title><style>" + STYLE
                + "</style></head><body><h1>" + title + "</h1>" + body + "</body></html>";
    }

    private void entry(final StringBuilder body, final String key, final String value) {
        body.append("<dt>").append(escape(text(key))).append("</dt><dd>").append(escape(value)).append("</dd>");
    }

    private String text(final String key) {
        return messages.getString(key);
    }

    private static String time(final long millis) {
        return DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm z").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(millis));
    }

    static String escape(final String value) {
        if (value == null) {
            return "";
        }
        final StringBuilder buf = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
            case '&' -> buf.append("&amp;");
            case '<' -> buf.append("&lt;");
            case '>' -> buf.append("&gt;");
            case '"' -> buf.append("&quot;");
            case '\'' -> buf.append("&#39;");
            default -> buf.append(c);
            }
        }
        return buf.toString();
    }

    private static String styleHash() {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(STYLE.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
