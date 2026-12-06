package xyz.doikki.videoplayer.vlc;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.interfaces.IVLCVout;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.VideoViewConfig;
import xyz.doikki.videoplayer.player.VideoViewManager;
import xyz.doikki.videoplayer.util.PlayerUtils;

/** LibVLC implementation of LiteTV's player contract. */
public final class VlcMediaPlayer extends AbstractPlayer
        implements MediaPlayer.EventListener, IVLCVout.OnNewVideoLayoutListener {

    private static final String TAG = "LiteTV-VLC";

    private final Context mAppContext;

    private LibVLC mLibVLC;
    private MediaPlayer mMediaPlayer;
    private String mPendingPath;
    private AssetFileDescriptor mPendingAsset;
    private Map<String, String> mPendingHeaders;
    private Surface mBoundSurface;
    private SurfaceHolder mBoundHolder;
    private Surface mSubtitleSurface;
    private SurfaceHolder mSubtitleHolder;
    private boolean mViewsAttached;
    private boolean mAndroidDisplayAttached;
    private boolean mPlayRequested;
    private boolean mPaused;
    private boolean mPrepared;
    private boolean mBuffering;
    private boolean mLooping;
    private boolean mReleased;
    private int mDecodeMode = VideoViewConfig.DECODE_AUTO;
    private int mBufferedPercent;
    private int mVideoWindowWidth;
    private int mVideoWindowHeight;
    private int mVoutCount;
    private float mSpeed = 1f;
    private float mLeftVolume = 1f;
    private float mRightVolume = 1f;

    public VlcMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
    }

    @Override
    public void initPlayer() {
        if (mMediaPlayer != null) {
            return;
        }
        mReleased = false;
        mDecodeMode = VideoViewManager.getConfig().mVideoDecodeMode;
        mLibVLC = new LibVLC(mAppContext);
        mMediaPlayer = new MediaPlayer(mLibVLC);
        mMediaPlayer.setEventListener(this);
        applyVolume();
        if (mBoundSurface != null && mBoundSurface.isValid()) {
            attachSurface(mBoundSurface, mBoundHolder);
        }
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        mPendingPath = path;
        mPendingAsset = null;
        mPendingHeaders = headers == null ? null : new HashMap<>(headers);
        resetMediaState();
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        mPendingAsset = fd;
        mPendingPath = null;
        mPendingHeaders = null;
        resetMediaState();
    }

    @Override
    public void start() {
        if (mMediaPlayer == null || mReleased) {
            return;
        }
        if (mPaused || !mPlayRequested) {
            mPaused = false;
            mPlayRequested = true;
            mMediaPlayer.play();
        }
    }

    @Override
    public void pause() {
        if (mMediaPlayer != null && !mReleased && mPlayRequested) {
            mMediaPlayer.pause();
            mPaused = true;
        }
    }

    @Override
    public void stop() {
        if (mMediaPlayer == null || mReleased) {
            return;
        }
        mPlayRequested = false;
        mPaused = false;
        mMediaPlayer.stop();
        mMediaPlayer.setMedia(null);
        resetMediaState();
    }

    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null || mLibVLC == null || mReleased) {
            notifyError();
            return;
        }
        if (mPendingAsset == null && (mPendingPath == null || mPendingPath.trim().isEmpty())) {
            notifyError();
            return;
        }

        Media media = null;
        try {
            media = mPendingAsset != null
                    ? new Media(mLibVLC, mPendingAsset)
                    : new Media(mLibVLC, Uri.parse(mPendingPath));
            Map<String, String> headers = mPendingHeaders;
            Set<String> unsupported = VlcPlayerOptions.unsupportedHeaderNames(headers);
            for (String header : unsupported) {
                Log.w(TAG, "LibVLC v3 cannot apply playlist HTTP header: " + header);
            }
            for (String option : VlcPlayerOptions.createMediaOptions(headers, mDecodeMode)) {
                media.addOption(option);
            }

            mMediaPlayer.setMedia(media);
            media.release();
            media = null;
            mMediaPlayer.setEventListener(this);
            mPrepared = false;
            mBuffering = false;
            mBufferedPercent = 0;
            mPaused = false;
            mPlayRequested = true;
            mMediaPlayer.play();
        } catch (RuntimeException e) {
            Log.e(TAG, "Unable to prepare LibVLC media", e);
            notifyError();
        } finally {
            if (media != null) {
                media.release();
            }
        }
    }

    @Override
    public void switchDataSource(String path, Map<String, String> headers) {
        if (mMediaPlayer == null || mReleased) {
            super.switchDataSource(path, headers);
            return;
        }
        mMediaPlayer.setEventListener(null);
        mMediaPlayer.stop();
        setDataSource(path, headers);
        prepareAsync();
    }

    @Override
    public void reset() {
        if (mMediaPlayer != null && !mReleased) {
            mMediaPlayer.stop();
            mMediaPlayer.setMedia(null);
        }
        resetMediaState();
    }

    @Override
    public boolean isPlaying() {
        return mMediaPlayer != null && !mReleased && !mPaused && mMediaPlayer.isPlaying();
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer != null && !mReleased && mMediaPlayer.isSeekable()) {
            mMediaPlayer.setTime(Math.max(0L, time));
        }
    }

    @Override
    public void release() {
        if (mReleased) {
            return;
        }
        mReleased = true;
        MediaPlayer mediaPlayer = mMediaPlayer;
        LibVLC libVLC = mLibVLC;
        mMediaPlayer = null;
        mLibVLC = null;

        if (mediaPlayer != null) {
            mediaPlayer.setEventListener(null);
            IVLCVout vout = mediaPlayer.getVLCVout();
            if (vout.areViewsAttached()) {
                vout.detachViews();
            }
            mediaPlayer.stop();
            mediaPlayer.release();
        }
        if (libVLC != null) {
            libVLC.release();
        }

        mBoundSurface = null;
        mBoundHolder = null;
        mSubtitleSurface = null;
        mSubtitleHolder = null;
        mViewsAttached = false;
        mAndroidDisplayAttached = false;
        mPendingAsset = null;
        mPendingPath = null;
        mPendingHeaders = null;
        mPlayerEventListener = null;
        resetMediaState();
    }

    @Override
    public long getCurrentPosition() {
        if (mMediaPlayer == null || mReleased) {
            return 0L;
        }
        long time = mMediaPlayer.getTime();
        return Math.max(0L, time);
    }

    @Override
    public long getDuration() {
        if (mMediaPlayer == null || mReleased) {
            return 0L;
        }
        return Math.max(0L, mMediaPlayer.getLength());
    }

    @Override
    public int getBufferedPercentage() {
        return mBufferedPercent;
    }

    @Override
    public void setSurface(Surface surface) {
        if (surface == null || !surface.isValid()) {
            mBoundSurface = null;
            mBoundHolder = null;
            detachVout();
            return;
        }
        attachSurface(surface, null);
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (holder == null || holder.getSurface() == null || !holder.getSurface().isValid()) {
            mBoundSurface = null;
            mBoundHolder = null;
            detachVout();
            return;
        }
        android.graphics.Rect frame = holder.getSurfaceFrame();
        setVideoWindowSize(frame.width(), frame.height());
        attachSurface(holder.getSurface(), holder);
    }

    @Override
    public void setSubtitleDisplay(SurfaceHolder holder) {
        if (holder == null || holder.getSurface() == null || !holder.getSurface().isValid()) {
            mSubtitleSurface = null;
            mSubtitleHolder = null;
            if (mAndroidDisplayAttached) {
                detachVout();
            }
            return;
        }
        boolean changed = mSubtitleSurface != holder.getSurface() || mSubtitleHolder != holder;
        if (changed) {
            detachVout();
        }
        mSubtitleSurface = holder.getSurface();
        mSubtitleHolder = holder;
        if (mBoundSurface != null && mBoundSurface.isValid()) {
            attachSurface(mBoundSurface, mBoundHolder);
        }
    }

    @Override
    public void setVideoWindowSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (mVideoWindowWidth == width && mVideoWindowHeight == height) {
            return;
        }
        mVideoWindowWidth = width;
        mVideoWindowHeight = height;
        if (mMediaPlayer != null && !mReleased) {
            mMediaPlayer.getVLCVout().setWindowSize(width, height);
            mMediaPlayer.setAspectRatio(null);
            mMediaPlayer.setScale(0f);
            Log.i(TAG, "Video output window=" + width + "x" + height
                    + " scale=" + mMediaPlayer.getScale()
                    + " aspect=" + mMediaPlayer.getAspectRatio());
        }
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        mLeftVolume = leftVolume;
        mRightVolume = rightVolume;
        applyVolume();
    }

    @Override
    public void setLooping(boolean isLooping) {
        mLooping = isLooping;
    }

    @Override
    public void setOptions() {
        applyVolume();
    }

    @Override
    public void setSpeed(float speed) {
        if (speed <= 0f || Float.isNaN(speed) || Float.isInfinite(speed)) {
            return;
        }
        mSpeed = speed;
        if (mMediaPlayer != null && !mReleased) {
            mMediaPlayer.setRate(speed);
        }
    }

    @Override
    public float getSpeed() {
        return mMediaPlayer != null && !mReleased ? mMediaPlayer.getRate() : mSpeed;
    }

    @Override
    public long getTcpSpeed() {
        return PlayerUtils.getNetSpeed(mAppContext);
    }

    @Override
    public void onNewVideoLayout(IVLCVout vout, int width, int height, int visibleWidth,
            int visibleHeight, int sarNum, int sarDen) {
        if (mReleased) {
            return;
        }
        int videoWidth = visibleWidth > 0 ? visibleWidth : width;
        int videoHeight = visibleHeight > 0 ? visibleHeight : height;
        if (videoWidth > 0 && videoHeight > 0 && sarNum > 0 && sarDen > 0 && sarNum != sarDen) {
            videoWidth = Math.max(1, Math.round(videoWidth * (float) sarNum / sarDen));
        }
        Log.i(TAG, "LibVLC video layout frame=" + width + "x" + height
                + " visible=" + visibleWidth + "x" + visibleHeight
                + " sar=" + sarNum + ":" + sarDen
                + " view=" + videoWidth + "x" + videoHeight
                + " window=" + mVideoWindowWidth + "x" + mVideoWindowHeight);
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoWidth, videoHeight);
        }
    }

    @Override
    public void onEvent(MediaPlayer.Event event) {
        if (event == null || mReleased || mMediaPlayer == null) {
            return;
        }
        switch (event.type) {
            case MediaPlayer.Event.Buffering:
                handleBuffering(event.getBuffering());
                break;
            case MediaPlayer.Event.Playing:
                handlePlaying();
                break;
            case MediaPlayer.Event.Paused:
                mPaused = true;
                break;
            case MediaPlayer.Event.EncounteredError:
                mPlayRequested = false;
                notifyError();
                break;
            case MediaPlayer.Event.EndReached:
                handleEndReached();
                break;
            case MediaPlayer.Event.Vout:
                mVoutCount = event.getVoutCount();
                logVideoOutputState("vout");
                break;
            case MediaPlayer.Event.ESAdded:
            case MediaPlayer.Event.ESSelected:
                logAudioTracks();
                logVideoOutputState("track");
                break;
            default:
                break;
        }
    }

    private void attachSurface(Surface surface, SurfaceHolder holder) {
        if (surface == null || !surface.isValid()) {
            return;
        }
        boolean sameVideoSurface = surface == mBoundSurface && holder == mBoundHolder;
        mBoundSurface = surface;
        mBoundHolder = holder;
        boolean useAndroidDisplay = holder != null
                && mSubtitleSurface != null && mSubtitleSurface.isValid()
                && mSubtitleHolder != null;
        // LibVLC's android-display path requires both video and subtitle surfaces. Wait until both
        // SurfaceViews are ready instead of attaching a partial output and leaving a stale vout.
        if (holder != null && !useAndroidDisplay) {
            Log.i(TAG, "Waiting for the transparent subtitle Surface before attaching video output");
            return;
        }
        if (mMediaPlayer == null || mReleased) {
            mBoundSurface = surface;
            mBoundHolder = holder;
            return;
        }

        IVLCVout vout = mMediaPlayer.getVLCVout();
        if (mViewsAttached && vout.areViewsAttached() && sameVideoSurface
                && useAndroidDisplay == mAndroidDisplayAttached) {
            return;
        }
        detachVout();
        mBoundSurface = surface;
        mBoundHolder = holder;
        vout.setVideoSurface(surface, holder);
        if (useAndroidDisplay) {
            vout.setSubtitlesSurface(mSubtitleSurface, mSubtitleHolder);
            vout.attachViews(this);
        } else {
            // TextureView fallback has no companion subtitle Surface; LibVLC uses GLES for it.
            vout.attachViews();
        }
        if (mVideoWindowWidth > 0 && mVideoWindowHeight > 0) {
            vout.setWindowSize(mVideoWindowWidth, mVideoWindowHeight);
        }
        mMediaPlayer.setAspectRatio(null);
        mMediaPlayer.setScale(0f);
        mMediaPlayer.setVideoTrackEnabled(true);
        mViewsAttached = true;
        mAndroidDisplayAttached = useAndroidDisplay;
        Log.i(TAG, "Attached LibVLC " + (useAndroidDisplay ? "android-display" : "GLES")
                + " videoSurface=" + surface
                + " subtitleSurface=" + (useAndroidDisplay ? mSubtitleSurface : null)
                + " window=" + mVideoWindowWidth + "x" + mVideoWindowHeight);
    }

    private void detachVout() {
        mViewsAttached = false;
        mAndroidDisplayAttached = false;
        if (mMediaPlayer == null || mReleased) {
            return;
        }
        IVLCVout vout = mMediaPlayer.getVLCVout();
        if (vout.areViewsAttached()) {
            mMediaPlayer.setVideoTrackEnabled(false);
            vout.detachViews();
        }
    }

    private void applyVolume() {
        if (mMediaPlayer != null && !mReleased) {
            mMediaPlayer.setVolume(VlcPlayerOptions.toVlcVolume(mLeftVolume, mRightVolume));
        }
    }

    private void handleBuffering(float percent) {
        mBufferedPercent = VlcPlayerOptions.bufferingPercent(percent);
        if (mBufferedPercent < 100 && !mBuffering) {
            mBuffering = true;
            notifyInfo(MEDIA_INFO_BUFFERING_START, mBufferedPercent);
        } else if (mBufferedPercent >= 100 && mBuffering) {
            mBuffering = false;
            notifyInfo(MEDIA_INFO_BUFFERING_END, mBufferedPercent);
        }
    }

    private void handlePlaying() {
        mPlayRequested = true;
        mPaused = false;
        if (mBuffering) {
            mBuffering = false;
            notifyInfo(MEDIA_INFO_BUFFERING_END, mBufferedPercent);
        }
        if (!mPrepared) {
            mPrepared = true;
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onPrepared();
            }
            notifyInfo(MEDIA_INFO_RENDERING_START, 0);
            logAudioTracks();
            logVideoOutputState("playing");
        }
    }

    private void handleEndReached() {
        if (mLooping && mMediaPlayer != null && !mReleased) {
            mMediaPlayer.setTime(0L);
            mMediaPlayer.play();
        } else {
            mPlayRequested = false;
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onCompletion();
            }
        }
    }

    private void logVideoOutputState(String reason) {
        if (mMediaPlayer == null || mReleased) {
            return;
        }
        try {
            IMedia.VideoTrack track = mMediaPlayer.getCurrentVideoTrack();
            StringBuilder summary = new StringBuilder("Video output (")
                    .append(reason).append("): selected=").append(mMediaPlayer.getVideoTrack())
                    .append(" available=").append(mMediaPlayer.getVideoTracksCount())
                    .append(" window=").append(mVideoWindowWidth).append('x').append(mVideoWindowHeight)
                    .append(" attached=").append(mMediaPlayer.getVLCVout().areViewsAttached())
                    .append(" voutCount=").append(mVoutCount);
            if (track != null) {
                summary.append(" codec=").append(track.codec)
                        .append(" frame=").append(track.width).append('x').append(track.height)
                        .append(" sar=").append(track.sarNum).append(':').append(track.sarDen)
                        .append(" fps=").append(track.frameRateNum).append('/').append(track.frameRateDen)
                        .append(" orientation=").append(track.orientation);
            } else {
                summary.append(" trackMetadata=pending");
            }
            Log.i(TAG, summary.toString());
        } catch (RuntimeException e) {
            Log.d(TAG, "Video output metadata is not ready", e);
        }
    }

    private void logAudioTracks() {
        if (mMediaPlayer == null || mReleased) {
            return;
        }
        IMedia media = null;
        try {
            MediaPlayer.TrackDescription[] tracks = mMediaPlayer.getAudioTracks();
            media = mMediaPlayer.getMedia();
            StringBuilder summary = new StringBuilder("Audio tracks: selected=")
                    .append(mMediaPlayer.getAudioTrack()).append(" available=");
            if (tracks == null || tracks.length == 0) {
                summary.append(0);
            } else {
                summary.append(tracks.length).append(" [");
                for (int i = 0; i < tracks.length; i++) {
                    if (i > 0) {
                        summary.append(", ");
                    }
                    summary.append(tracks[i].id).append(':').append(tracks[i].name);
                }
                summary.append(']');
            }
            if (media != null) {
                for (int i = 0; i < media.getTrackCount(); i++) {
                    IMedia.Track track = media.getTrack(i);
                    if (track != null && track.type == IMedia.Track.Type.Audio) {
                        summary.append(" audioCodec=").append(track.codec)
                                .append(" language=").append(track.language)
                                .append(" description=").append(track.description);
                    }
                }
            }
            Log.i(TAG, summary.toString());
        } catch (RuntimeException e) {
            Log.d(TAG, "Audio track metadata is not ready", e);
        } finally {
            if (media != null) {
                media.release();
            }
        }
    }

    private void notifyInfo(int what, int extra) {
        if (!mReleased && mPlayerEventListener != null) {
            mPlayerEventListener.onInfo(what, extra);
        }
    }

    private void notifyError() {
        if (!mReleased && mPlayerEventListener != null) {
            mPlayerEventListener.onError();
        }
    }

    private void resetMediaState() {
        mPlayRequested = false;
        mPaused = false;
        mPrepared = false;
        mBuffering = false;
        mBufferedPercent = 0;
    }
}
