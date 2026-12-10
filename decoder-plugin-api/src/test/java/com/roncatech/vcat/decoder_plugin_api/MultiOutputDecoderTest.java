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
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.DecoderOutputBuffer;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * MultiOutputDecoder against a fake decoder that holds pictures back, the way dav1d does with frame
 * threading and vvdec does while its pipeline fills.
 */
public class MultiOutputDecoderTest {

    private static final long FRAME_US = 33_333;

    @Test
    public void framesHeldBackAreAllEmittedInOrderWithNoEmptyBuffers() throws Exception {
        // Like dav1d at 2 threads: each picture comes out 2 packets late.
        FakeDecoder d = new FakeDecoder(/* delay= */ 2, /* picturesPerPacket= */ 1, 4);
        Result r = run(d, 30, C.TIME_UNSET);
        assertEquals(30, r.times.size());
        for (int i = 0; i < 30; i++) assertEquals(i * FRAME_US, (long) r.times.get(i));
        assertTrue("end of stream reached", r.endOfStream);
        assertEquals(0, r.skipped);
        d.release();
    }

    @Test
    public void endOfStreamDrainsEveryHeldPicture() throws Exception {
        // Like vvdec: 14 pictures held. SimpleDecoder lost all 14 at end of stream.
        FakeDecoder d = new FakeDecoder(14, 1, 8);
        Result r = run(d, 40, C.TIME_UNSET);
        assertEquals(40, r.times.size());
        assertTrue(r.endOfStream);
        d.release();
    }

    @Test
    public void onePacketCanYieldSeveralPictures() throws Exception {
        // Like AV2 alt-ref: 2 shown pictures per packet.
        FakeDecoder d = new FakeDecoder(0, 2, 12);
        Result r = run(d, 20, C.TIME_UNSET);
        assertEquals(40, r.times.size());
        assertTrue(r.endOfStream);
        d.release();
    }

    @Test
    public void picturesBeforeTheOutputStartAreSkippedNotEmitted() throws Exception {
        FakeDecoder d = new FakeDecoder(2, 1, 4);
        Result r = run(d, 30, /* outputStartTimeUs= */ 10 * FRAME_US);
        assertEquals(20, r.times.size());
        assertEquals(10 * FRAME_US, (long) r.times.get(0));
        assertEquals(10, r.skipped);
        assertTrue(r.endOfStream);
        d.release();
    }

    // ---- harness ----

    static final class Result {
        final List<Long> times = new ArrayList<>();
        boolean endOfStream;
        int skipped;
    }

    private static Result run(FakeDecoder d, int packets, long outputStartTimeUs) throws Exception {
        d.setOutputStartTimeUs(outputStartTimeUs);
        Result r = new Result();
        int sent = 0;
        boolean eosSent = false;
        long deadline = System.currentTimeMillis() + 5_000;
        while (!r.endOfStream) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("timed out");
            if (!eosSent) {
                DecoderInputBuffer in = d.dequeueInputBuffer();
                if (in != null) {
                    if (sent < packets) {
                        in.timeUs = sent * FRAME_US;
                        sent++;
                    } else {
                        in.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                        eosSent = true;
                    }
                    d.queueInputBuffer(in);
                }
            }
            TestOutput out = d.dequeueOutputBuffer();
            if (out == null) { Thread.sleep(1); continue; }
            r.skipped += out.skippedOutputBufferCount;
            if (out.isEndOfStream()) r.endOfStream = true;
            else { assertTrue("no empty buffers", out.hasPicture); r.times.add(out.timeUs); }
            out.release();
        }
        return r;
    }

    static final class TestOutput extends DecoderOutputBuffer {
        private final FakeDecoder owner;
        boolean hasPicture;
        TestOutput(FakeDecoder owner) { this.owner = owner; }
        @Override public void clear() { super.clear(); hasPicture = false; }
        @Override public void release() { owner.releaseOutputBuffer(this); }
    }

    /** Emits each packet's pictures {@code delay} packets late; drains everything at end of stream. */
    static final class FakeDecoder
            extends MultiOutputDecoder<DecoderInputBuffer, TestOutput, DecoderException> {
        private final int delay;
        private final int picturesPerPacket;
        private final ArrayDeque<Long> held = new ArrayDeque<>();
        private final ArrayDeque<Long> ready = new ArrayDeque<>();
        private boolean eos;

        FakeDecoder(int delay, int picturesPerPacket, int outputBuffers) {
            super(new DecoderInputBuffer[4], new TestOutput[outputBuffers], "fake-dec");
            this.delay = delay;
            this.picturesPerPacket = picturesPerPacket;
        }

        @Override public String getName() { return "fake"; }
        @Override protected DecoderInputBuffer createInputBuffer() {
            return new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED);
        }
        @Override protected TestOutput createOutputBuffer() { return new TestOutput(this); }
        @Override protected DecoderException createUnexpectedDecodeException(Throwable e) {
            return new DecoderException("unexpected", e);
        }
        @Override protected void releaseOutputBuffer(TestOutput out) { super.releaseOutputBuffer(out); }

        @Override protected DecoderException sendInput(DecoderInputBuffer in, boolean reset) {
            if (in.isEndOfStream()) { eos = true; return null; }
            for (int i = 0; i < picturesPerPacket; i++) {
                held.addLast(in.timeUs * picturesPerPacket + i * FRAME_US);
            }
            while (held.size() > delay * picturesPerPacket) ready.addLast(held.removeFirst());
            return null;
        }

        @Override protected boolean fillOutput(TestOutput out) {
            if (eos) while (!held.isEmpty()) ready.addLast(held.removeFirst());
            if (!ready.isEmpty()) {
                out.timeUs = ready.removeFirst();
                out.hasPicture = true;
                return true;
            }
            if (eos) { out.addFlag(C.BUFFER_FLAG_END_OF_STREAM); return true; }
            return false;
        }
    }
}
