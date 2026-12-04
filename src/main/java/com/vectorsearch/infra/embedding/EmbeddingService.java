package com.vectorsearch.infra.embedding;

import java.util.List;

/**
 * 文本向量化服务。
 *
 * <p>约定：入库与检索必须使用同一个模型、同一个维度，否则向量不可比较。</p>
 */
public interface EmbeddingService {

    /**
     * 单条文本向量化。
     *
     * @param text 文本，不能为空
     * @return 定长浮点向量
     */
    float[] embed(String text);

    /**
     * 批量向量化，返回顺序与入参严格一致。
     *
     * @param texts 文本列表
     * @return 与入参等长的向量列表
     */
    List<float[]> embedBatch(List<String> texts);

    /**
     * 当前服务输出的向量维度。
     */
    int dimension();
}
