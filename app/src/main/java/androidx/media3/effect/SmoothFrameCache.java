/*
 * Based on Media3's ReplayableFrameCacheGlShaderProgram, Copyright 2025 The Android Open Source Project,
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */
package androidx.media3.effect;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Size;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Holds the frame on the screen (so a paused picture can be drawn again while it is being graded) and the next ones.
 * Media3's own store has room for two: the next frame was only fetched once this one was shown, so any small delay
 * was a visible stutter. This one keeps {@link #depth} frames, at no more than {@link #MAX_SHORT} pixels high: enough
 * for the 1080p preview, and a 4K source costs less than half of what copying it whole did.
 */
/* package */ final class SmoothFrameCache extends FrameCacheGlShaderProgram {
  /** Tests compare with 2 (what Media3 does). */
  public static volatile int depth = 4;

  public static final int MAX_SHORT = 1440;

  /** Frames that really reached the screen. */
  public static final AtomicLong shown = new AtomicLong();

  private final TimedGlTextureInfo[] cached;
  private int size;

  public SmoothFrameCache(Context context, boolean useHdr) throws VideoFrameProcessingException {
    this(context, useHdr, depth);
  }

  private SmoothFrameCache(Context context, boolean useHdr, int capacity)
      throws VideoFrameProcessingException {
    super(context, capacity, useHdr);
    cached = new TimedGlTextureInfo[capacity];
  }

  @Override
  public Size configure(int inputWidth, int inputHeight) {
    int s = Math.min(inputWidth, inputHeight);
    if (s <= MAX_SHORT || depth <= 2) {
      return new Size(inputWidth, inputHeight);
    }
    float k = (float) MAX_SHORT / s;
    return new Size(Math.round(inputWidth * k / 2) * 2, Math.round(inputHeight * k / 2) * 2);
  }

  @Override
  public void queueInputFrame(
      GlObjectsProvider glObjectsProvider, GlTextureInfo inputTexture, long presentationTimeUs) {
    checkState(size < cached.length);
    super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs);
    cached[size++] =
        new TimedGlTextureInfo(
            checkNotNull(outputTexturePool.getMostRecentlyUsedTexture()), presentationTimeUs);
  }

  @Override
  public void releaseOutputFrame(GlTextureInfo outputTexture) {
    // Frames are let go when a later one is shown, see onFrameRendered().
  }

  @Override
  public void flush() {
    size = 0;
    super.flush();
  }

  public void onNewInputStream() {
    for (int i = 0; i < size; i++) {
      super.releaseOutputFrame(cached[i].glTextureInfo);
    }
    size = 0;
  }

  public boolean isEmpty() {
    return size == 0;
  }

  public long getReplayFramePresentationTimeUs() {
    return size == 0 ? C.TIME_UNSET : cached[0].presentationTimeUs;
  }

  /** Sends the frame on the screen through the effects again, and those after it, to keep the queue full. */
  public void replayFrame() {
    for (int i = 0; i < size; i++) {
      getOutputListener().onOutputFrameAvailable(cached[i].glTextureInfo, cached[i].presentationTimeUs);
    }
  }

  /** The frame at {@code presentationTimeUs} is on the screen: the ones before it can go. */
  public void onFrameRendered(long presentationTimeUs) {
    shown.incrementAndGet();
    while (size >= 2 && presentationTimeUs >= cached[1].presentationTimeUs) {
      TimedGlTextureInfo old = cached[0];
      System.arraycopy(cached, 1, cached, 0, size - 1);
      size--;
      super.releaseOutputFrame(old.glTextureInfo);
    }
  }
}
