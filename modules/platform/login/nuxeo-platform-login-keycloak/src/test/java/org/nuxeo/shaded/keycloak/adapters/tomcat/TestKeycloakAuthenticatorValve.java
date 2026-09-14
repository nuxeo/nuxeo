/*
 * (C) Copyright 2026 Nuxeo (http://nuxeo.com/) and others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Contributors:
 *     Thomas Roger <thomas.roger@hyland.com>
 */
package org.nuxeo.shaded.keycloak.adapters.tomcat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Session;
import org.apache.catalina.connector.Request;
import org.junit.Before;
import org.junit.Test;

/**
 * @since 2025.25
 */
public class TestKeycloakAuthenticatorValve {

    protected final Request request = mock(Request.class);

    protected final HttpServletResponse response = mock(HttpServletResponse.class);

    protected final TestableKeycloakAuthenticatorValve valve = new TestableKeycloakAuthenticatorValve();

    protected final Map<String, Object> requestNotes = new HashMap<>();

    @Before
    public void setUpRequestNotes() {
        when(request.getNote(anyString())).thenAnswer(invocation -> requestNotes.get(invocation.getArgument(0)));
        doAnswer(invocation -> requestNotes.put(invocation.getArgument(0), invocation.getArgument(1))).when(
                request).setNote(anyString(), any());
        doAnswer(invocation -> requestNotes.remove(invocation.getArgument(0))).when(request).removeNote(anyString());
    }

    @Test
    public void testSuccessfulAuthentication() throws IOException {
        valve.authenticated = true;

        assertEquals("PASSED", valve.authenticateExtended(request, response));
        assertTrue(valve.authenticateLegacy(request, response));
    }

    @Test
    public void testFailedAuthentication() throws IOException {
        valve.authenticated = false;

        assertEquals("FAILED", valve.authenticateExtended(request, response));
        assertFalse(valve.authenticateLegacy(request, response));
    }

    @Test
    public void testRestoredRequestRefreshesConstraints() throws IOException {
        valve.authenticated = true;
        valve.restoreAuthenticated = true;
        valve.restoreNeedsConstraintRefresh = true;
        valve.restoreDuringAuthentication = true;

        assertEquals("PASSED_CONSTRAINTS_NEED_REFRESH", valve.authenticateExtended(request, response));

        valve.restoreDuringAuthentication = false;
        assertEquals("PASSED", valve.authenticateExtended(request, response));
    }

    @Test
    public void testFailedRestoreDoesNotOverrideSuccessfulAuthentication() throws IOException {
        valve.authenticated = true;
        valve.restoreAuthenticated = false;
        valve.restoreDuringAuthentication = true;

        assertEquals("PASSED", valve.authenticateExtended(request, response));
    }

    @Test
    public void testBooleanRestoreContract() {
        valve.restoreAuthenticated = false;
        assertFalse(valve.keycloakRestoreRequest(request));

        valve.restoreAuthenticated = true;
        assertTrue(valve.keycloakRestoreRequest(request));

        valve.restoreNeedsConstraintRefresh = true;
        assertTrue(valve.keycloakRestoreRequest(request));
    }

    protected static class TestableKeycloakAuthenticatorValve extends KeycloakAuthenticatorValve {

        protected boolean authenticated;

        protected boolean restoreAuthenticated;

        protected boolean restoreNeedsConstraintRefresh;

        protected boolean restoreDuringAuthentication;

        @Override
        public boolean authenticate(Request request, HttpServletResponse response) {
            if (restoreDuringAuthentication) {
                keycloakRestoreRequest(request);
            }
            return authenticated;
        }

        public String authenticateExtended(Request request, HttpServletResponse response) throws IOException {
            return doAuthenticateExtended(request, response).name();
        }

        public boolean authenticateLegacy(Request request, HttpServletResponse response) throws IOException {
            return doAuthenticate(request, response);
        }

        @Override
        protected AuthenticationResult restoreRequest(Request request, Session session) {
            if (!restoreAuthenticated) {
                return AuthenticationResult.FAILED;
            }
            return restoreNeedsConstraintRefresh ? AuthenticationResult.PASSED_CONSTRAINTS_NEED_REFRESH
                    : AuthenticationResult.PASSED;
        }
    }
}
