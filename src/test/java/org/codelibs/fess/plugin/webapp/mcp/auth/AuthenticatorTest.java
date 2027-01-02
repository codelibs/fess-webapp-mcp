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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.codelibs.core.misc.Pair;
import org.codelibs.curl.CurlException;
import org.codelibs.fess.app.service.AccessTokenService;
import org.codelibs.fess.exception.InvalidAccessTokenException;
import org.codelibs.fess.plugin.webapp.api.mcp.McpApiManager;
import org.codelibs.fess.plugin.webapp.api.mcp.McpHttpTestSupport;
import org.codelibs.fess.plugin.webapp.mcp.ErrorCode;
import org.codelibs.fess.plugin.webapp.mcp.McpConstants;
import org.codelibs.fess.plugin.webapp.mcp.handler.LogCapture;
import org.codelibs.fess.plugin.webapp.mcp.handler.McpMethodHandler;
import org.codelibs.fess.plugin.webapp.mcp.handler.ResourcesListHandler;
import org.codelibs.fess.plugin.webapp.mcp.handler.ToolsListHandler;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpCallContext;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpDispatcher;
import org.codelibs.fess.plugin.webapp.mcp.protocol.McpError;
import org.codelibs.fesen.opensearch.OpenSearchStatusException;
import org.codelibs.fesen.opensearch.core.rest.RestStatus;
import org.dbflute.optional.OptionalEntity;
import org.dbflute.utflute.mocklet.MockletHttpServletRequestImpl;
import org.dbflute.utflute.mocklet.MockletHttpServletResponseImpl;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tests for the authentication skeleton: {@link McpPrincipal}, {@link NoneAuthenticator},
 * {@link FessTokenAuthenticator}, and {@code McpApiManager#authenticate}'s wiring of them.
 *
 * <p>
 * {@link #testNoneModeDoesNotSeedUserRoles()} is the regression guard for the whole hazard this
 * task exists to avoid: seeding {@code userRoles} unconditionally would short-circuit Fess's
 * {@code RoleQueryHelper} before it ever consults an existing {@code Authorization: Bearer
 * <fess-token>} caller's real permissions, silently dropping such callers to guest.
 * </p>
 */
public class AuthenticatorTest {

    /**
     * A fake {@link OAuthResourceServerAuthenticator} whose {@link #isUsable()} is a plain field
     * read, never touching {@code ComponentUtil} the way the real
     * {@code isUsable() -> getIssuer() -> getSystemProperty(...)} chain does.
     */
    static class FakeOAuthAuthenticator extends OAuthResourceServerAuthenticator {
        private final boolean usable;

        FakeOAuthAuthenticator(final boolean usable) {
            this.usable = usable;
        }

        @Override
        public boolean isUsable() {
            return usable;
        }
    }

    /** Test double: never touches {@code ComponentUtil}, mirroring McpApiManagerHttpTest's TestManager. */
    static class TestManager extends McpApiManager {
        String body = "";
        String authMode = "none";
        List<String> guestRoles = List.of("Rguest", "1guest");
        List<String> defaultPermissions = List.of();
        boolean getSearchGuestRoleListCalled = false;
        boolean getSearchDefaultPermissionListCalled = false;
        // Defaults to "unusable": a test that sets authMode = "oauth" without also configuring
        // this field fails safe to none-mode behaviour, container-free, rather than falling
        // through to the real (ComponentUtil-touching) OAuthResourceServerAuthenticator#isUsable().
        OAuthResourceServerAuthenticator oauthAuthenticator = new FakeOAuthAuthenticator(false);

        @Override
        protected String readRequestBody(final HttpServletRequest request) throws IOException {
            return body;
        }

        @Override
        protected List<Pair<String, String>> getApiJsonResponseHeaderList() {
            // no-op: the real implementation reads api.json.response.headers from the container.
            // Returning an empty list (rather than overriding writeHeaders itself) leaves the
            // production writeHeaders body running -- McpApiManagerHttpTest owns the assertions
            // about what it emits.
            return List.of();
        }

        @Override
        protected String resolveClientIp(final HttpServletRequest request) {
            // The real implementation delegates to Fess's RateLimitHelper via ComponentUtil, so
            // it needs a live DI container; this suite is container-free. Returning getRemoteAddr()
            // reproduces exactly what RateLimitHelper does for a request that did not arrive
            // through a configured trusted proxy, which is the case these tests describe.
            return request.getRemoteAddr();
        }

        @Override
        protected int getRateLimitIpv6PrefixLength() {
            return 64;
        }

        @Override
        protected boolean isEnabled() {
            // no-op: the real implementation reads mcp.enabled from the container. Without this
            // override, process() would throw resolving ComponentUtil before authenticate() ever
            // ran, which would make every userRoles assertion in this file vacuously true.
            return true;
        }

        @Override
        protected int getRequestMaxBytes() {
            return 1_048_576;
        }

        @Override
        protected String getAuthMode() {
            // no-op: the real implementation reads mcp.auth.mode from the container
            return authMode;
        }

        @Override
        protected OAuthResourceServerAuthenticator getOAuthAuthenticator() {
            // no-op: the real field is a live OAuthResourceServerAuthenticator whose isUsable()
            // reads mcp.oauth.issuer via ComponentUtil
            return oauthAuthenticator;
        }

        @Override
        protected List<String> getSearchGuestRoleList() {
            // no-op: the real implementation reads role.search.guest.permissions from the
            // container via FessConfig#getSearchGuestRoleList(). Records whether it ran at all,
            // so tests can assert resolveRoles only consults it when permissions are empty.
            getSearchGuestRoleListCalled = true;
            return guestRoles;
        }

        @Override
        protected List<String> getSearchDefaultPermissionList() {
            // no-op: the real implementation reads role.search.default.permissions from the
            // container. Records whether it ran at all.
            getSearchDefaultPermissionListCalled = true;
            return defaultPermissions;
        }

        /**
         * Exposes the protected {@code getAuthenticator()} seam to this test file, which lives
         * in a different package from {@code McpApiManager} and so cannot call an inherited
         * protected method on a {@code TestManager}-typed reference directly.
         */
        McpAuthenticator resolveAuthenticator() {
            return getAuthenticator();
        }

        /**
         * Exposes the protected {@code resolveRateLimitKey(...)} seam, for the same reason as
         * {@link #resolveAuthenticator()}.
         */
        String resolveRateLimitKeyFor(final HttpServletRequest request, final McpCallContext context) {
            return resolveRateLimitKey(request, context);
        }
    }

    /**
     * Test double for {@link #testGetAuthModeRealBodyDefaultsToNoneWhenPropertyUnset}
     * specifically: unlike {@link TestManager}, this class does <em>not</em> override
     * {@code getAuthMode()} itself. Overriding only {@link #getSystemProperty(String, String)}
     * -- the one primitive {@code getAuthMode()}'s real body touches {@code ComponentUtil}
     * through -- lets that real body run container-free, so its literal key and default-value
     * argument are actually exercised instead of permanently bypassed.
     */
    static class SystemPropertyCapturingManager extends McpApiManager {
        String capturedKey;
        String capturedDefaultValue;

        /**
         * The raw value the simulated property holds, or {@code null} to simulate it being
         * unset. This is the only channel that reaches {@code getAuthMode()}'s real body, so it
         * is also the only way to exercise the normalisation that body applies -- every
         * {@code getAuthMode()}-overriding double in this file bypasses it entirely.
         */
        String propertyValue;

        /**
         * Defaults to "usable", the opposite of {@link TestManager}'s default: the tests using
         * this double drive {@code oauth} through {@code getAuthenticator()} to prove a
         * whitespace- or case-variant mode string selects the <em>authenticating</em> path, which
         * an unusable configuration would hide behind the {@code OAUTH_UNUSABLE} fallback.
         */
        OAuthResourceServerAuthenticator oauthAuthenticator = new FakeOAuthAuthenticator(true);

        @Override
        protected String getSystemProperty(final String key, final String defaultValue) {
            // Simulates the property: real FessConfig#getSystemProperty returns defaultValue
            // precisely when the key is unset, so echoing it back when propertyValue is null is a
            // faithful stand-in without needing a live container. It performs no trimming or
            // case-folding on either channel (fess_config.properties or -Dfess.system.*), which
            // is exactly why the value is handed through verbatim here.
            capturedKey = key;
            capturedDefaultValue = defaultValue;
            return propertyValue != null ? propertyValue : defaultValue;
        }

        @Override
        protected OAuthResourceServerAuthenticator getOAuthAuthenticator() {
            // no-op: the real field is a live OAuthResourceServerAuthenticator whose isUsable()
            // reads mcp.oauth.issuer via ComponentUtil
            return oauthAuthenticator;
        }

        /** Exposes the protected {@code getAuthMode()} seam, for the same reason as {@code TestManager#resolveAuthenticator()}. */
        String resolveAuthMode() {
            return getAuthMode();
        }

        /** Exposes the protected {@code getAuthenticator()} seam, for the same reason as above. */
        McpAuthenticator resolveAuthenticator() {
            return getAuthenticator();
        }
    }

    private void post(final TestManager manager, final String body, final Map<String, String> headers) throws Exception {
        manager.body = body;
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        headers.forEach(request::addHeader);
        manager.process(request, McpHttpTestSupport.newResponse(request), null);
    }

    private Map<String, String> modernHeaders(final String method) {
        return Map.of(McpConstants.HEADER_PROTOCOL_VERSION, "2026-07-28", McpConstants.HEADER_METHOD, method);
    }

    private String modernBody(final String method) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{\"_meta\":{"
                + "\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"," + "\"io.modelcontextprotocol/clientCapabilities\":{}}}}";
    }

    // ------------------------------------------------------------------
    // The hazard: none mode must never seed userRoles.
    // ------------------------------------------------------------------

    @Test
    public void testNoneModeDoesNotSeedUserRoles() throws Exception {
        final TestManager manager = new TestManager();
        manager.authMode = "none";
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer legacy-fess-token");
        manager.process(request, McpHttpTestSupport.newResponse(request), null);

        assertNull(request.getAttribute(McpConstants.USER_ROLES_ATTRIBUTE),
                "seeding it would short-circuit RoleQueryHelper before processAccessToken and "
                        + "silently drop existing Fess access-token deployments to guest");
    }

    @Test
    public void testFessTokenModeSeedsUserRoles() throws Exception {
        // Positive control for the hazard guard above: proves USER_ROLES_ATTRIBUTE is not
        // simply always null, only when the active authenticator does not own role resolution.
        final TestManager manager = new TestManager() {
            @Override
            protected McpAuthenticator getAuthenticator() {
                return new McpAuthenticator() {
                    @Override
                    public McpPrincipal authenticate(final HttpServletRequest request, final HttpServletResponse response) {
                        return new McpPrincipal("caller", Set.of(), Set.of("Rfoo"));
                    }

                    @Override
                    public boolean ownsRoleResolution() {
                        return true;
                    }
                };
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        manager.process(request, McpHttpTestSupport.newResponse(request), null);

        assertNotNull(request.getAttribute(McpConstants.USER_ROLES_ATTRIBUTE));
    }

    @Test
    public void testNoneModeNeverConsultsGuestOrDefaultPermissionLists() throws Exception {
        // "authentication should cost nothing" in none mode: resolveRoles (and therefore the
        // two FessConfig-backed lookups it makes) must never run at all, not merely return
        // something unused.
        final TestManager manager = new TestManager();
        manager.authMode = "none";
        post(manager, modernBody("tools/list"), modernHeaders("tools/list"));

        assertFalse(manager.getSearchGuestRoleListCalled, "getSearchGuestRoleList() must not run in none mode");
        assertFalse(manager.getSearchDefaultPermissionListCalled, "getSearchDefaultPermissionList() must not run in none mode");
    }

    @Test
    public void testResolvedPrincipalIsPassedToCallContext() throws Exception {
        // McpCallContext must actually carry the resolved principal through to the dispatcher --
        // the whole reason Task 13 (the index_stats gate) can consume it. Deliberately uses a
        // non-anonymous principal: with the anonymous singleton, a mutant that dropped the
        // principal argument entirely (defaulting McpCallContext back to anonymous()) would be
        // indistinguishable from correct code in none mode, so this would not actually be
        // falsifiable against that mutant.
        final McpPrincipal resolved = new McpPrincipal("caller", Set.of(), Set.of("Rfoo"));
        final McpPrincipal[] captured = new McpPrincipal[1];
        final TestManager manager = new TestManager() {
            @Override
            protected McpAuthenticator getAuthenticator() {
                return new McpAuthenticator() {
                    @Override
                    public McpPrincipal authenticate(final HttpServletRequest request, final HttpServletResponse response) {
                        return resolved;
                    }

                    @Override
                    public boolean ownsRoleResolution() {
                        return false;
                    }
                };
            }

            @Override
            protected McpDispatcher getDispatcher() {
                return new McpDispatcher(List.of(new McpMethodHandler() {
                    @Override
                    public String getMethod() {
                        return "tools/list";
                    }

                    @Override
                    public Map<String, Object> handle(final McpCallContext context) {
                        captured[0] = context.getPrincipal();
                        return new LinkedHashMap<>(Map.of("tools", List.of()));
                    }
                }));
            }
        };
        post(manager, modernBody("tools/list"), modernHeaders("tools/list"));

        assertSame(resolved, captured[0], "the principal authenticate() resolved must reach the dispatched McpCallContext");
    }

    // ------------------------------------------------------------------
    // resolvePrincipalSubject: rate-limiting keys on the resolved principal's subject.
    // ------------------------------------------------------------------

    @Test
    public void testResolveRateLimitKeyUsesPrincipalSubjectWhenPresent() {
        final TestManager manager = new TestManager();
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.setRemoteAddr("203.0.113.5");
        final McpCallContext context = new McpCallContext(null, null, Map.of(), new McpPrincipal("stable-subject", Set.of(), Set.of()));

        assertEquals("stable-subject", manager.resolveRateLimitKeyFor(request, context),
                "an authenticated caller must be rate-limited per-subject, not per-IP -- otherwise callers behind one NAT "
                        + "would share a bucket, and one token used from several source IPs would get one bucket each");
    }

    @Test
    public void testResolveRateLimitKeyFallsBackToRemoteAddrForAnonymousPrincipal() {
        final TestManager manager = new TestManager();
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.setRemoteAddr("203.0.113.5");
        final McpCallContext context = new McpCallContext(null, null, Map.of(), McpPrincipal.anonymous());

        assertEquals("203.0.113.5", manager.resolveRateLimitKeyFor(request, context),
                "none mode's anonymous principal has no subject, so this must fall back to the caller's IP exactly as before "
                        + "this task wired a principal into McpCallContext at all");
    }

    // ------------------------------------------------------------------
    // Compensation: role.search.default.permissions and the guest-role fallback.
    // ------------------------------------------------------------------

    @Test
    public void testSeededRolesIncludeDefaultPermissionsAndSkipGuestWhenPermissionsPresent() throws Exception {
        final TestManager manager = new TestManager() {
            @Override
            protected McpAuthenticator getAuthenticator() {
                return new McpAuthenticator() {
                    @Override
                    public McpPrincipal authenticate(final HttpServletRequest request, final HttpServletResponse response) {
                        return new McpPrincipal("caller", Set.of(), Set.of("Rfoo"));
                    }

                    @Override
                    public boolean ownsRoleResolution() {
                        return true;
                    }
                };
            }
        };
        manager.defaultPermissions = List.of("Rall");
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        manager.process(request, McpHttpTestSupport.newResponse(request), null);

        @SuppressWarnings("unchecked")
        final Set<String> roles = (Set<String>) request.getAttribute(McpConstants.USER_ROLES_ATTRIBUTE);
        assertEquals(Set.of("Rfoo", "Rall"), roles);
        assertFalse(manager.getSearchGuestRoleListCalled, "a caller with real permissions must not fall back to guest");
        assertTrue(manager.getSearchDefaultPermissionListCalled, "role.search.default.permissions must always be added when seeding");
    }

    @Test
    public void testSeededRolesFallBackToGuestWhenPermissionsAreEmpty() throws Exception {
        final TestManager manager = new TestManager() {
            @Override
            protected McpAuthenticator getAuthenticator() {
                return new McpAuthenticator() {
                    @Override
                    public McpPrincipal authenticate(final HttpServletRequest request, final HttpServletResponse response) {
                        return new McpPrincipal("caller", Set.of(), Set.of());
                    }

                    @Override
                    public boolean ownsRoleResolution() {
                        return true;
                    }
                };
            }
        };
        manager.guestRoles = List.of("Rguest", "1guest");
        manager.defaultPermissions = List.of("Rall");
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        manager.process(request, McpHttpTestSupport.newResponse(request), null);

        @SuppressWarnings("unchecked")
        final Set<String> roles = (Set<String>) request.getAttribute(McpConstants.USER_ROLES_ATTRIBUTE);
        assertEquals(Set.of("Rguest", "1guest", "Rall"), roles);
        assertTrue(manager.getSearchGuestRoleListCalled);
    }

    // ------------------------------------------------------------------
    // McpAuthenticator selection.
    // ------------------------------------------------------------------

    @Test
    public void testFessTokenAuthModeSelectsFessTokenAuthenticator() {
        final TestManager manager = new TestManager();
        manager.authMode = "fess_token";
        assertTrue(manager.resolveAuthenticator() instanceof FessTokenAuthenticator);
    }

    @Test
    public void testUnrecognizedAuthModeIsRefused() {
        // A typo must not leave /mcp open: an older node in a cluster did exactly that with a mode it
        // did not know.
        final TestManager manager = new TestManager();
        manager.authMode = "bogus-mode";
        final McpError error = assertThrows(McpError.class, manager::resolveAuthenticator);
        assertEquals(503, error.getHttpStatus());
    }

    @Test
    public void testOauthModeSelectsOAuthAuthenticatorWhenUsable() {
        // Positive control: oauth mode is not an unconditional fallback to none -- when
        // OAuthResourceServerAuthenticator#isUsable() says it is configured, it is actually
        // selected and used, not just resolved-then-discarded.
        final TestManager manager = new TestManager();
        manager.authMode = "oauth";
        manager.oauthAuthenticator = new FakeOAuthAuthenticator(true);
        assertSame(manager.oauthAuthenticator, manager.resolveAuthenticator());
    }

    @Test
    public void testOauthModeFallsBackToNoneWhenUnusable() {
        // Matches the design's own fallback rule for an unusable oauth configuration (an unset
        // mcp.oauth.issuer falls back to none rather than serving a broken protected-resource
        // document with an empty authorization_servers array).
        final TestManager manager = new TestManager();
        manager.authMode = "oauth";
        manager.oauthAuthenticator = new FakeOAuthAuthenticator(false);
        assertTrue(manager.resolveAuthenticator() instanceof NoneAuthenticator);
    }

    @Test
    public void testDefaultAuthModeConstantIsNone() {
        // McpApiManager.AUTH_MODE_NONE is the literal getAuthMode()'s real (non-overridden) body
        // falls back to. Every test double in this file overrides getAuthMode() -- it reads
        // ComponentUtil -- so this is the only place that literal is exercised at all; without
        // it, changing McpApiManager's default from "none" to anything else would leave every
        // test in this file green while silently rejecting every existing unauthenticated
        // deployment on upgrade.
        assertEquals("none", McpApiManager.AUTH_MODE_NONE);
    }

    @Test
    public void testDefaultAuthModeConstantResolvesToNoneAuthenticator() {
        // Non-tautological companion to the above: routes McpApiManager's own default-mode
        // constant (not an independently-typed literal) through getAuthenticator()'s real
        // selection logic.
        final TestManager manager = new TestManager();
        manager.authMode = McpApiManager.AUTH_MODE_NONE;
        assertTrue(manager.resolveAuthenticator() instanceof NoneAuthenticator);
    }

    @Test
    public void testGetAuthModeRealBodyDefaultsToNoneWhenPropertyUnset() {
        // The two tests above still don't touch the production fallback EXPRESSION --
        // getSystemProperty("mcp.auth.mode", AUTH_MODE_NONE) -- because getAuthMode() itself is
        // always overridden elsewhere in this file. This test overrides only the ComponentUtil-
        // touching primitive one level below, so getAuthMode()'s real body actually runs: a
        // regression that passes a different literal as either argument at that call site would
        // survive every other test in this suite and flip the default every unauthenticated
        // deployment relies on.
        final SystemPropertyCapturingManager manager = new SystemPropertyCapturingManager();

        final String authMode = manager.resolveAuthMode();

        assertEquals("mcp.auth.mode", manager.capturedKey, "getAuthMode() must read this exact property key");
        assertEquals(McpApiManager.AUTH_MODE_NONE, manager.capturedDefaultValue,
                "getAuthMode() must pass AUTH_MODE_NONE as the default, not a different or re-typed literal");
        assertEquals("none", authMode);
        assertTrue(manager.resolveAuthenticator() instanceof NoneAuthenticator);
    }

    // ------------------------------------------------------------------
    // mcp.auth.mode is normalised before it is compared.
    //
    // This is the one mcp.auth.mode-shaped misconfiguration that fails OPEN: an untrimmed or
    // differently-cased value used to fall through every branch of resolveAuthState and select
    // NoneAuthenticator, i.e. treat every /mcp caller as anonymous, while the operator believed
    // they had turned authentication on. Neither channel that carries this property trims or
    // case-folds it: java.util.Properties#load (which backs fess_config.properties, via corelib's
    // DynamicProperties) strips only LEADING whitespace from a value and preserves a trailing run
    // verbatim across a store/load round-trip, and -Dfess.system.mcp.auth.mode="oauth " keeps it
    // verbatim too. The trailing-whitespace variant is also the one an operator is least likely
    // to spot in the log, since it renders as a double space.
    //
    // Every double in this file overrides getAuthMode() wholesale, so these tests deliberately
    // use SystemPropertyCapturingManager -- the only one that lets getAuthMode()'s real body,
    // including its normalisation, actually run.
    // ------------------------------------------------------------------

    private static SystemPropertyCapturingManager managerWithAuthMode(final String rawValue) {
        final SystemPropertyCapturingManager manager = new SystemPropertyCapturingManager();
        manager.propertyValue = rawValue;
        return manager;
    }

    @Test
    public void testAuthModeIsTrimmedAndCaseFoldedBeforeSelectingTheOauthAuthenticator() {
        for (final String raw : List.of("oauth ", " oauth", " oauth ", "OAUTH", "OAuth", "oauth\t", "\toauth\n")) {
            final SystemPropertyCapturingManager manager = managerWithAuthMode(raw);
            assertEquals(McpApiManager.AUTH_MODE_OAUTH, manager.resolveAuthMode(),
                    "getAuthMode() must normalise " + describe(raw) + " before anything compares it");
            assertSame(manager.oauthAuthenticator, manager.resolveAuthenticator(),
                    describe(raw) + " must select the oauth authenticator, not fall through to anonymous");
        }
    }

    @Test
    public void testAuthModeIsTrimmedAndCaseFoldedBeforeSelectingTheFessTokenAuthenticator() {
        for (final String raw : List.of("fess_token ", " fess_token", "FESS_TOKEN", "Fess_Token", "fess_token\t")) {
            final SystemPropertyCapturingManager manager = managerWithAuthMode(raw);
            assertEquals(McpApiManager.AUTH_MODE_FESS_TOKEN, manager.resolveAuthMode(),
                    "getAuthMode() must normalise " + describe(raw) + " before anything compares it");
            assertTrue(manager.resolveAuthenticator() instanceof FessTokenAuthenticator,
                    describe(raw) + " must select the fess_token authenticator, not fall through to anonymous");
        }
    }

    @Test
    public void testNormalisingAuthModeStillRefusesAGenuinelyUnrecognisedValue() {
        // Normalisation may only fold whitespace and case: these are not modes.
        for (final String raw : List.of(" bogus-mode ", "OAUTH2", "fess-token")) {
            final SystemPropertyCapturingManager manager = managerWithAuthMode(raw);
            assertThrows(McpError.class, manager::resolveAuthenticator, describe(raw) + " is not a recognised mode");
        }
        for (final String raw : List.of("  ", "")) {
            final SystemPropertyCapturingManager manager = managerWithAuthMode(raw);
            assertTrue(manager.resolveAuthenticator() instanceof NoneAuthenticator, describe(raw) + " means the default");
        }
    }

    @Test
    public void testNormalisedAuthModeStillReportsNoneAsTheUnauthenticatedPosture() {
        // A trimmed/case-folded "none" must not accidentally become "unrecognised": it is the
        // documented default, and resolveAuthState must keep reporting it as NONE.
        for (final String raw : List.of("none", " none ", "NONE", "None", "none\t")) {
            final SystemPropertyCapturingManager manager = managerWithAuthMode(raw);
            assertEquals(McpApiManager.AUTH_MODE_NONE, manager.resolveAuthMode(), describe(raw) + " must normalise to none");
            assertTrue(manager.resolveAuthenticator() instanceof NoneAuthenticator);
        }
    }

    @Test
    public void testCacheScopeDropsToPrivateForWhitespaceAndCaseVariantsOfAnAuthenticatingMode() {
        // The third and fourth readers of mcp.auth.mode: AbstractCacheableHandler#getAuthMode(),
        // consulted by ToolsListHandler and ResourcesListHandler to decide whether their result
        // may be cached publicly. An untrimmed "oauth " there does not fail open in the
        // authentication sense, but it does publish a per-caller-authorization result as
        // cacheScope=public, so the normalisation has to be applied by every reader, not just
        // McpApiManager's. Lives in this file rather than the handlers' own because it is the
        // same mcp.auth.mode contract the tests above pin, and it must not be able to drift from
        // them.
        for (final String raw : List.of("oauth ", " oauth", "OAuth", "oauth\t", "FESS_TOKEN", "Fess_Token")) {
            assertEquals("private", new CacheScopeProbe.Tools(raw).scope(), "tools/list cacheScope must be private for " + describe(raw));
            assertEquals("private", new CacheScopeProbe.Resources(raw).scope(),
                    "resources/list cacheScope must be private for " + describe(raw));
        }
        for (final String raw : List.of("none", " none ", "NONE")) {
            assertEquals("public", new CacheScopeProbe.Tools(raw).scope(), "tools/list cacheScope must stay public for " + describe(raw));
            assertEquals("public", new CacheScopeProbe.Resources(raw).scope(),
                    "resources/list cacheScope must stay public for " + describe(raw));
        }
    }

    /**
     * Handler doubles that override only {@code AbstractCacheableHandler#getSystemProperty} -- the
     * one primitive that touches {@code ComponentUtil} -- so the base class's real
     * {@code getAuthMode()} body, normalisation included, actually runs. Every other double for
     * these two handlers overrides {@code getAuthMode()} itself and would bypass it.
     */
    private interface CacheScopeProbe {

        /** @return the {@code cacheScope} this handler reports for an anonymous call */
        String scope();

        /** {@link ToolsListHandler}'s {@code getCacheScope}, driven through the real {@code getAuthMode()}. */
        final class Tools extends ToolsListHandler implements CacheScopeProbe {
            private final String rawAuthMode;

            Tools(final String rawAuthMode) {
                this.rawAuthMode = rawAuthMode;
            }

            @Override
            protected String getSystemProperty(final String key, final String defaultValue) {
                return rawAuthMode;
            }

            @Override
            public String scope() {
                return getCacheScope(new McpCallContext());
            }
        }

        /** {@link ResourcesListHandler}'s {@code getCacheScope}, driven the same way. */
        final class Resources extends ResourcesListHandler implements CacheScopeProbe {
            private final String rawAuthMode;

            Resources(final String rawAuthMode) {
                this.rawAuthMode = rawAuthMode;
            }

            @Override
            protected String getSystemProperty(final String key, final String defaultValue) {
                return rawAuthMode;
            }

            @Override
            public String scope() {
                return getCacheScope(new McpCallContext());
            }
        }
    }

    /**
     * Renders a raw property value with its whitespace visible, so a failure message for
     * {@code "oauth "} is not indistinguishable from one for {@code "oauth"}.
     *
     * @param raw the raw value
     * @return a quoted form with tabs and newlines escaped
     */
    private static String describe(final String raw) {
        return "mcp.auth.mode=[" + raw.replace("\t", "\\t").replace("\n", "\\n") + "]";
    }

    // ------------------------------------------------------------------
    // McpPrincipal.
    // ------------------------------------------------------------------

    @Test
    public void testAnonymousPrincipalIsAConstant() {
        assertSame(McpPrincipal.anonymous(), McpPrincipal.anonymous(), "anonymous() must not allocate a fresh instance per call");
        assertNull(McpPrincipal.anonymous().getSubject());
        assertTrue(McpPrincipal.anonymous().getScopes().isEmpty());
        assertTrue(McpPrincipal.anonymous().getPermissions().isEmpty());
    }

    // ------------------------------------------------------------------
    // NoneAuthenticator.
    // ------------------------------------------------------------------

    @Test
    public void testNoneAuthenticatorAlwaysReturnsAnonymousAndNeverOwnsRoleResolution() {
        final NoneAuthenticator authenticator = new NoneAuthenticator();
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);

        assertSame(McpPrincipal.anonymous(), authenticator.authenticate(request, response));
        assertFalse(authenticator.ownsRoleResolution());
    }

    // ------------------------------------------------------------------
    // FessTokenAuthenticator: bearer extraction (RFC 6750 case-insensitivity).
    // ------------------------------------------------------------------

    @Test
    public void testBearerSchemeIsCaseInsensitive() {
        // RFC 6750 requires case-insensitive scheme matching. Fess's AccessTokenHelper
        // compares with String.equals and throws on "bearer".
        assertEquals("abc", FessTokenAuthenticator.extractBearerToken("bearer abc"));
        assertEquals("abc", FessTokenAuthenticator.extractBearerToken("BEARER abc"));
        assertEquals("abc", FessTokenAuthenticator.extractBearerToken("Bearer abc"));
        assertNull(FessTokenAuthenticator.extractBearerToken("Basic abc"));
        assertNull(FessTokenAuthenticator.extractBearerToken(null));
    }

    @Test
    public void testExtractBearerTokenEdgeCases() {
        assertNull(FessTokenAuthenticator.extractBearerToken("Bearer"), "no token after the scheme");
        assertNull(FessTokenAuthenticator.extractBearerToken("Bearer   "), "whitespace-only token");
        assertEquals("abc", FessTokenAuthenticator.extractBearerToken("Bearer   abc"), "extra internal whitespace is trimmed");
        assertEquals("abc", FessTokenAuthenticator.extractBearerToken("  Bearer abc  "), "surrounding whitespace is trimmed");
    }

    // ------------------------------------------------------------------
    // FessTokenAuthenticator: authenticate().
    // ------------------------------------------------------------------

    @Test
    public void testFessTokenModeRejectsAMissingToken() {
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);
        final McpError error = assertThrows(McpError.class, () -> new FessTokenAuthenticator().authenticate(request, response));
        assertEquals(401, error.getHttpStatus());
        assertNotNull(response.getHeader("WWW-Authenticate"));
    }

    @Test
    public void testFessTokenModeRejectsAnInvalidToken() {
        // resolvePermissions is the ComponentUtil-backed seam; stubbing it out here proves
        // authenticate() converts a thrown InvalidAccessTokenException into a 401 + challenge
        // rather than letting it escape as an unhandled RuntimeException.
        final FessTokenAuthenticator authenticator = new FessTokenAuthenticator() {
            @Override
            protected Set<String> resolvePermissions(final HttpServletRequest request, final String token) {
                throw new InvalidAccessTokenException("invalid_token", "Invalid token: " + token);
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer bogus");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);

        final McpError error = assertThrows(McpError.class, () -> authenticator.authenticate(request, response));
        assertEquals(401, error.getHttpStatus());
        assertNotNull(response.getHeader("WWW-Authenticate"));
    }

    /** A {@code fess_token} authenticator whose token lookup fails. */
    private static FessTokenAuthenticator tokenLookupFailingWith(final RuntimeException failure) {
        return new FessTokenAuthenticator() {
            @Override
            protected Set<String> resolvePermissions(final HttpServletRequest request, final String token) {
                throw failure;
            }
        };
    }

    private static CurlException engineUnreachable(final Exception cause) {
        return new CurlException("Failed to access to http://search01:9200/fess_config.access_token/_search", cause);
    }

    @Test
    public void testFessTokenModeAnswers503WhenTheTokenCannotBeLookedUp() {
        final List<RuntimeException> failures = List.of(engineUnreachable(new java.net.ConnectException("Connection refused")),
                new OpenSearchStatusException("circuit_breaking_exception", RestStatus.TOO_MANY_REQUESTS, (Throwable) null),
                new OpenSearchStatusException("no shard available", RestStatus.SERVICE_UNAVAILABLE, (Throwable) null));
        for (final RuntimeException failure : failures) {
            final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
            request.addHeader("Authorization", "Bearer abc123");
            final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);

            // assertThrows: no principal, neither the token's nor an anonymous one, comes back.
            final McpError error =
                    assertThrows(McpError.class, () -> tokenLookupFailingWith(failure).authenticate(request, response), failure.toString());

            assertEquals(503, error.getHttpStatus());
            assertEquals(ErrorCode.InternalError, error.getErrorCode());
            assertEquals("The access token cannot be verified now.", error.getMessage());
            assertNull(response.getHeader("WWW-Authenticate"), "the token was not judged, so no challenge calls it invalid");
        }
    }

    @Test
    public void testFessTokenModeLogsOneWarnLineWhenTheTokenCannotBeLookedUp() {
        final FessTokenAuthenticator authenticator =
                tokenLookupFailingWith(engineUnreachable(new java.net.UnknownHostException("search01")));
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer s3cret-token");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);

        final List<LogEvent> events = LogCapture.capture(FessTokenAuthenticator.class,
                () -> assertThrows(McpError.class, () -> authenticator.authenticate(request, response)));

        final List<LogEvent> warnings = events.stream().filter(e -> e.getLevel().isMoreSpecificThan(Level.WARN)).toList();
        assertEquals(1, warnings.size(), events.toString());
        assertEquals("[MCP] Could not verify an access token: java.net.UnknownHostException: search01",
                warnings.get(0).getMessage().getFormattedMessage());
        assertNull(warnings.get(0).getThrown(), "no stack trace at WARN");
        assertTrue(events.stream().anyMatch(e -> e.getLevel() == Level.DEBUG && e.getThrown() instanceof CurlException),
                "the stack trace is kept at DEBUG");
        assertTrue(events.stream().noneMatch(e -> e.getMessage().getFormattedMessage().contains("s3cret-token")), events.toString());
    }

    @Test
    public void testFessTokenModeDoesNotSwallowOtherLookupFailures() {
        final IllegalStateException failure = new IllegalStateException("something else");
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer abc123");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);

        assertSame(failure,
                assertThrows(IllegalStateException.class, () -> tokenLookupFailingWith(failure).authenticate(request, response)));
    }

    @Test
    public void testFessTokenModeResolvesPermissionsFromToken() {
        final FessTokenAuthenticator authenticator = new FessTokenAuthenticator() {
            @Override
            protected Set<String> resolvePermissions(final HttpServletRequest request, final String token) {
                assertEquals("abc123", token);
                return new HashSet<>(Set.of("Rfoo"));
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer abc123");

        final McpPrincipal principal = authenticator.authenticate(request, McpHttpTestSupport.newResponse(request));
        assertEquals(Set.of("Rfoo"), principal.getPermissions());
        assertNotNull(principal.getSubject());
        assertTrue(authenticator.ownsRoleResolution());
    }

    @Test
    public void testLowercaseBearerSchemeAuthenticatesSuccessfully() {
        // The integration-level guard for trap #1: if authenticate() called
        // AccessTokenHelper.getAccessTokenFromRequest for extraction (or fed the original,
        // lowercase-scheme header straight to AccessTokenService), this would throw
        // InvalidAccessTokenException instead of succeeding.
        final FessTokenAuthenticator authenticator = new FessTokenAuthenticator() {
            @Override
            protected Set<String> resolvePermissions(final HttpServletRequest request, final String token) {
                return Set.of("Rfoo");
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "bearer abc123");

        final McpPrincipal principal = authenticator.authenticate(request, McpHttpTestSupport.newResponse(request));
        assertEquals(Set.of("Rfoo"), principal.getPermissions());
    }

    @Test
    public void testFessTokenModeDoesNotTouchDiContainerWhenTokenIsMissing() {
        // The base (non-overridden) FessTokenAuthenticator's resolvePermissions touches
        // ComponentUtil; this test never overrides it, yet still succeeds container-free,
        // because the missing-token check must reject before resolvePermissions is ever called.
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        final MockletHttpServletResponseImpl response = McpHttpTestSupport.newResponse(request);
        assertThrows(McpError.class, () -> new FessTokenAuthenticator().authenticate(request, response));
    }

    // ------------------------------------------------------------------
    // FessTokenAuthenticator: the query-derived permission channel is never adopted.
    // ------------------------------------------------------------------

    @Test
    public void testQueryPermissionsSuppressedRequestNeverReportsQueryParameters() {
        // Direct proof of the second trap called out in this task: AccessTokenService folds
        // request.getParameterValues(accessToken.getParameterName()) into the resolved
        // permission set. This wrapper is what stands between that call and the real request,
        // so it alone is responsible for the channel never contributing anything -- tested here
        // without needing the live AccessTokenService/DI container resolvePermissions requires.
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addParameter("permission", "Radmin-api");
        request.addParameter("anything", "also-injected");

        final FessTokenAuthenticator.QueryPermissionsSuppressedRequest wrapped =
                new FessTokenAuthenticator.QueryPermissionsSuppressedRequest(request, "abc123");

        assertNull(wrapped.getParameterValues("permission"), "the token row's declared parameterName must report nothing supplied");
        assertNull(wrapped.getParameterValues("anything"));
        assertEquals("Bearer abc123", wrapped.getHeader("Authorization"), "must report a canonically-cased bearer credential");
        assertEquals("Bearer abc123", wrapped.getHeader("authorization"), "header lookup must stay case-insensitive by name too");
    }

    @Test
    public void testResolvePermissionsCallsAccessTokenServiceWithTheSuppressingWrapperNotTheRawRequest() {
        // Binds the wrapper (proven in isolation above) to the actual call site: nothing
        // previously asserted that resolvePermissions hands AccessTokenService the wrapper
        // rather than the raw request. If it passed the raw request instead, this test would
        // observe the raw MockletHttpServletRequestImpl here and the query-injected "permission"
        // parameter would come back non-null -- the exact escalation channel this class exists
        // to close.
        final HttpServletRequest[] captured = new HttpServletRequest[1];
        final FessTokenAuthenticator authenticator = new FessTokenAuthenticator() {
            @Override
            protected AccessTokenService getAccessTokenService() {
                return new AccessTokenService() {
                    @Override
                    public OptionalEntity<Set<String>> getPermissions(final HttpServletRequest request) {
                        captured[0] = request;
                        return OptionalEntity.of(Set.of("Rfoo"));
                    }
                };
            }
        };
        final MockletHttpServletRequestImpl request = McpHttpTestSupport.newRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer abc123");
        request.addParameter("permission", "Radmin-api");

        final McpPrincipal principal = authenticator.authenticate(request, McpHttpTestSupport.newResponse(request));

        assertEquals(Set.of("Rfoo"), principal.getPermissions());
        assertNotNull(captured[0], "resolvePermissions must call AccessTokenService#getPermissions at all");
        assertTrue(captured[0] instanceof FessTokenAuthenticator.QueryPermissionsSuppressedRequest,
                "resolvePermissions must pass the parameter-suppressing wrapper, not the raw request: was " + captured[0].getClass());
        assertNull(captured[0].getParameterValues("permission"),
                "the request AccessTokenService actually receives must not expose the query-injected permission");
    }
}
