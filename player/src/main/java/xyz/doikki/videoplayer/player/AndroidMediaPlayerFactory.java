package xyz.doikki.videoplayer.player;

import android.content.Context;

/**
 * Creates the platform MediaPlayer fallback. LibVLC is the configured IPTV playback engine.
 */
public class AndroidMediaPlayerFactory extends PlayerFactory<AndroidMediaPlayer> {

    public static AndroidMediaPlayerFactory create() {
        return new AndroidMediaPlayerFactory();
    }

    @Override
    public AndroidMediaPlayer createPlayer(Context context) {
        return new AndroidMediaPlayer(context);
    }
}
