package com.vectorsearch.infra.embedding;

import com.vectorsearch.config.EmbeddingProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * 占位实现：不调用任何外部接口，返回全零向量。
 *
 * <p>用途：没配置 key 时把入库、检索链路先跑通，保证代码可编译、可联调。
 * 注意零向量之间余弦相似度为 0，此时检索结果依赖关键词与标题匹配，语义部分无效。</p>
 */
@Slf4j
public class NoopEmbeddingService implements EmbeddingService {

    private final int dimension;

    public NoopEmbeddingService(EmbeddingProperties props) {
        this.dimension = props.getDimensions() > 0 ? props.getDimensions() : 1536;
        log.warn("embedding.enabled=false，当前使用占位实现，生成的向量全为 0，仅供联调");
    }

    @Override
    public float[] embed(String text) {
        return emptyVector();
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return Collections.emptyList();
        }
        List<float[]> list = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            list.add(emptyVector());
        }
        return list;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    private float[] emptyVector() {
        return new float[dimension];
    }
}
