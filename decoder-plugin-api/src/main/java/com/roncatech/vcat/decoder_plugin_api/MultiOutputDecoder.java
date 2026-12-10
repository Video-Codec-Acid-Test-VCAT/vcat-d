/*
 * vcat-d (Video Codec Acid Test)
 *
 * SPDX-FileCopyrightText: Copyright (C) 2020-2026 vcat-d authors and RoncaTech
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

import androidx.media3.common.C;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.DecoderOutputBuffer;

import java.util.ArrayDeque;

/**
 * A {@link Decoder} that emits only real pictures, as many per input as the decoder has ready, and
 * drains the decoder at end of stream. Software decoder plugins extend this instead of Media3's
 * {@code SimpleDecoder}.
 *
 * <p>{@code SimpleDecoder} pairs every input buffer with exactly one output buffer, and never calls
 * the subclass for the end-of-stream buffer. Every VCAT decoder that holds pictures back loses
 * frames to that model:
 * <ul>
 *   <li><b>AV2 with alt-ref</b> yields more pictures than packets (1.72-1.86x measured), so under a
 *       1:1 cap only 54-58% of frames could reach the screen.</li>
 *   <li><b>dav1d / rav1d with frame threading</b> hold pictures while the pipeline fills (2 at 2
 *       threads, 3 at 8). The first inputs of each clip produced empty outputs, counted as dropped
 *       frames, and the pictures still held at end of stream were never drained (SM-S938U1: CLOSE
 *       stats decoded=3600 pics_out=3598 per clip).</li>
 *   <li><b>vvdec</b> holds 14 pictures per clip on the benchmark streams; they were never drained
 *       (CLOSE stats displayed=3586 per 3600-frame clip).</li>
 * </ul>
 *
 * <p>The worker loop prefers draining: whenever a free output buffer and a ready picture exist it
 * emits, and it consumes an input buffer only when the decoder has nothing left to give. The
 * subclass splits decoding into {@link #sendInput} (hand a packet, or the end-of-stream signal, to
 * the decoder; produce nothing) and {@link #fillOutput} (take the next ready picture, or report end
 * of stream once the decoder is drained).
 *
 * <p>Pictures earlier than the output start time ({@link #setOutputStartTimeUs}, set by the renderer
 * after a reset) are released as skipped, not emitted, and their count is carried on the next
 * emitted buffer -- the same accounting as Media3's {@code SimpleDecoder}. This replaces ExoPlayer
 * 2.x's per-packet decode-only flag, which is wrong for alt-ref, where one packet yields several
 * pictures that are not all before the start time.
 */
