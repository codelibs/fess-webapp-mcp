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
import java.text.MessageFormat;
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

    /** The colors are those of the Fess login page, in its light and dark themes. */
    private static final String STYLE =
            """
                    :root{color-scheme:light dark;--bg:#f6f7f9;--surface:#fff;--line:#e4e7ec;--line-strong:#cfd4dc;--ink:#101828;--ink-2:#475467;\
                    --brand:#0f4c5c;--accent:#1d4ed8;--accent-ink:#fff;--ok:#067647;--bad:#b42318;--warn:#b54708;--warn-soft:#fff4e0}
                    @media(prefers-color-scheme:dark){:root{--bg:#0d1117;--surface:#151b23;--line:#263241;--line-strong:#364457;--ink:#e8edf4;\
                    --ink-2:#aab5c5;--brand:#e8edf4;--accent:#6c9bff;--accent-ink:#0b1220;--ok:#4ade80;--bad:#ff8a80;--warn:#f5b552;\
                    --warn-soft:#2f2410}}
                    *{box-sizing:border-box}
                    body{margin:0;min-height:100vh;display:grid;place-content:center;justify-items:center;gap:1.25rem;padding:1.5rem 1rem;\
                    background:var(--bg);color:var(--ink);line-height:1.6;\
                    font-family:system-ui,-apple-system,"Segoe UI","Hiragino Sans","Noto Sans CJK JP",Meiryo,sans-serif}
                    .brand{color:var(--brand);font-size:1.6rem;font-weight:700;letter-spacing:.6em;margin-right:-.6em}
                    main{width:min(30rem,calc(100vw - 2rem));padding:1.75rem 1.5rem;background:var(--surface);border:1px solid var(--line);\
                    border-radius:12px}
                    main.wide{width:min(60rem,calc(100vw - 2rem));overflow-x:auto}
                    h1{margin:0 0 1rem;font-size:1.3rem;line-height:1.4;overflow-wrap:anywhere}
                    h2{margin:1.25rem 0 .4rem;font-size:1rem}
                    dl{margin:0;display:grid;grid-template-columns:auto 1fr;gap:.35rem 1rem;font-size:.9rem}
                    dt{color:var(--ink-2)}dd{margin:0;overflow-wrap:anywhere}
                    ul{margin:0;padding:0;list-style:none}li{position:relative;padding:.2rem 0 .2rem 1.6rem}
                    li::before{content:"\\2713";position:absolute;left:.2rem;color:var(--ok);font-weight:700}
                    li.out::before{content:"!";color:var(--warn)}
                    li.no::before{content:"\\2715";color:var(--bad)}
                    .warn{margin:1.25rem 0;padding:.75rem 1rem;background:var(--warn-soft);border-left:4px solid var(--warn);border-radius:8px}
                    .note{margin:1rem 0 0;color:var(--ink-2);font-size:.85rem}
                    details{margin-top:1rem;font-size:.85rem;color:var(--ink-2)}summary{cursor:pointer}details dl{margin-top:.5rem}
                    a{color:var(--accent)}
                    .actions{display:flex;gap:.75rem}.actions button{flex:1}
                    button{font:inherit;font-weight:600;padding:.6rem 1rem;border:1px solid var(--line-strong);border-radius:8px;\
                    background:var(--surface);color:var(--ink);cursor:pointer}
                    button.primary{background:var(--accent);border-color:var(--accent);color:var(--accent-ink)}
                    :focus-visible{outline:3px solid var(--accent);outline-offset:2px}
                    table{border-collapse:collapse;width:100%;font-size:.9rem}td,th{border-bottom:1px solid var(--line);padding:.5rem;text-align:left}
                    """;

    private static final String STYLE_HASH = styleHash();

    /** The {@code Content-Security-Policy} of a page without a form. */
    public static final String MESSAGE_POLICY =
            "default-src 'none'; style-src 'sha256-" + STYLE_HASH + "'; frame-ancestors 'none'; base-uri 'none'";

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
        return MESSAGE_POLICY + "; form-action " + formAction;
    }

    /**
     * Renders the consent page.
     *
     * @param action the URL the form posts to
     * @param grantsUrl the URL of the page that lists and revokes grants
     * @param consentId the id the consent page posted
     * @param userId the logged-in user name
     * @param client the client of the request
     * @param redirectUri the redirect URI of the request, or null
     * @return the HTML
     */
    public String consent(final String action, final String grantsUrl, final String consentId, final String userId,
            final OAuthService.Client client, final String redirectUri) {
        final boolean external = !RedirectUris.isLoopback(redirectUri);
        // The host is what the code is sent to; the name is only what the client says about itself.
        final String host = external ? URI.create(redirectUri).getHost() : null;
        final StringBuilder body = new StringBuilder("<dl>");
        entry(body, "consent.signedInAs", userId);
        entry(body, "consent.clientName", client.clientName().isEmpty() ? text("consent.unnamed") : client.clientName());
        entry(body, "consent.redirectHost", redirectUri);
        body.append("</dl><h2>").append(escape(text("consent.access"))).append("</h2><ul><li>").append(escape(text("consent.accessValue")));
        if (external) {
            body.append("</li><li class=\"out\"><strong>").append(escape(text("consent.external", host))).append("</strong>");
        }
        body.append("</li><li class=\"no\">")
                .append(escape(text("consent.noAccess")))
                .append("</li></ul><p class=\"warn\">")
                .append(escape(text(external ? "consent.warning.external" : "consent.warning")))
                .append("</p><form class=\"actions\" method=\"post\" action=\"")
                .append(escape(action))
                .append("\"><input type=\"hidden\" name=\"consent_id\" value=\"")
                .append(escape(consentId))
                .append("\"><button type=\"submit\" name=\"decision\" value=\"deny\">")
                .append(escape(text("consent.deny")))
                .append("</button><button class=\"primary\" type=\"submit\" name=\"decision\" value=\"allow\">")
                .append(escape(text("consent.allow")))
                .append("</button></form><p class=\"note\">")
                .append(escape(text("consent.revoke")))
                .append(" <a href=\"")
                .append(escape(grantsUrl))
                .append("\" target=\"_blank\" rel=\"noopener\">")
                .append(escape(text("grants.title")))
                .append("</a></p><details><summary>")
                .append(escape(text("consent.details")))
                .append("</summary><dl>");
        entry(body, "consent.clientId", client.clientId().substring(0, Math.min(16, client.clientId().length())));
        entry(body, "consent.registered", time(client.createdAt()));
        body.append("</dl></details>");
        return page(external ? text("consent.title.external", host) : text("consent.title"), body.toString(), false);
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
        return page(text("error.title"), body.toString(), false);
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
        return page(text("grants.title"), body.toString(), true);
    }

    private String page(final String title, final String body, final boolean wide) {
        final String heading = escape(title);
        return "<!DOCTYPE html><html lang=\"" + language + "\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>" + heading + "</title><style>" + STYLE
                + "</style></head><body><div class=\"brand\">FESS</div><main" + (wide ? " class=\"wide\"" : "") + "><h1>" + heading
                + "</h1>" + body + "</main></body></html>";
    }

    private void entry(final StringBuilder body, final String key, final String value) {
        body.append("<dt>").append(escape(text(key))).append("</dt><dd>").append(escape(value)).append("</dd>");
    }

    private String text(final String key) {
        return messages.getString(key);
    }

    private String text(final String key, final String argument) {
        return MessageFormat.format(text(key), argument);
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
