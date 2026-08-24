/*
 * (C) Copyright 2017 Nuxeo SA (http://nuxeo.com/) and others.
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
 *     bdelbosc
 */
package org.nuxeo.runtime.stream.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.nuxeo.lib.stream.codec.NoCodec.NO_CODEC;

import java.util.EnumSet;

import jakarta.inject.Inject;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.nuxeo.lib.stream.codec.Codec;
import org.nuxeo.lib.stream.computation.Record;
import org.nuxeo.runtime.codec.CodecService;
import org.nuxeo.runtime.stream.RuntimeStreamFeature;
import org.nuxeo.runtime.test.runner.Features;
import org.nuxeo.runtime.test.runner.FeaturesRunner;

/**
 * @since 10.2
 */
@RunWith(FeaturesRunner.class)
@Features(RuntimeStreamFeature.class)
public class TestCodecService {

    @Inject
    public CodecService service;

    @Test
    public void testService() {
        assertNotNull(service);
    }

    @Test
    public void testCodec() throws Exception {
        Record record = Record.of("key", "value".getBytes("UTF-8"));
        record.setFlags(EnumSet.of(Record.Flag.COMMIT, Record.Flag.POISON_PILL));
        record.setCausalityMarker("t:42");

        Codec<Record> codec = service.getCodec("java", Record.class);
        checkCodec(record, codec, 97);
        codec = service.getCodec("avro", Record.class);
        checkCodec(record, codec, 39);
        codec = service.getCodec("avroBinary", Record.class);
        checkCodec(record, codec, 29);
        codec = service.getCodec("avroJson", Record.class);
        checkCodec(record, codec, 163);

        codec = service.getCodec("java", Record.class);
        checkCodec(record, codec, 97);

        codec = service.getCodec("legacy", Record.class);
        assertEquals(NO_CODEC, codec);
    }

    private void checkCodec(Record src, Codec<Record> codec, int expectedSize) {
        assertNotNull(codec);
        byte[] data = codec.encode(src);
        Record dest = codec.decode(data);
        assertEquals(src, dest);
        // Record.equals does not compare the causality marker, so assert it survives the round trip explicitly
        assertEquals(src.getCausalityMarker(), dest.getCausalityMarker());
        assertEquals(expectedSize, data.length);
    }
}
