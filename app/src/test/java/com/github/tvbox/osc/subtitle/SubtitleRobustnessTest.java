package com.github.tvbox.osc.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import com.github.tvbox.osc.subtitle.format.FormatASS;
import com.github.tvbox.osc.subtitle.format.FormatSRT;
import com.github.tvbox.osc.subtitle.model.TimedTextObject;
import com.github.tvbox.osc.subtitle.model.Time;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class SubtitleRobustnessTest {

    private static InputStream utf8(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    private static final String ASS_HEADER = "[Script Info]\n"
            + "ScriptType: v4.00+\n\n"
            + "[V4+ Styles]\n"
            + "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n"
            + "Style: Default,Arial,16,&H00ffffff,&H000000ff,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,0\n\n"
            + "[Events]\n"
            + "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n";

    @Test
    public void srtKeepsLastCaptionWhenFileEndsWithoutBlankLine() throws Exception {
        String srt = "1\n00:00:01,000 --> 00:00:02,000\nfirst\n\n2\n00:00:03,000 --> 00:00:04,000\nsecond";
        TimedTextObject tto = new FormatSRT().parseFile("a.srt", utf8(srt));
        // 旧实现在文件末尾没有空行时丢掉最后一条，只剩 1 条
        assertEquals(2, tto.captions.size());
    }

    @Test
    public void assSkipsMalformedDialogueInsteadOfFailing() throws Exception {
        String ass = ASS_HEADER
                + "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,hello\n"
                + "Dialogue: broken line\n";
        TimedTextObject tto = new FormatASS().parseFile("a.ass", utf8(ass));
        assertEquals(1, tto.captions.size());
    }

    @Test
    public void assHandlesHoursAboveNine() throws Exception {
        String ass = ASS_HEADER
                + "Dialogue: 0,10:00:01.00,10:00:02.00,Default,,0,0,0,,hello\n";
        TimedTextObject tto = new FormatASS().parseFile("a.ass", utf8(ass));
        assertEquals(1, tto.captions.size());
    }

    @Test
    public void cacheNameDropsDirectoryParts() {
        assertEquals("sub.srt", SubtitleLoader.safeCacheName("../../etc/sub.srt"));
        assertEquals("sub.srt", SubtitleLoader.safeCacheName("a/b\\sub.srt"));
        assertNull(SubtitleLoader.safeCacheName(".."));
        assertNull(SubtitleLoader.safeCacheName("  "));
        assertNull(SubtitleLoader.safeCacheName(null));
    }

    @Test
    public void readBoundedStopsAtLimit() throws Exception {
        byte[] data = new byte[5000];
        assertEquals(5000, SubtitleLoader.readBounded(new ByteArrayInputStream(data), 5000).length);
        try {
            SubtitleLoader.readBounded(new ByteArrayInputStream(data), 4999);
            fail("超出上限应当抛 IOException");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void timeParserAcceptsTwoDigitHours() {
        Time t = new Time("h:mm:ss.cs", "10:00:01.00");
        assertEquals(10 * 3600000 + 1000, t.mseconds);
        Time t2 = new Time("h:mm:ss.cs", "1:00:01.00");
        assertEquals(3600000 + 1000, t2.mseconds);
    }
}
