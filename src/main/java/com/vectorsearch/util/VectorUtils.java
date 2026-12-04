package com.vectorsearch.util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 向量与字节的互转、相似度计算。
 *
 * <p>存储格式统一为 float32 小端序列，与 SQL Server 的 VARBINARY 列对应。
 * 小端是为了和 Java float[]、以及 x86 机器上的 C/科学计算组件保持一致，
 * 换语言换库读写时不用做字节序转换。</p>
 */
public final class VectorUtils {

    private VectorUtils() {
    }

    /**
     * float[] 转 byte[]（小端 float32）。
     *
     * @param vector 向量
     * @return 字节数组，长度 = 向量长度 × 4
     */
    public static byte[] toBytes(float[] vector) {
        if (vector == null) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vector) {
            buffer.putFloat(v);
        }
        return buffer.array();
    }

    /**
     * byte[] 转 float[]（小端 float32）。
     *
     * @param bytes 字节数组
     * @return 向量
     */
    public static float[] toVector(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        if (bytes.length % Float.BYTES != 0) {
            throw new IllegalArgumentException("向量字节长度必须是 4 的倍数，实际 " + bytes.length);
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] vector = new float[bytes.length / Float.BYTES];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = buffer.getFloat();
        }
        return vector;
    }

    /**
     * 余弦相似度。
     *
     * @param a 向量 a
     * @param b 向量 b
     * @return -1 ~ 1，越接近 1 越相似；任一为零向量时返回 0
     */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) {
            throw new IllegalArgumentException("向量为空或维度不一致");
        }
        double dot = 0D, normA = 0D, normB = 0D;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * (double) b[i];
            normA += a[i] * (double) a[i];
            normB += b[i] * (double) b[i];
        }
        if (normA == 0D || normB == 0D) {
            return 0D;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
