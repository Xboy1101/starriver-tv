package com.github.tvbox.osc.util.thunder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 退出播放页时 Thunder.stop(true) 的清理必须放到后台线程：
 * 主线程立即返回，删除缓存目录、重建目录和旧线程池关闭都由清理线程完成。
 */
public class ThunderCleanupTest {

    private static File makeCacheDir(int files) throws Exception {
        File dir = Files.createTempDirectory("thunder-cache").toFile();
        for (int i = 0; i < files; i++) {
            File sub = new File(dir, "sub" + (i % 5));
            sub.mkdirs();
            File f = new File(sub, "seg" + i + ".bin");
            try (FileOutputStream os = new FileOutputStream(f)) {
                os.write(new byte[]{1, 2, 3});
            }
        }
        return dir;
    }

    private static void cleanRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) cleanRecursively(k);
        }
        f.delete();
    }

    @Test
    public void stopTrueDeletesCacheOnBackgroundThread() throws Exception {
        File dir = makeCacheDir(20);
        try {
            Class<?> cls = Class.forName("com.github.tvbox.osc.util.thunder.Thunder");
            Field root = cls.getDeclaredField("cacheRoot");
            root.setAccessible(true);
            root.set(null, dir.getAbsolutePath());
            Field urlField = cls.getDeclaredField("task_url");
            urlField.setAccessible(true);
            urlField.set(null, "");

            Method stop = cls.getMethod("stop", Boolean.class);
            // 调用线程（相当于 onDestroy 主线程）立即返回
            long start = System.nanoTime();
            stop.invoke(null, Boolean.TRUE);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertTrue("stop(true) 不应在调用线程上做删除（耗时 " + elapsedMs + "ms）", elapsedMs < 200);

            // 后台清理完成后：目录已被清空并重新创建
            Field pending = cls.getDeclaredField("pendingCleanup");
            pending.setAccessible(true);
            Future<?> f = (Future<?>) pending.get(null);
            assertNotNull("stop(true) 应在后台线程排队清理任务", f);
            f.get(5, TimeUnit.SECONDS);
            assertTrue("缓存目录应被重建", dir.exists());
            String[] left = dir.list();
            assertNotNull(left);
            assertEquals("缓存目录应被清空", 0, left.length);

            // stop(false) 只停任务，不删缓存
            File keep = new File(dir, "keep.bin");
            try (FileOutputStream os = new FileOutputStream(keep)) {
                os.write(9);
            }
            assertTrue(keep.exists());
            stop.invoke(null, Boolean.FALSE);
            assertTrue("stop(false) 不应删除缓存", keep.exists());
        } finally {
            cleanRecursively(dir);
        }
    }
}
