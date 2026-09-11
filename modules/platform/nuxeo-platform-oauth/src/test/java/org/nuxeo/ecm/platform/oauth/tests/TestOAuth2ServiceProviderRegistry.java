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
 *     Thomas Roger
 */
package org.nuxeo.ecm.platform.oauth.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import jakarta.inject.Inject;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.ecm.platform.oauth2.providers.OAuth2ServiceProviderRegistry;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;

/**
 * @since 2025.25
 */
@RunWith(FeaturesRunner.class)
@Features(OAuthFeature.class)
@Deploy("org.nuxeo.ecm.platform.oauth.test:OSGI-INF/test-oauth2-invalid-provider-contrib.xml")
public class TestOAuth2ServiceProviderRegistry {

    @Inject
    protected OAuth2ServiceProviderRegistry registry;

    /**
     * An invalid provider contribution (missing authorizationServerURL) must not prevent other providers from the same
     * contribution from registering.
     * <p>
     * The invalid provider is declared first in the deployed contribution: without per-provider isolation in
     * {@code OAuth2ServiceProviderRegistryImpl.start()}, its failure would stop the valid one from registering.
     */
    @Test
    public void invalidProviderDoesNotPreventOthersFromRegistering() {
        assertNotNull(registry.getProvider("TestingValidOAuth2Provider"));
        assertNull(registry.getProvider("TestingInvalidOAuth2Provider"));
    }

}