public abstract class MultiOutputDecoder<I extends DecoderInputBuffer,
                                         O extends DecoderOutputBuffer,
                                         E extends DecoderException>
        implements Decoder<I, O, E> {

    private final Thread thread;
    private final Object lock = new Object();

    private final ArrayDeque<I> queuedInputBuffers = new ArrayDeque<>();
    private final ArrayDeque<O> queuedOutputBuffers = new ArrayDeque<>();
    private final I[] availableInputBuffers;
    private final O[] availableOutputBuffers;
    private int availableInputBufferCount;
    private int availableOutputBufferCount;

    private I dequeuedInputBuffer;
    private E exception;
    private boolean flushed;
    private boolean released;
    private long outputStartTimeUs = C.TIME_UNSET;
    private int skippedOutputBufferCount;

    /**
     * Whether the decoder might still hand back a picture without being given more input. Set
     * when a packet goes in or a picture comes out, cleared when a drain comes up empty, so the
     * worker can block instead of spinning on an empty decoder.
     */
    private boolean mayHaveOutput;

    /**
     * @param inputBuffers  empty array sized to the input pool; filled via {@link #createInputBuffer}.
     * @param outputBuffers empty array sized to the output pool; filled via
     *                      {@link #createOutputBuffer}. Draining needs a free output buffer, so size
     *                      it for the most pictures one input can yield plus the renderer's hold.
     * @param threadName    name of the worker thread, e.g. {@code "vcat-dav1d-dec"}.
     */
    protected MultiOutputDecoder(I[] inputBuffers, O[] outputBuffers, String threadName) {
        availableInputBuffers = inputBuffers;
        availableInputBufferCount = inputBuffers.length;
        for (int i = 0; i < availableInputBufferCount; i++) {
            availableInputBuffers[i] = createInputBuffer();
        }
        availableOutputBuffers = outputBuffers;
        availableOutputBufferCount = outputBuffers.length;
        for (int i = 0; i < availableOutputBufferCount; i++) {
            availableOutputBuffers[i] = createOutputBuffer();
        }
        thread = new Thread(threadName) {
            @Override public void run() { MultiOutputDecoder.this.run(); }
        };
        thread.start();
    }

    // ---- Decoder ----

    @Override
    public final void setOutputStartTimeUs(long outputStartTimeUs) {
        synchronized (lock) {
            this.outputStartTimeUs = outputStartTimeUs;
        }
    }

    @Override
    public final I dequeueInputBuffer() throws E {
        synchronized (lock) {
            maybeThrowException();
            if (dequeuedInputBuffer != null) {
                throw new IllegalStateException("Input buffer already dequeued");
            }
            dequeuedInputBuffer = availableInputBufferCount == 0
                    ? null : availableInputBuffers[--availableInputBufferCount];
            return dequeuedInputBuffer;
        }
    }

    @Override
    public final void queueInputBuffer(I inputBuffer) throws E {
        synchronized (lock) {
            maybeThrowException();
            if (inputBuffer != dequeuedInputBuffer) {
                throw new IllegalStateException("Unexpected input buffer");
            }
            queuedInputBuffers.addLast(inputBuffer);
            dequeuedInputBuffer = null;
            lock.notify();
        }
    }

    @Override
    public final O dequeueOutputBuffer() throws E {
        synchronized (lock) {
            maybeThrowException();
            return queuedOutputBuffers.isEmpty() ? null : queuedOutputBuffers.removeFirst();
        }
    }

    @Override
    public final void flush() {
        synchronized (lock) {
            flushed = true;
            mayHaveOutput = false;
            skippedOutputBufferCount = 0;
            if (dequeuedInputBuffer != null) {
                recycleInput(dequeuedInputBuffer);
                dequeuedInputBuffer = null;
            }
            while (!queuedInputBuffers.isEmpty()) {
                recycleInput(queuedInputBuffers.removeFirst());
            }
            while (!queuedOutputBuffers.isEmpty()) {
                // release() routes back through releaseOutputBuffer(), which frees the picture.
                queuedOutputBuffers.removeFirst().release();
            }
        }
    }

    @Override
    public void release() {
        synchronized (lock) {
            released = true;
            lock.notify();
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- For subclasses ----

    protected abstract I createInputBuffer();

    protected abstract O createOutputBuffer();

    protected abstract E createUnexpectedDecodeException(Throwable error);

    /**
     * Hands one input buffer to the decoder: a packet, or the end-of-stream signal
     * ({@code inputBuffer.isEndOfStream()}). Produces no output; {@link #fillOutput} does that.
     * Must never decline a packet: the buffer has already left the input queue, so declining it
     * loses it.
     *
     * @param reset whether the decoder should be flushed before this buffer.
     * @return an exception to surface, or null on success.
     */
    protected abstract E sendInput(I inputBuffer, boolean reset);

    /**
     * Fills {@code outputBuffer} with the next picture the decoder has ready, setting its
     * {@code timeUs}. After end of stream has been sent and the decoder is fully drained, flags the
     * buffer end-of-stream instead (and returns true).
     *
     * @return true if the buffer was filled (picture or end of stream), false if the decoder has
     *     nothing right now.
     * @throws E if the decoder reported an error.
     */
    protected abstract boolean fillOutput(O outputBuffer) throws E;

    /** Returns a spent output buffer to the pool. Overridden to free the native picture. */
    protected void releaseOutputBuffer(O outputBuffer) {
        synchronized (lock) {
            outputBuffer.clear();
            availableOutputBuffers[availableOutputBufferCount++] = outputBuffer;
            lock.notify();
        }
    }

    // ---- Worker ----

    private void run() {
        try {
            while (iterate()) { /* until released */ }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean iterate() throws InterruptedException {
        I inputBuffer;
        O outputBuffer;
        boolean reset;

        synchronized (lock) {
            while (!released && !canWork()) {
                lock.wait();
            }
            if (released) return false;

            outputBuffer = availableOutputBuffers[--availableOutputBufferCount];
            // Drain before feeding. A picture already decoded is owed to the renderer, and taking
            // another input first would let the backlog grow past the output pool.
            if (mayHaveOutput) {
                inputBuffer = null;
                reset = false;
            } else {
                inputBuffer = queuedInputBuffers.removeFirst();
                reset = flushed;
                flushed = false;
            }
        }

        E error = null;
        boolean produced = false;
        try {
            if (inputBuffer != null) {
                error = sendInput(inputBuffer, reset);
                if (error == null) {
                    synchronized (lock) { mayHaveOutput = true; }
                }
            }
            if (error == null) {
                produced = fillOutput(outputBuffer);
            }
        } catch (DecoderException e) {
            @SuppressWarnings("unchecked") E typed = (E) e;
            error = typed;
        } catch (RuntimeException e) {
            error = createUnexpectedDecodeException(e);
        } catch (OutOfMemoryError e) {
            error = createUnexpectedDecodeException(e);
        }

        synchronized (lock) {
            if (inputBuffer != null) {
                recycleInput(inputBuffer);
            }
            if (error != null) {
                exception = error;
                outputBuffer.clear();
                availableOutputBuffers[availableOutputBufferCount++] = outputBuffer;
            } else if (produced) {
                // There may be another picture behind this one -- unless this is end of stream,
                // after which there is nothing more until a flush. (The ExoPlayer 2.x copies in
                // the plugins kept draining and filled the pool with end-of-stream buffers.)
                mayHaveOutput = !outputBuffer.isEndOfStream();
                if (!outputBuffer.isEndOfStream() && isBeforeOutputStart(outputBuffer.timeUs)) {
                    // Before the output start time (e.g. decoded to reach a seek target): never
                    // shown, so released and counted as skipped rather than dropped.
                    skippedOutputBufferCount++;
                    outputBuffer.release();
                } else {
                    outputBuffer.skippedOutputBufferCount = skippedOutputBufferCount;
                    skippedOutputBufferCount = 0;
                    queuedOutputBuffers.addLast(outputBuffer);
                }
            } else {
                // Nothing ready: stop draining until more input arrives, or we would spin.
                mayHaveOutput = false;
                outputBuffer.clear();
                availableOutputBuffers[availableOutputBufferCount++] = outputBuffer;
            }
            lock.notify();
        }
        return true;
    }

    private boolean isBeforeOutputStart(long timeUs) {
        return outputStartTimeUs != C.TIME_UNSET && timeUs < outputStartTimeUs;
    }

    /** Work needs a free output buffer, plus either a ready picture or a packet to feed. */
    private boolean canWork() {
        return availableOutputBufferCount > 0
                && (mayHaveOutput || !queuedInputBuffers.isEmpty());
    }

    private void recycleInput(I inputBuffer) {
        inputBuffer.clear();
        availableInputBuffers[availableInputBufferCount++] = inputBuffer;
    }

    private void maybeThrowException() throws E {
        if (exception != null) {
            E e = exception;
            exception = null;   // surfaced once; the renderer tears the decoder down
            throw e;
        }
    }
}
