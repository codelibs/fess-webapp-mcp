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

/** An OAuth error: the HTTP status, the registered {@code error} code and a description safe to show a client. */
public class OAuthException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    private final String error;

    public OAuthException(final int status, final String error, final String description) {
        super(description, null, false, false);
        this.status = status;
        this.error = error;
    }

    public OAuthException(final String error, final String description) {
        this(400, error, description);
    }

    public int getStatus() {
        return status;
    }

    public String getError() {
        return error;
    }
}
