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

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.fess.api.WebApiManager;
import org.codelibs.fess.plugin.webapp.mcp.json.Json;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServer;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthServerConfig;
import org.codelibs.fess.plugin.webapp.mcp.oauth.OAuthService;
import org.codelibs.fess.util.ComponentUtil;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The authorization server metadata (RFC 8414) of {@code mcp.auth.mode=fess_oauth}. It is served under the
 * issuer; a Fess under a context path needs a reverse proxy to map the root well-known path to it, unless the
 * client also reads {@code <issuer>/.well-known/openid-configuration}.
 */
public class McpAuthorizationServerMetadataApiManager implements WebApiManager {

    private static final Logger logger = LogManager.getLogger(McpAuthorizationServerMetadataApiManager.class);

    static final String METADATA_PATH = "/.well-known/oauth-authorization-server";

    static final String OPENID_PATH = "/.well-known/openid-configuration";

    /**
     * Creates the component.
     */
    public McpAuthorizationServerMetadataApiManager() {
        // no state to set up
    }

    /**
     * Registers the component with the container's timer.
     */
    @PostConstruct
    public void register() {
        if (logger.isInfoEnabled()) {
            logger.info("Load {}", this.getClass().getSimpleName());
        }
        ComponentUtil.getWebApiManagerFactory().add(this);
    }

    @Override
    public boolean matches(final HttpServletRequest request) {
        final String path = request.getServletPath();
        return METADATA_PATH.equals(path) || OPENID_PATH.equals(path);
    }

    @Override
    public void process(final HttpServletRequest request, final HttpServletResponse response, final FilterChain chain)
            throws IOException, ServletException {
        writeHeaders(response);
        if (!isActive()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        final Optional<OAuthServerConfig> config = getServerConfig();
        if (config.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            return;
        }
        final String issuer = config.get().issuer();
        final Map<String, Object> body = OPENID_PATH.equals(request.getServletPath()) ? openIdConfiguration(issuer) : metadata(issuer);
        final byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json; charset=UTF-8");
        response.setContentLength(bytes.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(bytes);
        }
    }

    static Map<String, Object> metadata(final String issuer) {
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("issuer", issuer);
        body.put("authorization_endpoint", issuer + McpOAuthApiManager.PATH_PREFIX + "authorize");
        body.put("token_endpoint", issuer + McpOAuthApiManager.PATH_PREFIX + "token");
        body.put("registration_endpoint", issuer + McpOAuthApiManager.PATH_PREFIX + "register");
        body.put("revocation_endpoint", issuer + McpOAuthApiManager.PATH_PREFIX + "revoke");
        body.put("response_types_supported", List.of("code"));
        body.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        body.put("code_challenge_methods_supported", List.of("S256"));
        body.put("token_endpoint_auth_methods_supported", List.of("none"));
        body.put("revocation_endpoint_auth_methods_supported", List.of("none"));
        body.put("authorization_response_iss_parameter_supported", true);
        body.put("scopes_supported", List.of(OAuthService.SCOPE_SEARCH, OAuthService.SCOPE_OFFLINE));
        return body;
    }

    /**
     * The metadata with the fields OpenID Connect Discovery requires, for clients that validate this URL as
     * such and otherwise reject it. No ID token is issued, so the key set is empty.
     */
    static Map<String, Object> openIdConfiguration(final String issuer) {
        final Map<String, Object> body = metadata(issuer);
        body.put("jwks_uri", issuer + McpOAuthApiManager.PATH_PREFIX + McpOAuthApiManager.JWKS);
        body.put("subject_types_supported", List.of("public"));
        body.put("id_token_signing_alg_values_supported", List.of("RS256"));
        return body;
    }

    /**
     * Tests whether {@code mcp.auth.mode} selects the built-in authorization server.
     *
     * @return true when it does
     */
    protected boolean isActive() {
        return OAuthServer.AUTH_MODE.equals(McpApiManager
                .normalizeAuthMode(ComponentUtil.getFessConfig().getSystemProperty("mcp.auth.mode", McpApiManager.AUTH_MODE_NONE)));
    }

    /**
     * Returns the settings of the built-in authorization server.
     *
     * @return the settings, or empty
     */
    protected Optional<OAuthServerConfig> getServerConfig() {
        return ComponentUtil.getComponent(OAuthServer.class).getConfig();
    }

    /**
     * Writes the configured API response headers.
     *
     * @param response the response
     */
    protected void writeHeaders(final HttpServletResponse response) {
        McpApiManager.applyApiJsonResponseHeaders(response, ComponentUtil.getFessConfig().getApiJsonResponseHeaderList());
    }
}
