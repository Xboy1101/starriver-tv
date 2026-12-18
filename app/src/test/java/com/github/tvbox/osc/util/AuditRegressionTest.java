package com.github.tvbox.osc.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.tvbox.osc.bean.Epginfo;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.util.hls.PlaylistFilter;

import org.junit.Test;

import java.util.Date;

public class AuditRegressionTest {

    @Test
    public void resolveUrlEncodesUnencodedChineseAndSpaces() {
        String base = "http://cdn.example.com/hls/index.m3u8";
        // 旧实现遇到未编码的空格会原样返回相对路径（中文字符 URI 本身允许，不受影响）
        assertEquals("http://cdn.example.com/hls/a%20b.ts", PlaylistFilter.resolveUrl(base, "a b.ts"));
        // 普通地址不受影响
        assertEquals("http://cdn.example.com/hls/seg.ts?x=1", PlaylistFilter.resolveUrl(base, "seg.ts?x=1"));
        assertEquals("http://a/b.m3u8", PlaylistFilter.resolveUrl(base, "http://a/b.m3u8"));
    }

    @Test
    public void parserUrlIsNotTreatedAsDirectStream() {
        // 需要解析的网页地址不能当成 HLS 直链，否则探测必败并拉低站点评分
        assertFalse(StreamProbe.isDirectStreamUrl("http://x/api?url=http://cdn.example.com/a/index.m3u8"));
        assertFalse(StreamProbe.isHlsUrl("http://x/api?url=http://cdn.example.com/a/index.m3u8"));
        assertTrue(StreamProbe.isDirectStreamUrl("http://cdn.example.com/a/index.m3u8?token=abc"));
        assertTrue(StreamProbe.isHlsUrl("http://cdn.example.com/a/index.m3u8#tag"));
    }

    @Test
    public void headerValuesWithControlOrNonAsciiCharsAreDropped() {
        assertEquals("Mozilla/5.0", xyz.doikki.videoplayer.exo.ExoMediaSourceHelper.sanitizeHeaderValue("  Mozilla/5.0\r\n "));
        // 换行被去掉，其余字符保留
        assertEquals("ab", xyz.doikki.videoplayer.exo.ExoMediaSourceHelper.sanitizeHeaderValue("a\r\nb"));
        assertNull(xyz.doikki.videoplayer.exo.ExoMediaSourceHelper.sanitizeHeaderValue("Referer中文"));
        assertNull(xyz.doikki.videoplayer.exo.ExoMediaSourceHelper.sanitizeHeaderValue("   "));
    }

    @Test
    public void badEpgTimesDoNotCrash() {
        Date now = new Date();
        Epginfo bad = new Epginfo(now, "title", now, "", "25:99", 0);
        assertTrue(bad.invalid);
        assertEquals("", bad.start);
        Epginfo good = new Epginfo(now, "title", now, "20:00", "21:00", 0);
        assertFalse(good.invalid);
        assertEquals(2000, good.datestart);
        assertEquals(2100, good.dateend);
    }

    @Test
    public void hugeNumbersInEpisodeNamesAreIgnored() {
        try {
            java.lang.reflect.Method m = VodInfo.class.getDeclaredMethod("extractNumber", String.class);
            m.setAccessible(true);
            VodInfo info = new VodInfo();
            // 旧实现 Integer.parseInt 直接抛 NumberFormatException
            assertEquals(0, m.invoke(info, "某节目202401011200"));
            assertEquals(12, m.invoke(info, "第12集"));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
