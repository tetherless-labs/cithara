package com.gesaracino.cithara.util;

import static org.junit.Assert.assertEquals;

import com.gesaracino.cithara.subsonic.models.Child;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.Locale;

/** REM-011: the audio quality badge shows the sample rate with its decimals ("16/44.1"). */
public class MusicUtilAudioQualityTest {
    private Locale previousLocale;
    private MockedStatic<Preferences> preferences;
    private MockedStatic<MappingUtil> mapping;

    @Before
    public void setUp() {
        previousLocale = Locale.getDefault();
        Locale.setDefault(Locale.US);
        preferences = Mockito.mockStatic(Preferences.class);
        mapping = Mockito.mockStatic(MappingUtil.class);
        mapping.when(MappingUtil::getCachedDownloads).thenReturn(Collections.emptyMap());
        preferences.when(Preferences::showAudioQuality).thenReturn(true);
    }

    @After
    public void tearDown() {
        mapping.close();
        preferences.close();
        Locale.setDefault(previousLocale);
    }

    private static Child song(Integer bitrate, Integer rate, Integer depth, String suffix) {
        Child child = new Child("song");
        child.setBitrate(bitrate);
        child.setSamplingRate(rate);
        child.setBitDepth(depth);
        child.setSuffix(suffix);
        return child;
    }

    @Test
    public void bitDepth_keepsDecimalsOfTheRate() {
        assertEquals("• 1000kbps • 16/44.1 flac", MusicUtil.getReadableAudioQualityString(song(1000, 44100, 16, "flac")));
        assertEquals("• 2000kbps • 24/88.2 flac", MusicUtil.getReadableAudioQualityString(song(2000, 88200, 24, "flac")));
    }

    @Test
    public void bitDepth_wholeKilohertzHasNoDecimal() {
        assertEquals("• 2000kbps • 24/96 flac", MusicUtil.getReadableAudioQualityString(song(2000, 96000, 24, "flac")));
    }

    @Test
    public void bitDepth_withoutRateKeepsTheBareSlash() {
        assertEquals("• 1000kbps • 16/ flac", MusicUtil.getReadableAudioQualityString(song(1000, null, 16, "flac")));
    }

    @Test
    public void noBitDepth_isUnchanged() {
        assertEquals("• 320kbps • 44.1kHz mp3", MusicUtil.getReadableAudioQualityString(song(320, 44100, null, "mp3")));
    }

    @Test
    public void settingOff_isEmpty() {
        preferences.when(Preferences::showAudioQuality).thenReturn(false);
        assertEquals("", MusicUtil.getReadableAudioQualityString(song(1000, 44100, 16, "flac")));
    }
}
