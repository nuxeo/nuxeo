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
package org.nuxeo.ecm.platform.usermanager.providers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.Before;
import org.junit.Test;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.api.NuxeoGroup;
import org.nuxeo.ecm.platform.query.api.PageProvider;
import org.nuxeo.ecm.platform.query.api.PageProviderService;
import org.nuxeo.ecm.platform.query.api.PageProviderSpec;
import org.nuxeo.ecm.platform.usermanager.UserManagerTestCase;
import org.nuxeo.runtime.test.runner.Deploy;

/**
 * @since 2025.25
 */
@Deploy("org.nuxeo.ecm.platform.usermanager.tests:test-usermanagerimpl/directory-config.xml")
public class TestGroupMemberGroupsPageProvider extends UserManagerTestCase {

    protected static final String PROVIDER_NAME = "nuxeo_group_member_groups_listing";

    protected static final String GROUP_NAME = "group1";

    @Inject
    protected PageProviderService ppService;

    @Before
    public void initGroups() {
        userManager.createGroup(createGroup("group2", "Marketing"));
        userManager.createGroup(createGroup("group3", "Sales"));
        DocumentModel group = createGroup(GROUP_NAME, "All Teams");
        group.setProperty("group", "subGroups", List.of("group2", "group3"));
        userManager.createGroup(group);
    }

    @Test
    public void testAllMemberGroupsAreReturnedWithoutQuery() {
        assertEquals(List.of("group2", "group3"), getMemberGroupNames(null));
        assertEquals(List.of("group2", "group3"), getMemberGroupNames(""));
        assertEquals(List.of("group2", "group3"), getMemberGroupNames("*"));
        // blank must not reach the directory, where it matches everything
        assertEquals(List.of("group2", "group3"), getMemberGroupNames(" "));
    }

    @Test
    public void testMatchOnGroupName() {
        assertEquals(List.of("group2"), getMemberGroupNames("group2"));
        assertEquals(List.of("group2", "group3"), getMemberGroupNames("group"));
    }

    @Test
    public void testMatchOnGroupLabel() {
        assertEquals(List.of("group2"), getMemberGroupNames("Marketing"));
        assertEquals(List.of("group3"), getMemberGroupNames("Sales"));
    }

    @Test
    public void testMatchIsCaseInsensitive() {
        assertEquals(List.of("group2"), getMemberGroupNames("mARKETING"));
    }

    @Test
    public void testNonMemberGroupsAreNotReturned() {
        // from the group directory CSV, not a sub-group of group1
        assertTrue(getMemberGroupNames("administrators").isEmpty());
    }

    @Test
    public void testResultsCountIsThatOfTheFilteredMemberGroups() {
        var pageProvider = getPageProvider("Marketing");
        assertEquals(1, pageProvider.getCurrentPage().size());
        assertEquals(1, pageProvider.getResultsCount());
    }

    protected DocumentModel createGroup(String groupName, String groupLabel) {
        DocumentModel group = userManager.getBareGroupModel();
        group.setProperty("group", "groupname", groupName);
        group.setProperty("group", "grouplabel", groupLabel);
        return group;
    }

    protected List<String> getMemberGroupNames(String query) {
        return getPageProvider(query).getCurrentPage().stream().map(NuxeoGroup::getName).sorted().toList();
    }

    @SuppressWarnings("unchecked")
    protected PageProvider<NuxeoGroup> getPageProvider(String query) {
        return (PageProvider<NuxeoGroup>) ppService.getPageProvider(
                PageProviderSpec.builder(PROVIDER_NAME).parameters(userManager.getGroup(GROUP_NAME), query).build());
    }
}
