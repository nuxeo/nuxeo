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
import java.util.Set;

import javax.inject.Inject;

import org.junit.Before;
import org.junit.Test;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.api.NuxeoGroup;
import org.nuxeo.ecm.core.api.NuxeoPrincipal;
import org.nuxeo.ecm.core.storage.sql.IgnoreNonPostgreSQL;
import org.nuxeo.ecm.directory.SizeLimitExceededException;
import org.nuxeo.ecm.platform.query.api.PageProvider;
import org.nuxeo.ecm.platform.query.api.PageProviderService;
import org.nuxeo.ecm.platform.query.api.PageProviderSpec;
import org.nuxeo.ecm.platform.usermanager.UserManagerTestCase;
import org.nuxeo.runtime.mongodb.IgnoreNoMongoDB;
import org.nuxeo.runtime.test.runner.ConditionalIgnoreRule;
import org.nuxeo.runtime.test.runner.Deploy;
import org.nuxeo.runtime.test.runner.HotDeployer;

/**
 * @since 2025.25
 */
@Deploy("org.nuxeo.ecm.platform.usermanager.tests:test-usermanagerimpl/directory-config.xml")
public class TestGroupMemberUsersPageProvider extends UserManagerTestCase {

    protected static final String PROVIDER_NAME = "nuxeo_group_member_users_listing";

    protected static final String GROUP_NAME = "group1";

    @Inject
    protected PageProviderService ppService;

    @Inject
    protected HotDeployer hotDeployer;

    @Before
    public void initGroupAndUsers() {
        userManager.createGroup(createGroup(GROUP_NAME));
        userManager.createUser(createUser("jdoe", "John", "Doe", GROUP_NAME));
        userManager.createUser(createUser("bdoe", "Bree", "Doe", GROUP_NAME));
        userManager.createUser(createUser("jsmith", "Jane", "Smith", GROUP_NAME));
        // matches a "Do" search but is not a member
        userManager.createUser(createUser("jdonald", "Jack", "Donald", null));
    }

    @Test
    public void testAllMembersAreReturnedWithoutQuery() {
        assertEquals(List.of("bdoe", "jdoe", "jsmith"), getMemberUsernames(null));
        assertEquals(List.of("bdoe", "jdoe", "jsmith"), getMemberUsernames(""));
        assertEquals(List.of("bdoe", "jdoe", "jsmith"), getMemberUsernames("*"));
        // blank must not reach the directory, where it matches everything
        assertEquals(List.of("bdoe", "jdoe", "jsmith"), getMemberUsernames(" "));
    }

    @Test
    public void testMatchOnUsername() {
        assertEquals(List.of("jdoe"), getMemberUsernames("jdoe"));
        assertEquals(List.of("jdoe", "jsmith"), getMemberUsernames("j"));
    }

    @Test
    public void testMatchOnFirstName() {
        assertEquals(List.of("jdoe"), getMemberUsernames("John"));
        assertEquals(List.of("bdoe"), getMemberUsernames("Bree"));
    }

    @Test
    public void testMatchOnLastName() {
        assertEquals(List.of("bdoe", "jdoe"), getMemberUsernames("Doe"));
        assertEquals(List.of("jsmith"), getMemberUsernames("Smith"));
    }

    @Test
    public void testMatchIsCaseInsensitive() {
        assertEquals(List.of("bdoe", "jdoe"), getMemberUsernames("dOE"));
        assertEquals(List.of("jdoe"), getMemberUsernames("JOHN"));
    }

    @Test
    public void testNonMembersAreNotReturned() {
        assertEquals(List.of("bdoe", "jdoe"), getMemberUsernames("Do"));
        assertTrue(getMemberUsernames("Jack").isEmpty());
    }

    @Test
    public void testResultsCountIsThatOfTheFilteredMembers() {
        var pageProvider = getPageProvider("Doe");
        assertEquals(2, pageProvider.getCurrentPage().size());
        assertEquals(2, pageProvider.getResultsCount());

        pageProvider = getPageProvider("zzz");
        assertTrue(pageProvider.getCurrentPage().isEmpty());
        assertEquals(0, pageProvider.getResultsCount());
    }

    @Test
    public void testPaginationOfTheFilteredMembers() {
        var pageProvider = getPageProvider("Doe");
        pageProvider.setPageSize(1);
        assertEquals(1, pageProvider.getCurrentPage().size());
        assertEquals(2, pageProvider.getResultsCount());

        pageProvider.setCurrentPageIndex(1);
        assertEquals(1, pageProvider.getCurrentPage().size());

        // a client keeping its page index while the keyword is typed can end up past the filtered members
        pageProvider.setCurrentPageIndex(10);
        assertTrue(pageProvider.getCurrentPage().isEmpty());
        assertEquals(2, pageProvider.getResultsCount());
    }

