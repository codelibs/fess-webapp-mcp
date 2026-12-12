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

    /** The HTTP status. */
    private final int status;

    /** The registered error code. */
    private final String error;

    /**
     * Creates an error.
     *
     * @param status the HTTP status
     * @param error the registered error code
     * @param description a description safe to show a client
     */
    public OAuthException(final int status, final String error, final String description) {
        super(description, null, false, false);
        this.status = status;
        this.error = error;
    }

    /**
     * Creates an error.
     *
     * @param error the registered error code
     * @param description a description safe to show a client
     */
    public OAuthException(final String error, final String description) {
        this(400, error, description);
    }

    /**
     * Returns the HTTP status.
     *
     * @return the status
     */
    public int getStatus() {
        return status;
    }

    /**
     * Returns the registered error code.
     *
     * @return the code
     */
    public String getError() {
        return error;
    }
}
