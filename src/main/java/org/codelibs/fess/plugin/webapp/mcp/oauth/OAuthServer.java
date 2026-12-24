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

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.core.lang.StringUtil;
import org.dbflute.optional.OptionalThing;
import org.codelibs.core.timer.TimeoutManager;
import org.codelibs.fess.app.service.UserService;
import org.codelibs.fess.mylasta.action.FessUserBean;
import org.codelibs.fess.mylasta.direction.FessConfig;
import org.codelibs.fess.opensearch.user.exentity.User;
import org.codelibs.fess.plugin.webapp.mcp.McpSystemProperties;
import org.codelibs.fess.util.ComponentUtil;

import jakarta.annotation.PostConstruct;

/**
 * The container component that connects {@link OAuthService} to this Fess: its settings, its user index
 * and the periodic removal of expired documents.
 */
public class OAuthServer {

    private static final Logger logger = LogManager.getLogger(OAuthServer.class);

    /** The {@code mcp.auth.mode} value that turns the built-in authorization server on. */
    public static final String AUTH_MODE = "fess_oauth";

    /** The system property that holds the issuer. */
    public static final String ISSUER_PROPERTY = "mcp.oauth.server.issuer";

    /** The system property that lists the {@code https} redirect URIs of web-hosted clients. */
    public static final String ALLOWED_REDIRECT_URIS_PROPERTY = "mcp.oauth.server.allowed.redirect.uris";

    private static final int CLEANUP_INTERVAL_SECONDS = 600;

    /** The value whose unusable entries were logged last; the settings are read on every request. */
    private volatile String checkedRedirectUris;

    private final OAuthService service = new OAuthService(new OpenSearchOAuthStore(), this::findLocalUser,
            () -> ComponentUtil.getFessConfig().getPasswordChangedCheckIntervalAsInteger() * 1000L, System::currentTimeMillis,
            OAuthServer::audit);

    /**
     * Registers the component with the container's timer.
     */
    /**
     * Creates the component.
     */
    public OAuthServer() {
        // no state to set up
    }

    /**
     * Registers the component with the container's timer.
     */
    @PostConstruct
    public void register() {
        TimeoutManager.getInstance().addTimeoutTarget(this::cleanup, CLEANUP_INTERVAL_SECONDS, true);
    }

    /**
     * Returns the authorization server.
     *
     * @return the service
     */
    public OAuthService getService() {
        return service;
    }

    /**
     * Returns the settings, or empty when the issuer is missing or unusable.
     *
     * @return the settings, or empty when the issuer is missing or unusable
     */
    public Optional<OAuthServerConfig> getConfig() {
        final FessConfig fessConfig = ComponentUtil.getFessConfig();
        return OAuthServerConfig.normalizeIssuer(fessConfig.getSystemProperty(ISSUER_PROPERTY, StringUtil.EMPTY))
                .map(issuer -> new OAuthServerConfig(issuer, seconds(fessConfig, "mcp.oauth.server.access.token.ttl.seconds", 3600),
                        seconds(fessConfig, "mcp.oauth.server.grant.ttl.seconds", 604800),
                        seconds(fessConfig, "mcp.oauth.server.external.grant.ttl.seconds", 28800), allowedRedirectUris(fessConfig)));
    }

    private Set<String> allowedRedirectUris(final FessConfig fessConfig) {
        final String value = fessConfig.getSystemProperty(ALLOWED_REDIRECT_URIS_PROPERTY, StringUtil.EMPTY);
        final boolean changed = !value.equals(checkedRedirectUris);
        checkedRedirectUris = value;
        return RedirectUris.parseAllowed(value, uri -> {
            if (changed) {
                logger.warn("[MCP] Ignored an entry of {} that is not an https URL. entry={}", ALLOWED_REDIRECT_URIS_PROPERTY, uri);
            }
        });
    }

    private static long seconds(final FessConfig fessConfig, final String key, final int defaultValue) {
        final int value = McpSystemProperties.getAsInt(fessConfig, key, defaultValue);
        return value > 0 ? value : defaultValue;
    }

    /**
     * Describes the logged-in user as the owner of a grant. A local user carries the fields of the document
     * the session's permissions came from, so a later difference from the stored document ends the grant.
     *
     * @param userBean the logged-in user
     * @return the user
     */
    public static OAuthUser toOAuthUser(final FessUserBean userBean) {
        return toOAuthUser(userBean,
                name -> ComponentUtil.getComponent(UserService.class).getUserByName(name).map(User::getId).orElse(null));
    }

    /**
     * A session read back from the OpenSearch session store, on another node or after a restart, holds the user
     * without the id of its document. The id of a local user is then the one of the stored user of that name.
     */
    static OAuthUser toOAuthUser(final FessUserBean userBean, final Function<String, String> storedId) {
        final List<String> permissions = Arrays.asList(userBean.getPermissions());
        if (userBean.getFessUser() instanceof final User user) {
            final Long changedAt = userBean.getPasswordChangedAt() != null ? userBean.getPasswordChangedAt() : user.getPasswordChangedAt();
            final String docId = user.getId() != null ? user.getId() : storedId.apply(user.getName());
            return new OAuthUser(OAuthUser.TYPE_LOCAL, userBean.getUserId(), permissions, toLocalUser(docId, user, changedAt));
        }
        return new OAuthUser(userBean.getFessUser().getClass().getSimpleName(), userBean.getUserId(), permissions, null);
    }

    private static OAuthUser.LocalUser toLocalUser(final String docId, final User user, final Long passwordChangedAt) {
        return new OAuthUser.LocalUser(docId, passwordChangedAt != null ? passwordChangedAt : 0L, sorted(user.getRoles()),
                sorted(user.getGroups()));
    }

    private static List<String> sorted(final String[] values) {
        return values == null ? List.of() : Arrays.stream(values).sorted().toList();
    }

    private Optional<OAuthUser.LocalUser> findLocalUser(final String name) {
        return ComponentUtil.getComponent(UserService.class)
                .getUserByName(name)
                .map(user -> Optional.of(toLocalUser(user.getId(), user, user.getPasswordChangedAt())))
                .orElse(Optional.empty());
    }

    /** Writes to the audit log. A failure there must not undo what already happened. */
    private static void audit(final String action, final Map<String, String> params) {
        try {
            ComponentUtil.getActivityHelper().print(action, OptionalThing.empty(), params);
        } catch (final Exception e) {
            logger.warn("[MCP] Failed to write the audit log. action={}", action, e);
        }
    }

    private void cleanup() {
        try {
            if (AUTH_MODE.equalsIgnoreCase(ComponentUtil.getFessConfig().getSystemProperty("mcp.auth.mode", StringUtil.EMPTY).trim())) {
                service.cleanup();
            }
        } catch (final RuntimeException e) {
            logger.warn("[MCP] Failed to remove expired OAuth documents.", e);
        }
    }
}
