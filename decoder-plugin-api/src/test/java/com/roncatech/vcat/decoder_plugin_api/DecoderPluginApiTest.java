/*
 * vcat-d (Video Codec Acid Test)
 *
 * SPDX-FileCopyrightText: Copyright (C) 2020-2025 vcat-d authors and RoncaTech
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This file is part of vcat-d.
 *
 * vcat-d is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * You should have received a copy of the GNU General Public License
 * along with vcat-d. If not, see <https://www.gnu.org/licenses/gpl-3.0.html>.
 *
 * For proprietary/commercial use cases, a written GPL-3.0 waiver or
 * a separate commercial license is required from RoncaTech LLC.
 *
 * Contact: legal@roncatech.com
 */

package com.roncatech.vcat.decoder_plugin_api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Handler;

import androidx.media3.decoder.DecoderException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.extractor.ExtractorInput;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/** Verifies the decoder-plugin-api SPI: the API version and an IVF-capable decoder. */
public class DecoderPluginApiTest {

    @Test
    public void apiVersionIsTwoPointZero() {
        assertEquals("2.0.0", VcatDecoder.API_VERSION);
        assertEquals("2", VcatDecoder.API_VERSION.split("\\.")[0]);
    }

    // A VcatDecoder + IvfParserExtension compiles against the Media3 API and advertises its parser.
    // (IvfFileHeader.parse() is host-internal -- see VcatIvfExtractorTest.)
    @Test
    public void ivfDecoderCompilesAndAdvertisesItsParser() {
        IvfDecoder d = new IvfDecoder();
        assertTrue(d instanceof VcatDecoder);
        assertTrue(d instanceof ContainerParser);
        assertEquals("video/ivf", d.getContainerMimeType());
        List<ContainerParser> parsers = d.getSupportedContainerParsers();
        assertEquals(1, parsers.size());
        assertSame(d, parsers.get(0));
    }

    // ===== stubs =====

    /** Decoder on the SPI, IVF-capable. */
    static final class IvfDecoder implements VcatDecoder, IvfParserExtension {
        @Override public String getId() { return "test.ivf"; }
        @Override public String getDisplayName() { return "ivf"; }
        @Override public String getVersion() { return "0"; }
        @Override public String getMimeType() { return "video/av01"; }
        @Override public int ivfFourCc() { return 0x31305641; } // "AV01"
        @Override public VideoConfiguration parseHeader(ExtractorInput input, int frameSize)
                throws IOException, InterruptedException {
            return null; // never invoked here
        }
        @Override public List<ContainerParser> getSupportedContainerParsers() {
            return Collections.singletonList(this);
        }
        @Override public Renderer createVideoRenderer(
                Context context, long allowedJoiningTimeMs, Handler eventHandler,
                VideoRendererEventListener eventListener, RendererConfig config)
                throws DecoderException {
            return null; // never invoked here
        }
    }
}
