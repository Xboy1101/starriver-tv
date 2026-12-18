package com.github.tvbox.osc.server;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class RemoteServerTest {

    @Test
    public void resolvesNormalPathWithinRoot() throws Exception {
        Path rootPath = Files.createTempDirectory("yiwantv-root");
        try {
            File resolved = RemoteServer.resolveWithin(rootPath.toFile(), "nested/file.txt");
            assertEquals(rootPath.resolve("nested/file.txt").toFile().getCanonicalPath(), resolved.getCanonicalPath());
        } finally {
            deleteRecursively(rootPath);
        }
    }

    @Test
    public void rejectsParentTraversalVariants() throws Exception {
        Path rootPath = Files.createTempDirectory("yiwantv-root");
        try {
            String[] escaped = {"../outside.txt", "nested/../../outside.txt", "./../outside.txt"};
            for (String relative : escaped) {
                assertThrows(IOException.class, () -> RemoteServer.resolveWithin(rootPath.toFile(), relative));
            }
        } finally {
            deleteRecursively(rootPath);
        }
    }

    @Test
    public void deleteTargetRejectsRootAndEmptyPath() throws Exception {
        Path rootPath = Files.createTempDirectory("yiwantv-root");
        try {
            File root = rootPath.toFile();
            // path= 传空、"." 或 ".." 都会落到外部存储根目录本身，必须拒绝
            for (String rel : new String[]{null, "", "  ", ".", "..", "nested/.."}) {
                assertThrows(IOException.class, () -> RemoteServer.resolveStorageTarget(root, rel));
            }
            File sub = new File(root, "dir");
            assertTrue(sub.mkdirs());
            assertEquals(sub.getCanonicalPath(),
                    RemoteServer.resolveStorageTarget(root, "dir").getCanonicalPath());
        } finally {
            deleteRecursively(rootPath);
        }
    }

    @Test
    public void uploadChildStaysInsideRoot() throws Exception {
        Path rootPath = Files.createTempDirectory("yiwantv-root");
        try {
            File root = rootPath.toFile();
            // 上传到根目录（path 为空）是允许的
            assertEquals(new File(root, "a.txt").getCanonicalPath(),
                    RemoteServer.resolveStorageChild(root, "", "a.txt").getCanonicalPath());
            assertEquals(new File(root, "d/b.txt").getCanonicalPath(),
                    RemoteServer.resolveStorageChild(root, "d", "b.txt").getCanonicalPath());
            // 文件名来自上传表单，带 ../ 或为空都要拒绝
            assertThrows(IOException.class, () -> RemoteServer.resolveStorageChild(root, "", "../../escape.txt"));
            assertThrows(IOException.class, () -> RemoteServer.resolveStorageChild(root, "", null));
            assertThrows(IOException.class, () -> RemoteServer.resolveStorageChild(root, "d", "  "));
        } finally {
            deleteRecursively(rootPath);
        }
    }

    @Test
    public void pushTokenMustMatchExactly() {
        String token = RemoteServer.generateToken();
        assertEquals(32, token.length());
        assertTrue(token.matches("[0-9a-f]{32}"));
        assertTrue(RemoteServer.isTokenValid(token, token));
        assertFalse(RemoteServer.isTokenValid(token, token.substring(1) + "0"));
        assertFalse(RemoteServer.isTokenValid(token, ""));
        assertFalse(RemoteServer.isTokenValid(token, null));
        // 令牌还没生成时，任何请求都不能放行
        assertFalse(RemoteServer.isTokenValid("", "anything"));
        assertFalse(RemoteServer.isTokenValid(null, null));
        assertFalse(RemoteServer.generateToken().equals(token));
    }

    @Test
    public void extractFileReturnsSizeAndStopsAtLimit() throws Exception {
        Path dir = Files.createTempDirectory("yiwantv-root");
        try {
            RemoteServer server = new RemoteServer(0, null);
            byte[] data = new byte[10000];
            File out = new File(dir.toFile(), "out.bin");
            long written = server.extractFile(new java.io.ByteArrayInputStream(data), out.getAbsolutePath(), 10000);
            assertEquals(10000, written);
            assertEquals(10000, out.length());
            assertThrows(IOException.class, () -> server.extractFile(
                    new java.io.ByteArrayInputStream(data), out.getAbsolutePath(), 999));
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }
}
