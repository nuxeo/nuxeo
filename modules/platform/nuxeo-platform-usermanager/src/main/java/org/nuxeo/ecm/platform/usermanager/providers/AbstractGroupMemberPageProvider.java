/*
 * (C) Copyright 2016-2018 Nuxeo (http://nuxeo.com/) and others.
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
 *     "Guillaume Renard"
 */

package org.nuxeo.ecm.platform.usermanager.providers;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import javax.annotation.Nonnull;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.nuxeo.ecm.core.api.DocumentModel;
import org.nuxeo.ecm.core.api.DocumentModelList;
import org.nuxeo.ecm.core.api.NuxeoGroup;
import org.nuxeo.ecm.directory.SizeLimitExceededException;
import org.nuxeo.ecm.platform.query.api.AbstractPageProvider;
import org.nuxeo.ecm.platform.query.api.PageProvider;
import org.nuxeo.ecm.platform.usermanager.UserManager;
import org.nuxeo.runtime.api.Framework;

/**
 * @since 8.2
 */
public abstract class AbstractGroupMemberPageProvider<T> extends AbstractPageProvider<T> implements PageProvider<T> {

    private static final Logger log = LogManager.getLogger(AbstractGroupMemberPageProvider.class);

    private static final long serialVersionUID = 1L;

    protected static int safeLongToInt(long l) {
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(l + " cannot be cast to int without changing its value.");
        }
        return (int) l;
    }

    protected UserManager userManager;

    protected List<T> currentPage;

    @Override
    public List<T> getCurrentPage() {
        if (currentPage == null) {
            currentPage = new ArrayList<>();
            NuxeoGroup group = (NuxeoGroup) getParameters()[0];
            String query = null;
            if (getParameters().length > 1) {
                // blank matches every directory entry: treat it as no query
                query = StringUtils.trimToNull((String) getParameters()[1]);
            }
            List<String> members = getMembers(group);

            if (query != null && !"*".equals(query)) {
                members = filterMembers(members, query);
            }

            long size = members.size();
            long offset = Math.min(Math.max(getCurrentPageOffset(), 0), size);
            long limit = Math.min(Math.max(offset + getPageSize(), offset), size);

            for (String member : members.subList(safeLongToInt(offset), safeLongToInt(limit))) {
                T object = getMember(member);
                if (object != null) {
                    currentPage.add(object);
                }
            }

            setResultsCount(size);
        }
        return currentPage;
    }

    /**
     * Retains the members matching the given pattern, on their directory's search fields or on their id.
     *
     * @since 2025.25
     */
    protected List<String> filterMembers(List<String> members, @Nonnull String query) {
        String lowerCaseQuery = query.toLowerCase();
        // id prefix matching predates 2025.25: keeps members findable by id whatever the directory searches on
        Predicate<String> matches;
        try {
            Set<String> matchingIds = searchMemberIds(query);
            matches = id -> matchingIds.contains(id) || id.toLowerCase().startsWith(lowerCaseQuery);
        } catch (SizeLimitExceededException e) {
            log.warn("Too many entries matching: {}, matching the members on their id only", query, e);
            matches = id -> id.toLowerCase().startsWith(lowerCaseQuery);
        }
        return members.stream().filter(matches).toList();
    }

    /**
     * Returns the ids of the directory entries matching the given pattern.
     * <p>
     * Returns none by default, leaving {@link #filterMembers} to match on the id only; override to match on the
     * directory search fields.
     *
     * @throws SizeLimitExceededException if the matching entries cannot all be returned
     * @since 2025.25
     */
    protected Set<String> searchMemberIds(@Nonnull String query) {
        return Set.of();
    }

    /**
     * Collects the ids of the given directory entries.
     *
     * @throws SizeLimitExceededException if the directory truncated the entries: an incomplete set would silently drop
     *             matching members from the page
     * @since 2025.25
     */
    protected Set<String> collectIds(DocumentModelList entries, Function<DocumentModel, String> idExtractor) {
        if (entries.totalSize() == UNKNOWN_SIZE_AFTER_QUERY) {
            throw new SizeLimitExceededException("Directory search results have been truncated");
        }
        return entries.stream().map(idExtractor).collect(Collectors.toSet());
    }

    protected abstract List<String> getMembers(NuxeoGroup group);

    protected abstract T getMember(String id);

    @Override
    public long getPageLimit() {
        long pageSize = getPageSize();
        if (pageSize == 0) {
            return 0;
        }
        return ((NuxeoGroup) getParameters()[0]).getMemberGroups().size() / pageSize;
    }

    @Override
    public boolean isSortable() {
        return false;
    }

    @Override
    protected void pageChanged() {
        currentPage = null;
        super.pageChanged();
    }

    protected UserManager getUserManager() {
        if (userManager == null) {
            userManager = Framework.getService(UserManager.class);
        }
        return userManager;
    }
}
