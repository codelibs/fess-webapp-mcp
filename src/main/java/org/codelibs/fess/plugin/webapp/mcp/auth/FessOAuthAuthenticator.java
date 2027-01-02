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
package org.codelibs.fess.plugin.webapp.mcp.auth;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.fess.api.v2.V2EnvelopeWriter;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.RootCause;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthException;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServer;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServerConfig;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthService;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code mcp.auth.mode=fess_oauth}: accepts the access tokens of the built-in authorization server only.
 */
public class FessOAuthAuthenticator implements McpAuthenticator {

    private static final Logger logger = LogManager.getLogger(FessOAuthAuthenticator.class);

    private final Supplier<OAuthServer> server;

    /**
     * Creates the authenticator.
     *
     * @param server supplies the authorization server; called only when a request is authenticated
     */
    public FessOAuthAuthenticator(final Supplier<OAuthServer> server) {
        this.server = server;
    }

    @Override
    public McpPrincipal authenticate(final HttpServletRequest request, final HttpServletResponse response) {
        final OAuthServer oauthServer = server.get();
        final Optional<OAuthServerConfig> config = oauthServer.getConfig();
        if (config.isEmpty()) {
            throw unavailable(OAuthServer.ISSUER_PROPERTY + " is not set to a usable URL.");
        }
        final String challenge = "Bearer resource_metadata=\"" + config.get().issuer()
                + "/.well-known/oauth-protected-resource/mcp\", scope=\"" + OAuthService.SCOPE_SEARCH + "\"";
        final String token = FessTokenAuthenticator.extractBearerToken(request.getHeader("Authorization"));
        if (token == null) {
            response.setHeader("WWW-Authenticate", challenge);
            throw new McpError(HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.InvalidRequest, "A Bearer access token is required.");
        }
        try {
            final OAuthService.Grant grant = oauthServer.getService().authenticate(token, config.get());
            return new McpPrincipal("fess_oauth:" + grant.userType() + ":" + grant.userId(),
                    new LinkedHashSet<>(Set.of(grant.scope().split(" "))), new LinkedHashSet<>(grant.permissions()));
        } catch (final OAuthException e) {
            response.setHeader("WWW-Authenticate", challenge + ", error=\"invalid_token\"");
            throw new McpError(HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.InvalidRequest, "The access token is invalid or expired.");
        } catch (final RuntimeException e) {
            if (V2EnvelopeWriter.isSearchEngineUnavailable(e)) {
                // Every request fails this way during an outage: no stack trace for each of them.
                logger.warn("[MCP] Could not verify an access token: {}", RootCause.describe(e));
                if (logger.isDebugEnabled()) {
                    logger.debug("[MCP] Access token verification failure", e);
                }
            } else {
                logger.warn("[MCP] Could not verify an access token.", e);
            }
            throw unavailable("The access token cannot be verified now.");
        }
    }

    private static McpError unavailable(final String message) {
        return new McpError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, ErrorCode.InternalError, message);
    }

    @Override
    public boolean ownsRoleResolution() {
        return true;
    }
}
