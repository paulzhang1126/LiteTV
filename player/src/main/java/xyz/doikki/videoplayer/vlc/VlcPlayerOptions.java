package xyz.doikki.videoplayer.vlc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import xyz.doikki.videoplayer.player.VideoViewConfig;

/** Builds LibVLC v3 media options from the settings exposed by LiteTV. */
public final class VlcPlayerOptions {

    public static final int NETWORK_CACHING_MS = 1500;
    private static final String FORMAT_HEADER = "TVBox-Format";

    private VlcPlayerOptions() {
    }

    public static List<String> createMediaOptions(Map<String, String> headers, int decodeMode) {
        List<String> options = new ArrayList<>();
        options.add(":network-caching=" + NETWORK_CACHING_MS);

        String decoderOption = decoderOption(decodeMode);
        if (decoderOption != null) {
            options.add(decoderOption);
        }

        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String key = trim(entry.getKey());
                String value = trim(entry.getValue());
                if (key.isEmpty() || value.isEmpty() || containsLineBreak(value)) {
                    continue;
                }
                if ("User-Agent".equalsIgnoreCase(key)) {
                    options.add(":http-user-agent=" + value);
                } else if ("Referer".equalsIgnoreCase(key)
                        || "Referrer".equalsIgnoreCase(key)) {
                    options.add(":http-referrer=" + value);
                }
            }
        }
        return Collections.unmodifiableList(options);
    }

    /**
     * LibVLC 3's Media API exposes HTTP user-agent and referrer options, not a generic header map.
     * Return unhandled header names so the adapter can make unsupported playlist metadata visible
     * in logcat instead of silently pretending it was sent.
     */
    public static Set<String> unsupportedHeaderNames(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> unsupported = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = trim(entry.getKey());
            String value = trim(entry.getValue());
            if (key.isEmpty() || value.isEmpty() || FORMAT_HEADER.equalsIgnoreCase(key)
                    || "User-Agent".equalsIgnoreCase(key)
                    || "Referer".equalsIgnoreCase(key)
                    || "Referrer".equalsIgnoreCase(key)) {
                continue;
            }
            unsupported.add(key);
        }
        return Collections.unmodifiableSet(unsupported);
    }

    /** Returns a decoder preference compatible with the three stored LiteTV modes. */
    public static String decoderOption(int decodeMode) {
        if (decodeMode == VideoViewConfig.DECODE_HARDWARE) {
            // Prefer NDK MediaCodec while retaining VLC's fallback decoder list.
            return ":codec=mediacodec_ndk,all";
        }
        if (decodeMode == VideoViewConfig.DECODE_SOFTWARE) {
            // Matches VLC Android's disabled-acceleration setting. VLC v3 still owns codec fallback.
            return ":codec=all";
        }
        return null;
    }

    public static int toVlcVolume(float left, float right) {
        float average = (clampVolume(left) + clampVolume(right)) / 2f;
        return Math.round(average * 100f);
    }

    public static int bufferingPercent(float percent) {
        if (Float.isNaN(percent) || Float.isInfinite(percent)) {
            return 0;
        }
        return Math.max(0, Math.min(100, Math.round(percent)));
    }

    private static float clampVolume(float volume) {
        if (Float.isNaN(volume) || Float.isInfinite(volume)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, volume));
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean containsLineBreak(String value) {
        return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
    }
}