    @Test
    public void testPageOffsetBeyondTheFilteredMembers() {
        // username prefix, so only the offset clamping is under test
        var pageProvider = getPageProvider("jdoe");
        pageProvider.setPageSize(1);
        pageProvider.setCurrentPageIndex(5);
        assertTrue(pageProvider.getCurrentPage().isEmpty());
        assertEquals(1, pageProvider.getResultsCount());
    }

    @Test
    @ConditionalIgnoreRule.Ignore(condition = IgnoreNonPostgreSQL.class, cause = "SQL-only test variant")
    public void testMatchHonorsSubanySubstringMatchTypeSQL() throws Exception {
        deploySubanyAndReinitFixture(
                "org.nuxeo.ecm.platform.usermanager.tests:test-usermanager-user-directory-substring-match-subany-sql.xml");
        assertSubanyMatch();
    }

    @Test
    @ConditionalIgnoreRule.Ignore(condition = IgnoreNoMongoDB.class, cause = "MongoDB-only test variant")
    public void testMatchHonorsSubanySubstringMatchTypeMongoDB() throws Exception {
        deploySubanyAndReinitFixture(
                "org.nuxeo.ecm.platform.usermanager.tests:test-usermanager-user-directory-substring-match-subany-mongodb.xml");
        assertSubanyMatch();
    }

    /** The hot deploy resets the directories, so the members have to be created again afterwards. */
    protected void deploySubanyAndReinitFixture(String contribution) throws Exception {
        hotDeployer.deploy(contribution);
        initGroupAndUsers();
    }

    @Test
    public void testMembersAreMatchedOnTheirIdWhenTheSearchIsUnusable() {
        var pageProvider = new GroupMemberUsersPageProvider() {
            @Override
            protected Set<String> searchMemberIds(String query) {
                throw new SizeLimitExceededException("too many entries");
            }
        };
        List<String> members = List.of("jdoe", "bdoe", "jsmith");
        assertEquals(List.of("jdoe"), pageProvider.filterMembers(members, "jd"));
        assertTrue(pageProvider.filterMembers(members, "Doe").isEmpty());

        // not overriding searchMemberIds at all keeps the pre-2025.25 id matching
        var idOnlyPageProvider = new AbstractGroupMemberPageProvider<NuxeoPrincipal>() {

            @Override
            protected List<String> getMembers(NuxeoGroup group) {
                return group.getMemberUsers();
            }

            @Override
            protected NuxeoPrincipal getMember(String id) {
                return getUserManager().getPrincipal(id);
            }
        };
        assertEquals(List.of("jdoe"), idOnlyPageProvider.filterMembers(members, "jd"));
        assertTrue(idOnlyPageProvider.filterMembers(members, "Doe").isEmpty());
    }

    protected void assertSubanyMatch() {
        // "oe" is an infix of the "Doe" last name and of both usernames
        assertEquals(List.of("bdoe", "jdoe"), getMemberUsernames("oe"));
        // still bounded to the members: only non-member Jack Donald has "on" in his last name
        assertTrue(getMemberUsernames("on").isEmpty());
    }

    protected DocumentModel createGroup(String groupName) {
        DocumentModel group = userManager.getBareGroupModel();
        group.setProperty("group", "groupname", groupName);
        return group;
    }

    protected DocumentModel createUser(String username, String firstName, String lastName, String groupName) {
        DocumentModel user = userManager.getBareUserModel();
        user.setProperty("user", "username", username);
        user.setProperty("user", "firstName", firstName);
        user.setProperty("user", "lastName", lastName);
        if (groupName != null) {
            user.setProperty("user", "groups", List.of(groupName));
        }
        return user;
    }

    protected List<String> getMemberUsernames(String query) {
        return getPageProvider(query).getCurrentPage().stream().map(NuxeoPrincipal::getName).sorted().toList();
    }

    @SuppressWarnings("unchecked")
    protected PageProvider<NuxeoPrincipal> getPageProvider(String query) {
        return (PageProvider<NuxeoPrincipal>) ppService.getPageProvider(
                PageProviderSpec.builder(PROVIDER_NAME).parameters(userManager.getGroup(GROUP_NAME), query).build());
    }
}
