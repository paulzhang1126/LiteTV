package xyz.doikki.videoplayer.vlc;

import android.content.Context;

import xyz.doikki.videoplayer.player.PlayerFactory;

public final class VlcMediaPlayerFactory extends PlayerFactory<VlcMediaPlayer> {

    @Override
    public VlcMediaPlayer createPlayer(Context context) {
        return new VlcMediaPlayer(context);
    }
}
