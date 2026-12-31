package androidx.media3.effect;

import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.VideoFrameProcessor;
import androidx.media3.common.util.GlUtil;

/** What the app needs from this package's insides. */
public final class SmoothPreview {
  private SmoothPreview() {}

  /** The video pipeline of the preview player. */
  public static VideoFrameProcessor.Factory factory() {
    return new SmoothFrameProcessor.Factory.Builder().setEnableReplayableCache(true).build();
  }

  /** Off only in a test, to show what Media3 does by itself. */
  public static volatile boolean patient = true;

  /* package */ static volatile java.lang.ref.WeakReference<SmoothFrameProcessor> last =
      new java.lang.ref.WeakReference<>(null);

  /** Test: the preview's graphics thread is busy for {@code ms}. */
  public static boolean busy(long ms) {
    SmoothFrameProcessor p = last.get();
    if (p == null) {
      return false;
    }
    p.busy(ms);
    return true;
  }

  /** Frames shown on the screen so far. */
  public static long shown() {
    return SmoothFrameCache.shown.get();
  }

  public static void setDepth(int frames) {
    SmoothFrameCache.depth = frames;
  }

  /** A shader program whose output size can change from frame to frame. */
  public abstract static class Sized extends BaseGlShaderProgram {
    public Sized(boolean useHighPrecisionColorComponents) {
      super(useHighPrecisionColorComponents, /* texturePoolCapacity= */ 1);
    }

    /** Whether the next frame needs another output size than the last; {@link #configure} is called then. */
    protected abstract boolean resized();

    @Override
    public void queueInputFrame(
        GlObjectsProvider glObjectsProvider, GlTextureInfo inputTexture, long presentationTimeUs) {
      try {
        if (resized() && outputTexturePool.isConfigured()) {
          outputTexturePool.deleteAllTextures();
        }
      } catch (GlUtil.GlException e) {
        onError(VideoFrameProcessingException.from(e));
      }
      super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs);
    }
  }
}
