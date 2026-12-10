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
 * vcat-d is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with vcat-d. If not, see <https://www.gnu.org/licenses/gpl-3.0.html>.
 *
 * For proprietary/commercial use cases, a written GPL-3.0 waiver or
 * a separate commercial license is required from RoncaTech LLC.
 *
 * All vcat-d artwork is owned exclusively by RoncaTech LLC. Use of vcat-d logos
 * and artwork is permitted for the purpose of discussing, documenting,
 * or promoting vcat-d itself. Any other use requires prior written permission
 * from RoncaTech LLC.
 *
 * Contact: legal@roncatech.com
 */

package com.roncatech.vcat.decoder_plugin_api;

import android.content.Context;
import android.os.Handler;

import androidx.media3.exoplayer.Renderer;
import androidx.media3.decoder.DecoderException;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

import java.util.Collections;
import java.util.List;

/**
 * Android SPI for a single-codec decoder.
 *
 * <p>A decoder declares its codec once ({@link #getMimeType()}) and the container parsers it can
 * be driven from ({@link #getSupportedContainerParsers()}), decoupling the codec from the
 * delivery container.
 *
 * <p>API 2.0.0 moved to AndroidX Media3 (from ExoPlayer 2.19.1). Every Media3 type in this API is
 * provided by the host at run time, so a plugin must be built against the same major version of
 * this API as the host; the host checks the {@code pluginApi} field of the plugin's
 * {@code assets/plugin-manifest.json} against {@link #API_VERSION} before loading any of its
 * classes.
 */
public interface VcatDecoder {

    /**
     * Version of this API. A plugin records the version it was built against in its manifest's
     * {@code pluginApi} field; the host refuses a plugin whose major version differs from its own.
     */
    String API_VERSION = "2.0.0";

    String getId();
    String getDisplayName();
    String getVersion();
    String getMimeType();

    List<ContainerParser> getSupportedContainerParsers();

    /**
     * Creates the decoder's renderer for a run.
     *
     * <p>{@code config} carries the run conditions: threads and the frame-drop thresholds. The
     * renderer must extend {@link VcatDecoderVideoRenderer} and pass {@code config} to it, so the
     * host's single drop policy applies; a plugin must not implement its own. Decoders that can
     * hold pictures back (frame threading, reordering, alt-ref) should extend
     * {@link MultiOutputDecoder}, which emits only real pictures and drains at end of stream.
     */
    Renderer createVideoRenderer(
            Context context,
            long allowedJoiningTimeMs,
            Handler eventHandler,
            VideoRendererEventListener eventListener,
            RendererConfig config
    ) throws DecoderException;

    default boolean supports(String mime) {
        return getMimeType().equals(mime);
    }

    default List<String> getExtended(String key) {
        return Collections.emptyList();
    }
}
