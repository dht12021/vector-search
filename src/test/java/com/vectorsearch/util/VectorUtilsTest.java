package com.vectorsearch.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 向量工具单测：字节序、往返一致性、余弦相似度。
 */
class VectorUtilsTest {

    @Test
    void toBytes_and_back_shouldKeepValues() {
        float[] src = {0.5f, -1.25f, 3.0f, 0f};
        byte[] bytes = VectorUtils.toBytes(src);

        assertEquals(16, bytes.length, "4 个 float 应为 16 字节");
        float[] back = VectorUtils.toVector(bytes);

        assertEquals(src.length, back.length);
        for (int i = 0; i < src.length; i++) {
            assertEquals(src[i], back[i], 1e-6f, "第 " + i + " 位应一致");
        }
    }

    @Test
    void cosine_sameVector_shouldBeOne() {
        float[] v = {0.2f, 0.9f, -0.4f};
        assertEquals(1.0d, VectorUtils.cosine(v, v), 1e-6, "自身相似度应为 1");
    }

    @Test
    void cosine_orthogonal_shouldBeZero() {
        assertEquals(0.0d, VectorUtils.cosine(new float[]{1, 0}, new float[]{0, 1}), 1e-6);
    }

    @Test
    void cosine_zeroVector_shouldReturnZero() {
        assertEquals(0.0d, VectorUtils.cosine(new float[]{0, 0}, new float[]{1, 2}), 1e-6);
    }

    @Test
    void cosine_dimensionMismatch_shouldThrow() {
        assertThrows(IllegalArgumentException.class,
                () -> VectorUtils.cosine(new float[]{1, 2}, new float[]{1, 2, 3}));
    }

    @Test
    void toVector_invalidLength_shouldThrow() {
        assertThrows(IllegalArgumentException.class, () -> VectorUtils.toVector(new byte[]{1, 2, 3}));
    }

    @Test
    void toBytes_null_shouldReturnNull() {
        assertNull(VectorUtils.toBytes(null));
    }

    @Test
    void cosine_isOrderIndependentUnderScale() {
        Random random = new Random(42);
        float[] a = new float[128];
        float[] b = new float[128];
        for (int i = 0; i < a.length; i++) {
            a[i] = random.nextFloat();
            b[i] = a[i] * 2.5f;
        }
        // 只有长度不同、方向相同，余弦应仍为 1
        assertEquals(1.0d, VectorUtils.cosine(a, b), 1e-5);
    }
}
