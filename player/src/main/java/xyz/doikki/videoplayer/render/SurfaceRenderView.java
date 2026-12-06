package xyz.doikki.videoplayer.render;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import xyz.doikki.videoplayer.player.AbstractPlayer;

/** Renders through the Android display Surface path, with a transparent subtitle surface for VLC. */
@SuppressLint("ViewConstructor")
public class SurfaceRenderView extends FrameLayout implements IRenderView {

    private static final String TAG = "SurfaceRenderView";

    private final MeasureHelper mMeasureHelper = new MeasureHelper();
    private final SurfaceView mVideoSurfaceView;
    private final SurfaceView mSubtitleSurfaceView;

    @Nullable
    private AbstractPlayer mMediaPlayer;

    private final SurfaceHolder.Callback mVideoSurfaceCallback = new SurfaceHolder.Callback() {
        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            if (mMediaPlayer != null) {
                mMediaPlayer.setDisplay(holder);
            }
            dispatchVideoWindowSize(holder.getSurfaceFrame().width(), holder.getSurfaceFrame().height());
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            dispatchVideoWindowSize(width, height);
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            if (mMediaPlayer != null) {
                mMediaPlayer.setDisplay(null);
            }
        }
    };

    private final SurfaceHolder.Callback mSubtitleSurfaceCallback = new SurfaceHolder.Callback() {
        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            if (mMediaPlayer != null) {
                mMediaPlayer.setSubtitleDisplay(holder);
            }
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            dispatchVideoWindowSize(width, height);
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            if (mMediaPlayer != null) {
                mMediaPlayer.setSubtitleDisplay(null);
            }
        }
    };

    public SurfaceRenderView(Context context) {
        super(context);
        mVideoSurfaceView = new SafeSurfaceView(context);
        mSubtitleSurfaceView = new SafeSurfaceView(context);
        mSubtitleSurfaceView.setZOrderMediaOverlay(true);
        mSubtitleSurfaceView.getHolder().setFormat(PixelFormat.TRANSLUCENT);

        addView(mVideoSurfaceView, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(mSubtitleSurfaceView, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mVideoSurfaceView.getHolder().addCallback(mVideoSurfaceCallback);
        mSubtitleSurfaceView.getHolder().addCallback(mSubtitleSurfaceCallback);
    }

    @Override
    public void attachToPlayer(@NonNull AbstractPlayer player) {
        mMediaPlayer = player;
        dispatchVideoWindowSize(getWidth(), getHeight());
        SurfaceHolder videoHolder = mVideoSurfaceView.getHolder();
        if (videoHolder.getSurface() != null && videoHolder.getSurface().isValid()) {
            player.setDisplay(videoHolder);
        }
        SurfaceHolder subtitleHolder = mSubtitleSurfaceView.getHolder();
        if (subtitleHolder.getSurface() != null && subtitleHolder.getSurface().isValid()) {
            player.setSubtitleDisplay(subtitleHolder);
        }
    }

    @Override
    public void onResume() {
        if (mMediaPlayer == null) {
            return;
        }
        SurfaceHolder videoHolder = mVideoSurfaceView.getHolder();
        if (videoHolder.getSurface() != null && videoHolder.getSurface().isValid()) {
            mMediaPlayer.setDisplay(videoHolder);
        }
        SurfaceHolder subtitleHolder = mSubtitleSurfaceView.getHolder();
        if (subtitleHolder.getSurface() != null && subtitleHolder.getSurface().isValid()) {
            mMediaPlayer.setSubtitleDisplay(subtitleHolder);
        }
    }

    @Override
    public void setVideoSize(int videoWidth, int videoHeight) {
        if (videoWidth <= 0 || videoHeight <= 0) {
            mMeasureHelper.setVideoSize(0, 0);
        } else {
            mMeasureHelper.setVideoSize(videoWidth, videoHeight);
        }
        requestLayout();
    }

    @Override
    public void setVideoRotation(int degree) {
        mMeasureHelper.setVideoRotation(degree);
        // SurfaceView layers honor view transforms on Android 7 and later.
        setRotation(degree);
    }

    @Override
    public void setScaleType(int scaleType) {
        mMeasureHelper.setScreenScale(scaleType);
        requestLayout();
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public Bitmap doScreenShot() {
        // SurfaceView frames live in separate compositor layers and cannot be captured as a bitmap.
        return null;
    }

    @Override
    public void release() {
        mVideoSurfaceView.getHolder().removeCallback(mVideoSurfaceCallback);
        mSubtitleSurfaceView.getHolder().removeCallback(mSubtitleSurfaceCallback);
        if (mMediaPlayer != null) {
            mMediaPlayer.setDisplay(null);
            mMediaPlayer.setSubtitleDisplay(null);
            mMediaPlayer = null;
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int[] measuredSize = mMeasureHelper.doMeasure(widthMeasureSpec, heightMeasureSpec);
        setMeasuredDimension(measuredSize[0], measuredSize[1]);
        int childWidth = MeasureSpec.makeMeasureSpec(measuredSize[0], MeasureSpec.EXACTLY);
        int childHeight = MeasureSpec.makeMeasureSpec(measuredSize[1], MeasureSpec.EXACTLY);
        mVideoSurfaceView.measure(childWidth, childHeight);
        mSubtitleSurfaceView.measure(childWidth, childHeight);
    }

    private void dispatchVideoWindowSize(int width, int height) {
        if (mMediaPlayer != null && width > 0 && height > 0) {
            mMediaPlayer.setVideoWindowSize(width, height);
        }
    }

    /** Keeps the existing Android 6 SurfaceView visibility workaround local to the actual surface. */
    private static final class SafeSurfaceView extends SurfaceView {
        SafeSurfaceView(Context context) {
            super(context);
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            try {
                super.onWindowVisibilityChanged(visibility);
            } catch (NullPointerException e) {
                Log.w(TAG, "Ignoring the platform SurfaceView visibility bug", e);
            }
        }
    }
}
