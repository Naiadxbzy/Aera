package com.changyu.ochat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Movie;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.appcompat.widget.AppCompatImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Animated GIF view supporting API 28+ {@link AnimatedImageDrawable} (via {@link ImageDecoder})
 * and API 24–27 {@link Movie} playback, with static Bitmap fallback, loop-count fidelity, and lifecycle start/stop.
 */
final class GifDrawableView extends FrameLayout {
    private static final long MAX_MOVIE_PIXELS = 1_000_000L;
    private static final long MAX_MOVIE_BYTES = 12L * 1024L * 1024L;

    private AnimatedImageDrawable animatedDrawable;
    private MoviePlayerView movieView;
    private AppCompatImageView imageView;
    private int contentWidth;
    private int contentHeight;

    static final class LoadedGif {
        final Drawable drawable;
        final Movie movie;
        final int movieLoopCount; // 0 = infinite, -1 = play once, >0 = repeat N times after initial play
        final Bitmap fallbackBitmap;
        final int width;
        final int height;

        private LoadedGif(Drawable drawable, Movie movie, int movieLoopCount, Bitmap fallbackBitmap, int width, int height) {
            this.drawable = drawable;
            this.movie = movie;
            this.movieLoopCount = movieLoopCount;
            this.fallbackBitmap = fallbackBitmap;
            this.width = width;
            this.height = height;
        }

        boolean isValid() {
            return drawable != null || movie != null || fallbackBitmap != null;
        }
    }

    GifDrawableView(Context context) {
        super(context);
    }

    /** Safe to call on a worker thread. Decodes downsampled animated drawable or Movie. */
    @SuppressWarnings("deprecation")
    static LoadedGif decode(File file, int maxSide) {
        if (file == null || !file.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        int rawW = bounds.outWidth;
        int rawH = bounds.outHeight;

        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source source = ImageDecoder.createSource(file);
                final int[] size = {Math.max(1, rawW), Math.max(1, rawH)};
                Drawable drawable = ImageDecoder.decodeDrawable(source, (decoder, info, src) -> {
                    int w = info.getSize().getWidth();
                    int h = info.getSize().getHeight();
                    size[0] = w;
                    size[1] = h;
                    int side = Math.max(w, h);
                    if (side > maxSide && maxSide > 0) {
                        int sample = 1;
                        while (side / sample > maxSide) sample *= 2;
                        decoder.setTargetSampleSize(sample);
                    }
                });
                return new LoadedGif(drawable, null, 0, null, size[0], size[1]);
            } catch (IOException | RuntimeException ignored) {
                // Fall back to static Bitmap below
            }
        } else {
            boolean safeForMovie = rawW > 0 && rawH > 0
                    && ((long) rawW * (long) rawH) <= MAX_MOVIE_PIXELS
                    && file.length() <= MAX_MOVIE_BYTES
                    && (maxSide <= 0 || Math.max(rawW, rawH) <= Math.max(maxSide * 2, 1024));
            if (safeForMovie) {
                try {
                    Movie movie = Movie.decodeFile(file.getPath());
                    if (movie != null && movie.width() > 0 && movie.height() > 0 && movie.duration() > 0) {
                        int loopCount = readGifLoopCount(file);
                        return new LoadedGif(null, movie, loopCount, null, movie.width(), movie.height());
                    }
                } catch (RuntimeException ignored) {
                    // Fall back to static Bitmap below
                }
            }
        }

