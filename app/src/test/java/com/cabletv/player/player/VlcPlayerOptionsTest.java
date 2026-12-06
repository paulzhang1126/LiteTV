package com.cabletv.player.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import xyz.doikki.videoplayer.player.VideoViewConfig;
import xyz.doikki.videoplayer.vlc.VlcPlayerOptions;

public class VlcPlayerOptionsTest {

    @Test
    public void automaticDecodeLeavesLibVlcDeviceDefaultInPlace() {
        assertNull(VlcPlayerOptions.decoderOption(VideoViewConfig.DECODE_AUTO));
    }

    @Test
    public void explicitDecodeModesMapToVlcCodecOrder() {
        assertEquals(":codec=mediacodec_ndk,all",
                VlcPlayerOptions.decoderOption(VideoViewConfig.DECODE_HARDWARE));
        assertEquals(":codec=all",
                VlcPlayerOptions.decoderOption(VideoViewConfig.DECODE_SOFTWARE));
    }

    @Test
    public void mediaOptionsMapCommonPlaylistHeadersAndCache() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("uSeR-aGeNt", " IPTV/1.0 ");
        headers.put("Referer", "https://example.test/guide");
        headers.put("TVBox-Format", "ts");

        assertEquals(Arrays.asList(
                        ":network-caching=1500",
                        ":http-user-agent=IPTV/1.0",
                        ":http-referrer=https://example.test/guide"),
                VlcPlayerOptions.createMediaOptions(headers, VideoViewConfig.DECODE_AUTO));
    }

    @Test
    public void unsupportedHeadersAreReportedButMetadataIsIgnored() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Cookie", "session=secret");
        headers.put("TVBox-Format", "ts");
        headers.put("User-Agent", " ");

        assertEquals(Collections.singleton("Cookie"),
                VlcPlayerOptions.unsupportedHeaderNames(headers));
        assertFalse(VlcPlayerOptions.createMediaOptions(headers, VideoViewConfig.DECODE_AUTO)
                .contains(":http-user-agent="));
    }

    @Test
    public void headerValuesWithLineBreaksAreRejected() {
        Map<String, String> headers = Collections.singletonMap("User-Agent", "a\r\n:codec=all");
        assertEquals(Collections.singletonList(":network-caching=1500"),
                VlcPlayerOptions.createMediaOptions(headers, VideoViewConfig.DECODE_AUTO));
    }

    @Test
    public void volumeAndBufferingValuesAreClamped() {
        assertEquals(50, VlcPlayerOptions.toVlcVolume(0.25f, 0.75f));
        assertEquals(100, VlcPlayerOptions.toVlcVolume(2f, 1f));
        assertEquals(0, VlcPlayerOptions.toVlcVolume(Float.NaN, -1f));
        assertEquals(0, VlcPlayerOptions.bufferingPercent(Float.NaN));
        assertEquals(0, VlcPlayerOptions.bufferingPercent(-10f));
        assertEquals(100, VlcPlayerOptions.bufferingPercent(150f));
        assertEquals(68, VlcPlayerOptions.bufferingPercent(68.4f));
    }
}
