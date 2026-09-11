/*
 * (C) Copyright 2006-2025 Nuxeo (http://nuxeo.com/) and others.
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
 *      Nelson Silva
 */
package org.nuxeo.ecm.platform.oauth2.providers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.query.sql.model.Predicates;
import org.nuxeo.ecm.core.query.sql.model.QueryBuilder;
import org.nuxeo.ecm.directory.DirectoryException;
import org.nuxeo.ecm.directory.Session;
import org.nuxeo.ecm.directory.api.DirectoryQueryBuilder;
import org.nuxeo.ecm.directory.api.DirectoryService;
import org.nuxeo.runtime.api.Framework;
import org.nuxeo.runtime.model.ComponentContext;
import org.nuxeo.runtime.model.DefaultComponent;

/**
 * Implementation of the {@link OAuth2ServiceProviderRegistry}. The storage backend is a SQL Directory.
 */
public class OAuth2ServiceProviderRegistryImpl extends DefaultComponent implements OAuth2ServiceProviderRegistry {

    private static final Logger log = LogManager.getLogger(OAuth2ServiceProviderRegistryImpl.class);

    public static final String PROVIDER_EP = "providers";

    public static final String DIRECTORY_NAME = "oauth2ServiceProviders";

    public static final String SCHEMA = "oauth2ServiceProvider";

    protected Map<String, OAuth2ServiceProviderDescriptor> providers;

    protected DocumentModel getProviderDocModel(String serviceName) {
        try {
            if (StringUtils.isBlank(serviceName)) {
                log.warn("Can not find provider without a serviceName!");
                return null;
            }
            List<DocumentModel> providers = queryProviders(
                    new DirectoryQueryBuilder().fetchReferences(true)
                                               .predicate(Predicates.eq("serviceName", serviceName))
                                               .limit(1));
            return providers.isEmpty() ? null : providers.getFirst();
        } catch (DirectoryException e) {
            log.error("Unable to read provider from Directory backend", e);
            return null;
        }
    }

    @Override
    public OAuth2ServiceProvider getProvider(String serviceName) {
        DocumentModel model = getProviderDocModel(serviceName);
        return model == null ? null : buildProvider(model);
    }

    @Override
    public List<OAuth2ServiceProvider> getProviders() {
        List<DocumentModel> providers = queryProviders(new DirectoryQueryBuilder().fetchReferences(true).limit(0));
        return providers.stream().map(this::buildProvider).collect(Collectors.toList());
    }

    @Override
    public OAuth2ServiceProvider addProvider(String serviceName, String description, String tokenServerURL,
            String authorizationServerURL, String clientId, String clientSecret, List<String> scopes) {
        return addProvider(serviceName, description, tokenServerURL, authorizationServerURL, null, clientId,
                clientSecret, scopes, Boolean.TRUE);
    }

    @Override
    public OAuth2ServiceProvider addProvider(String serviceName, String description, String tokenServerURL,
            String authorizationServerURL, String userAuthorizationURL, String clientId, String clientSecret,
            List<String> scopes, Boolean isEnabled) {
        if (StringUtils.isBlank(serviceName)) {
            throw new IllegalArgumentException("The provider's service name cannot be blank!");
        }
        if (StringUtils.isBlank(authorizationServerURL)) {
            throw new IllegalArgumentException("The provider's authorization server URL cannot be blank!");
        }
        DirectoryService ds = Framework.getService(DirectoryService.class);
        try (Session session = ds.open(DIRECTORY_NAME)) {
            DocumentModel creationEntry = session.createEntryModel();
            DocumentModel entry = Framework.doPrivileged(() -> session.createEntry(creationEntry));
            entry.setProperty(SCHEMA, "serviceName", serviceName);
            entry.setProperty(SCHEMA, "description", description);
            entry.setProperty(SCHEMA, "authorizationServerURL", authorizationServerURL);
            entry.setProperty(SCHEMA, "tokenServerURL", tokenServerURL);
            entry.setProperty(SCHEMA, "userAuthorizationURL", userAuthorizationURL);
            entry.setProperty(SCHEMA, "clientId", clientId);
            entry.setProperty(SCHEMA, "clientSecret", clientSecret);
            entry.setProperty(SCHEMA, "scopes", String.join(",", scopes));
            boolean enabled = (clientId != null && clientSecret != null);
            entry.setProperty(SCHEMA, "enabled", Boolean.valueOf(enabled && (isEnabled != null && isEnabled)));
            if (!enabled) {
                log.info("OAuth2 provider for: {} is disabled because clientId and/or clientSecret are empty",
                        serviceName);
            }
            Framework.doPrivileged(() -> session.updateEntry(entry));
            return getProvider(serviceName);
        }
    }

