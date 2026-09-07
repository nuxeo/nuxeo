/*
 * (C) Copyright 2014-2026 Nuxeo (http://nuxeo.com/) and others.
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
 *     Maxime Hilaire
 */
package org.nuxeo.ecm.core.cache;

import static org.apache.commons.lang3.ObjectUtils.getIfNull;
import static org.apache.commons.lang3.StringUtils.isBlank;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;

import org.nuxeo.common.utils.DurationUtils;
import org.nuxeo.common.xmap.annotation.XNode;
import org.nuxeo.common.xmap.annotation.XNodeMap;
import org.nuxeo.common.xmap.annotation.XObject;
import org.nuxeo.runtime.model.Descriptor;

/**
 * Descriptor of cache contrib
 *
 * @since 6.0
 */
@XObject("cache")
public class CacheDescriptor implements Descriptor {

    /** Default TTL in minutes. */
    public static final long DEFAULT_TTL = 1;

    /**
     * Default max size
     *
     * @since 9.3
     * @deprecated since 2025.18, the default is now given by contribution
     */
    @Deprecated(since = "2025.18", forRemoval = true)
    public static final long DEFAULT_MAX_SIZE = 100;

    /**
     * Maximum number of entries the cache may contain.
     *
     * @since 9.3
     */
    public static final String OPTION_MAX_SIZE = "maxSize";

    /** @since 9.3 */
    public static final String OPTION_CONCURRENCY_LEVEL = "concurrencyLevel";

    @XNode("@name")
    public String name;

    @XNode("@copy")
    protected String copy;

    @XNode("@remove")
    public boolean remove;

    @XNode("@class")
    protected Class<? extends CacheManagement> klass;

    private Duration ttl;

    @XNodeMap(value = "option", key = "@name", type = HashMap.class, componentType = String.class)
    public Map<String, String> options = new HashMap<>();

    @Override
    public String getId() {
        return name;
    }

    @Override
    public String getCopyId() {
        return copy;
    }

    /**
     * @deprecated since 2025.25, use {@link #getTTLAsDuration()} instead
     */
    @Deprecated(since = "2025.25", forRemoval = true)
    public long getTTL() {
        return getIfNull(ttl, Duration.ofMinutes(DEFAULT_TTL)).toMinutes();
    }

    /**
     * @deprecated since 2025.25, use {@link #setTTL(Duration)} instead
     */
    @Deprecated(since = "2025.25", forRemoval = true)
    public void setTTL(Long value) {
        ttl = value == null ? null : Duration.ofMinutes(value);
    }

    /**
     * Returns the TTL of this cache.
     *
     * @since 2025.25
     */
    public Duration getTTLAsDuration() {
        return getIfNull(ttl, Duration.ofMinutes(DEFAULT_TTL));
    }

    /**
     * Sets the TTL of this cache.
     *
     * @since 2025.25
     */
    public void setTTL(Duration value) {
        ttl = value;
    }

    /**
     * Sets the TTL of this cache from the {@code ttl} XML element, accepting either a {@link Duration} format (see
     * {@link DurationUtils#parse(String)}) or, for backward compatibility, a plain number of minutes.
     * <p>
     * Both behaviors are handled by this single setter only because some {@code ttl} XML contributions still use the
     * legacy plain-number-of-minutes format. XMap can already deserialize a {@link Duration} field directly (see
     * {@code XValueFactory.DURATION}), so once every contribution is migrated to the {@link Duration} format, this
     * setter can be removed in favor of annotating the {@code ttl} field directly with {@code @XNode("ttl")}.
     *
     * @deprecated since 2025.25, to be removed once every {@code ttl} XML contribution uses the {@link Duration}
     *             format, in favor of a {@code @XNode("ttl")}-annotated {@link Duration} field
     */
    @Deprecated(since = "2025.25", forRemoval = true)
    @XNode("ttl")
    protected void setTTL(String value) {
        if (isBlank(value)) {
            ttl = null;
            return;
        }
        try {
            ttl = DurationUtils.parse(value);
        } catch (DateTimeParseException e) {
            // backward compatibility: a plain number is interpreted as a number of minutes
            ttl = Duration.ofMinutes(Long.parseLong(value));
        }
    }

    @Override
    public Descriptor merge(Descriptor o) {
        CacheDescriptor other = (CacheDescriptor) o;
        CacheDescriptor merged = new CacheDescriptor();
        merged.name = getIfNull(other.name, name);
        merged.copy = getIfNull(other.copy, copy);
        merged.remove = other.remove;
        merged.ttl = getIfNull(other.ttl, ttl);
        merged.klass = getIfNull(other.klass, klass);
        merged.options.putAll(options);
        merged.options.putAll(other.options);
        return merged;
    }

    @Override
    public boolean doesRemove() {
        return remove;
    }

}
