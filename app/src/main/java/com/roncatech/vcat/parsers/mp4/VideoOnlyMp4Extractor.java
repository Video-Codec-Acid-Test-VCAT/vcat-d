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

package com.roncatech.vcat.parsers.mp4;

import androidx.media3.common.C;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.text.SubtitleParser;

import java.io.IOException;

/**
 * Media3's MP4 extractor with audio never published.
 *
 * <p>Until vcat-d 0.4.0 this package held a fork of ExoPlayer 2.19.1's MP4 extractor (12 files),
 * kept for two changes: a hook that let the vvdec plugin parse VVC sample entries, and never
 * publishing audio tracks. Media3 1.11 parses VVC natively ({@code vvc1}/{@code vvi1} with
 * {@code vvcC}, MIME {@code video/vvc}, parameter sets with start codes in
 * {@code Format.initializationData}), so the hook is gone and this class keeps only the second.
 *
 * <p>Audio is never published because VCAT measures video decode, and an audio renderer costs
 * real power: a silent audio clock once cost 38% of battery life (DIFF_SUMMARY, 2026-10-01).
 * {@code StrictRenderersFactoryV2} builds no audio renderer either; this keeps audio tracks from
 * reaching the player at all. Their samples go to a {@link DiscardingTrackOutput}.
 */
public final class VideoOnlyMp4Extractor implements Extractor {

    private final Mp4Extractor delegate =
            new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA);

    @Override
    public boolean sniff(ExtractorInput input) throws IOException {
        return delegate.sniff(input);
    }

    @Override
    public void init(ExtractorOutput output) {
        delegate.init(new ExtractorOutput() {
            @Override
            public TrackOutput track(int id, int type) {
                return type == C.TRACK_TYPE_AUDIO ? new DiscardingTrackOutput() : output.track(id, type);
            }

            @Override
            public void endTracks() {
                output.endTracks();
            }

            @Override
            public void seekMap(SeekMap seekMap) {
                output.seekMap(seekMap);
            }
        });
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        return delegate.read(input, seekPosition);
    }

    @Override
    public void seek(long position, long timeUs) {
        delegate.seek(position, timeUs);
    }

    @Override
    public void release() {
        delegate.release();
    }

    @Override
    public Extractor getUnderlyingImplementation() {
        return delegate;
    }
}