    @Override
    public OAuth2ServiceProvider updateProvider(String serviceName, OAuth2ServiceProvider provider) {
        if (StringUtils.isBlank(provider.getServiceName())) {
            throw new IllegalArgumentException("The provider's service name cannot be blank!");
        }
        if (StringUtils.isBlank(provider.getAuthorizationServerURL())) {
            throw new IllegalArgumentException("The provider's authorization server URL cannot be blank!");
        }
        DirectoryService ds = Framework.getService(DirectoryService.class);
        try (Session session = ds.open(DIRECTORY_NAME)) {
            DocumentModel entry = getProviderDocModel(serviceName);
            entry.setProperty(SCHEMA, "serviceName", provider.getServiceName());
            entry.setProperty(SCHEMA, "description", provider.getDescription());
            entry.setProperty(SCHEMA, "authorizationServerURL", provider.getAuthorizationServerURL());
            entry.setProperty(SCHEMA, "tokenServerURL", provider.getTokenServerURL());
            entry.setProperty(SCHEMA, "userAuthorizationURL", provider.getUserAuthorizationURL());
            entry.setProperty(SCHEMA, "clientId", provider.getClientId());
            entry.setProperty(SCHEMA, "clientSecret", provider.getClientSecret());
            entry.setProperty(SCHEMA, "scopes", String.join(",", provider.getScopes()));
            boolean enabled = provider.getClientId() != null && provider.getClientSecret() != null;
            entry.setProperty(SCHEMA, "enabled", Boolean.valueOf(enabled && provider.isEnabled()));
            if (!enabled) {
                log.info("OAuth2 provider for: {} is disabled because clientId and/or clientSecret are empty",
                        serviceName);
            }
            session.updateEntry(entry);
            return getProvider(serviceName);
        }
    }

    @Override
    public void deleteProvider(String serviceName) {
        DirectoryService ds = Framework.getService(DirectoryService.class);
        try (Session session = ds.open(DIRECTORY_NAME)) {
            DocumentModel entry = getProviderDocModel(serviceName);
            session.deleteEntry(entry);
        }
    }

    @SuppressWarnings("deprecation") // deprecated since 2021.x, remove the annotation
    protected List<DocumentModel> queryProviders(QueryBuilder query) {
        DirectoryService ds = Framework.getService(DirectoryService.class);
        return Framework.doPrivileged(() -> {
            try (Session session = ds.open(DIRECTORY_NAME)) {
                return session.query(query);
            } catch (DirectoryException e) {
                log.error("Error while fetching provider directory", e);
                return List.of();
            }
        });
    }

    /**
     * Instantiates the provider merging the contribution and the directory entry
     */
    protected OAuth2ServiceProvider buildProvider(DocumentModel entry) {
        String serviceName = (String) entry.getProperty(SCHEMA, "serviceName");
        OAuth2ServiceProvider provider = instantiateProvider(serviceName);
        provider.setId((Long) entry.getProperty(SCHEMA, "id"));
        provider.setDescription((String) entry.getProperty(SCHEMA, "description"));
        provider.setAuthorizationServerURL((String) entry.getProperty(SCHEMA, "authorizationServerURL"));
        provider.setTokenServerURL((String) entry.getProperty(SCHEMA, "tokenServerURL"));
        provider.setUserAuthorizationURL((String) entry.getProperty(SCHEMA, "userAuthorizationURL"));
        provider.setClientId((String) entry.getProperty(SCHEMA, "clientId"));
        provider.setClientSecret((String) entry.getProperty(SCHEMA, "clientSecret"));
        String scopes = (String) entry.getProperty(SCHEMA, "scopes");
        provider.setScopes(StringUtils.split(scopes, ","));
        provider.setEnabled((Boolean) entry.getProperty(SCHEMA, "enabled"));
        return provider;
    }

    protected OAuth2ServiceProvider instantiateProvider(String serviceName) {
        var descriptor = providers.get(serviceName);
        if (descriptor != null) {
            try {
                var providerClass = descriptor.getProviderClass();
                var provider = providerClass.getDeclaredConstructor().newInstance();
                provider.setDescription(descriptor.getDescription());
                provider.setAuthorizationServerURL(descriptor.getAuthorizationServerURL());
                provider.setTokenServerURL(descriptor.getTokenServerURL());
                provider.setServiceName(descriptor.getName());
                provider.setClientId(descriptor.getClientId());
                provider.setClientSecret(descriptor.getClientSecret());
                provider.setScopes(descriptor.getScopes());
                provider.setEnabled(descriptor.isEnabled());
                return provider;
            } catch (ReflectiveOperationException e) {
                log.error("Failed to instantiate OAuth2ServiceProvider: {}", serviceName, e);
            }
        }
        var provider = new NuxeoOAuth2ServiceProvider();
        provider.setServiceName(serviceName);
        return provider;
    }

    @Override
    public void start(ComponentContext context) {
        // LinkedHashMap keeps contribution order so registration is deterministic (merge fn unreachable: names are
        // unique, getDescriptors() already merges by id) - NXP-33886
        providers = this.<OAuth2ServiceProviderDescriptor> getDescriptors(PROVIDER_EP)
                        .stream()
                        .filter(OAuth2ServiceProviderDescriptor::isEnabled)
                        .collect(Collectors.toMap(OAuth2ServiceProviderDescriptor::getName, Function.identity(),
                                (a, b) -> b, LinkedHashMap::new));
        // register contributed providers
        for (var descriptor : providers.values()) {
            if (getProvider(descriptor.getName()) == null) {
                try {
                    addProvider(descriptor.getName(), descriptor.getDescription(), descriptor.getTokenServerURL(),
                            descriptor.getAuthorizationServerURL(), descriptor.getClientId(),
                            descriptor.getClientSecret(), List.of(descriptor.getScopes()));
                } catch (IllegalArgumentException e) {
                    log.error("Failed to register OAuth2 provider: {}", descriptor.getName(), e);
                }
            } else {
                log.info("Provider: {} is already in the Database, XML contribution  won't overwrite it",
                        descriptor::getName);
            }
        }
    }

    @Override
    public void stop(ComponentContext context) {
        providers = null;
    }
}