        if (rawW <= 0 || rawH <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        int side = Math.max(rawW, rawH);
        opts.inSampleSize = 1;
        while (side / opts.inSampleSize > maxSide && maxSide > 0) opts.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), opts);
        if (bitmap == null) return null;
        return new LoadedGif(null, null, -1, bitmap, bitmap.getWidth(), bitmap.getHeight());
    }

    /**
     * Reads NETSCAPE2.0 loop count from a GIF header (first 4 KB).
     * Returns 0 for infinite loop, -1 if no loop extension (play once), or N > 0 for N repeats.
     */
    static int readGifLoopCount(File file) {
        if (file == null || !file.isFile()) return -1;
        byte[] buf = new byte[4096];
        int len;
        try (InputStream in = new FileInputStream(file)) {
            len = in.read(buf);
        } catch (IOException ignored) {
            return -1;
        }
        if (len < 19) return -1;
        for (int i = 0; i <= len - 19; i++) {
            if (buf[i] == 0x21 && (buf[i + 1] & 0xFF) == 0xFF && buf[i + 2] == 0x0B
                    && buf[i + 3] == 'N' && buf[i + 4] == 'E' && buf[i + 5] == 'T'
                    && buf[i + 6] == 'S' && buf[i + 7] == 'C' && buf[i + 8] == 'A'
                    && buf[i + 9] == 'P' && buf[i + 10] == 'E' && buf[i + 11] == '2'
                    && buf[i + 12] == '.' && buf[i + 13] == '0'
                    && buf[i + 14] == 0x03 && buf[i + 15] == 0x01) {
                return (buf[i + 16] & 0xFF) | ((buf[i + 17] & 0xFF) << 8);
            }
        }
        return -1;
    }

    void bind(LoadedGif loaded) {
        stopAnimation();
        removeAllViews();
        animatedDrawable = null;
        movieView = null;
        imageView = null;
        if (loaded == null || !loaded.isValid()) return;
        contentWidth = loaded.width;
        contentHeight = loaded.height;

        if (loaded.drawable != null) {
            imageView = new AppCompatImageView(getContext());
            imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            imageView.setImageDrawable(loaded.drawable);
            addView(imageView, new LayoutParams(-1, -1));
            if (Build.VERSION.SDK_INT >= 28 && loaded.drawable instanceof AnimatedImageDrawable) {
                animatedDrawable = (AnimatedImageDrawable) loaded.drawable;
                // Keep the GIF's intrinsic NETSCAPE2.0 repeat count instead of overriding it.
                if (isAttachedToWindow()) animatedDrawable.start();
            }
        } else if (loaded.movie != null) {
            movieView = new MoviePlayerView(getContext(), loaded.movie, loaded.movieLoopCount);
            addView(movieView, new LayoutParams(-1, -1));
            if (isAttachedToWindow()) movieView.start();
        } else if (loaded.fallbackBitmap != null) {
            imageView = new AppCompatImageView(getContext());
            imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            imageView.setImageBitmap(loaded.fallbackBitmap);
            addView(imageView, new LayoutParams(-1, -1));
        }
    }

    int getContentWidth() { return contentWidth; }
    int getContentHeight() { return contentHeight; }

    void startAnimation() {
        if (Build.VERSION.SDK_INT >= 28 && animatedDrawable != null && !animatedDrawable.isRunning()) {
            animatedDrawable.start();
        }
        if (movieView != null) movieView.start();
    }

    void stopAnimation() {
        if (Build.VERSION.SDK_INT >= 28 && animatedDrawable != null && animatedDrawable.isRunning()) {
            animatedDrawable.stop();
        }
        if (movieView != null) movieView.stop();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimation();
        super.onDetachedFromWindow();
    }

    @SuppressWarnings("deprecation")
    private static final class MoviePlayerView extends View {
        private final Movie movie;
        private final int duration;
        private final int maxPlays; // 0 = infinite, >=1 = exact total play count
        private long startTimeMs;
        private boolean playing;

        MoviePlayerView(Context context, Movie movie, int loopCount) {
            super(context);
            this.movie = movie;
            this.duration = Math.max(100, movie.duration());
            this.maxPlays = loopCount == 0 ? 0 : (loopCount < 0 ? 1 : loopCount + 1);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        void start() {
            if (playing) return;
            playing = true;
            startTimeMs = SystemClock.uptimeMillis();
            postInvalidateOnAnimation();
        }

        void stop() {
            playing = false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int vw = getWidth(), vh = getHeight();
            int mw = movie.width(), mh = movie.height();
            if (vw <= 0 || vh <= 0 || mw <= 0 || mh <= 0) return;

            int relTime = 0;
            boolean continuePlaying = playing;
            if (playing) {
                long elapsed = Math.max(0L, SystemClock.uptimeMillis() - startTimeMs);
                if (maxPlays > 0 && elapsed >= (long) duration * maxPlays) {
                    relTime = duration - 1;
                    continuePlaying = false;
                    playing = false;
                } else {
                    relTime = (int) (elapsed % duration);
                }
            }
            movie.setTime(relTime);
            float scale = Math.min(vw / (float) mw, vh / (float) mh);
            float dx = (vw - mw * scale) * 0.5f;
            float dy = (vh - mh * scale) * 0.5f;
            canvas.save();
            canvas.translate(dx, dy);
            canvas.scale(scale, scale);
            movie.draw(canvas, 0f, 0f);
            canvas.restore();
            if (continuePlaying) postInvalidateOnAnimation();
        }
    }
}
