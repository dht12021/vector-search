package com.vectorsearch.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 文本相关的工具方法。
 */
public final class HashUtils {

    private HashUtils() {
    }

    /**
     * 计算 SHA-256 十六进制小写摘要。
     *
     * <p>用于片段正文指纹，重传文档时做段落级增量比对。</p>
     *
     * @param text 文本，null 视为空串
     * @return 64 位十六进制字符串
     */
    public static String sha256Hex(String text) {
        return hex(digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * 计算文件的 SHA-256 摘要。
     *
     * <p>用于判断重传的文档内容是否真的变了：文件大小相同但改了一个字，
     * 靠大小判断不出来，摘要能。</p>
     *
     * @param file 文件
     * @return 64 位十六进制字符串
     * @throws IOException 读取失败
     */
    public static String sha256Hex(File file) throws IOException {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                digest.update(buf, 0, n);
            }
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            String h = Integer.toHexString(b & 0xFF);
            if (h.length() == 1) {
                sb.append('0');
            }
            sb.append(h);
        }
        return sb.toString();
    }
}
