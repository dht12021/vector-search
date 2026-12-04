package com.vectorsearch.service;

import com.vectorsearch.config.EmbeddingProperties;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.infra.embedding.EmbeddingService;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.util.VectorUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 向量补偿服务：把库里 {@code index_status <> 1} 的老片段补上向量。
 *
 * <p>两种调用方式：
 * <ul>
 *   <li>同步 {@link #backfill(int)}：1267 条要跑 100 秒以上，适合 curl / 定时任务；</li>
 *   <li>异步 {@link #startAsync(int)} + {@link #progress()}：页面点按钮用这个，
 *       立即返回，前端轮询进度条。</li>
 * </ul>
 *
 * <p>按批处理，每批大小取 {@code embedding.batch-size}（qwen3.7 上限 20），
 * 一批向量算完后一次性写回，避免上千条片段产生上千次数据库往返。
 * 单批失败只标记该批为 2，不影响后续批次。
 */
@Slf4j
@Service
public class EmbeddingBackfillService {

    /** 单次调用最多处理多少条，防止接口一次跑太久；剩余的下次再调 */
    private static final int MAX_ROWS_PER_CALL = 2000;

    /** 向量化输入的最大字符数，超长直接截断，避免浪费 token */
    private static final int MAX_EMBED_CHARS = 1500;

    /** 连续失败多少个批次就提前收工，避免接口长期故障时空转 */
    private static final int MAX_CONSECUTIVE_FAIL_BATCHES = 3;

    private final MaterialChunkMapper materialChunkMapper;
    private final EmbeddingService embeddingService;
    private final EmbeddingProperties embeddingProperties;

    /** 是否正在跑异步任务，防止重复点击叠加线程 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 最近一次（或当前正在跑的）任务进度，页面轮询读这个 */
    private volatile Progress current = new Progress();

    public EmbeddingBackfillService(MaterialChunkMapper materialChunkMapper,
                                    EmbeddingService embeddingService,
                                    EmbeddingProperties embeddingProperties) {
        this.materialChunkMapper = materialChunkMapper;
        this.embeddingService = embeddingService;
        this.embeddingProperties = embeddingProperties;
    }

    /**
     * 异步启动补偿。
     *
     * @param limit 本次最多处理多少条，小于等于 0 用默认上限
     * @return true 已启动；false 已有任务在跑，本次忽略
     */
    public boolean startAsync(final int limit) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Progress p = new Progress();
        p.setRunning(true);
        p.setStartedAt(System.currentTimeMillis());
        p.setTotalPending(materialChunkMapper.countPendingEmbedding());
        p.setDimension(embeddingService.dimension());
        this.current = p;

        Thread worker = new Thread(() -> {
            try {
                doBackfill(limit, p);
            } catch (Exception e) {
                log.error("异步补偿异常", e);
                p.setError(e.getMessage());
            } finally {
                p.setRunning(false);
                p.setCostMs(System.currentTimeMillis() - p.getStartedAt());
                running.set(false);
                log.info("异步补偿结束：成功 {} 失败 {} 耗时 {}ms", p.getUpdated(), p.getFailed(), p.getCostMs());
            }
        }, "embedding-backfill");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /**
     * 查询当前/最近一次任务进度。
     *
     * @return 进度快照
     */
    public Progress progress() {
        Progress p = current;
        // 补一个实时待处理数，任务跑完后页面也能看到还剩多少
        p.setRemaining(materialChunkMapper.countPendingEmbedding());
        return p;
    }

    /**
     * 同步执行一次补偿（curl、定时任务用）。
     *
     * @param limit 本次最多处理多少条
     * @return 本次执行结果
     */
    public Progress backfill(int limit) {
        Progress p = new Progress();
        p.setStartedAt(System.currentTimeMillis());
        p.setTotalPending(materialChunkMapper.countPendingEmbedding());
        p.setDimension(embeddingService.dimension());
        this.current = p;
        doBackfill(limit, p);
        p.setCostMs(System.currentTimeMillis() - p.getStartedAt());
        p.setRemaining(materialChunkMapper.countPendingEmbedding());
        return p;
    }

    /**
     * 真正的补偿循环，同步和异步共用。
     *
     * @param limit    本次最多处理多少条
     * @param progress 进度对象，每批更新一次，页面靠它显示进度条
     */
    private void doBackfill(int limit, Progress progress) {
        int maxRows = limit > 0 ? Math.min(limit, MAX_ROWS_PER_CALL) : MAX_ROWS_PER_CALL;
        int batchSize = embeddingProperties.getBatchSize() > 0 ? embeddingProperties.getBatchSize() : 20;
        int consecutiveFail = 0;

        while (progress.getScanned() < maxRows) {
            int pageSize = Math.min(batchSize, maxRows - progress.getScanned());
            // 每轮都重新取：成功写回的片段 index_status 变 1，自然从待处理集合里消失
            List<MaterialChunk> pending = materialChunkMapper.selectPendingEmbedding(pageSize);
            if (pending.isEmpty()) {
                break;
            }
            progress.addScanned(pending.size());

            try {
                List<String> texts = new ArrayList<>(pending.size());
                for (MaterialChunk chunk : pending) {
                    texts.add(toEmbedText(chunk));
                }
                List<float[]> vectors = embeddingService.embedBatch(texts);

                List<MaterialChunk> toUpdate = new ArrayList<>(pending.size());
                for (int i = 0; i < pending.size(); i++) {
                    float[] vector = vectors.get(i);
                    MaterialChunk row = new MaterialChunk();
                    row.setId(pending.get(i).getId());
                    row.setEmbedding(VectorUtils.toBytes(vector));
                    row.setEmbeddingDim(vector.length);
                    row.setIndexStatus(1);
                    toUpdate.add(row);
                }
                // 注意：多条 UPDATE 拼成的批次，JDBC 只回报最后一条的影响行数，
                // 所以这里按本批条数计数，不能依赖返回值，否则统计会严重偏小
                materialChunkMapper.updateEmbeddings(toUpdate);
                progress.addUpdated(toUpdate.size());
                consecutiveFail = 0;
            } catch (Exception e) {
                progress.addFailed(pending.size());
                progress.setError(e.getMessage());
                consecutiveFail++;
                log.warn("补偿批次失败，本批 {} 条跳过：{}", pending.size(), e.getMessage());
                // 标记为失败，下次调用会被重新捞出来（条件是 index_status <> 1）
                List<MaterialChunk> markFailed = new ArrayList<>(pending.size());
                for (MaterialChunk chunk : pending) {
                    MaterialChunk row = new MaterialChunk();
                    row.setId(chunk.getId());
                    row.setIndexStatus(2);
                    markFailed.add(row);
                }
                try {
                    materialChunkMapper.updateEmbeddings(markFailed);
                } catch (Exception ignore) {
                    log.warn("标记失败状态也失败，忽略：{}", ignore.getMessage());
                }
                if (consecutiveFail >= MAX_CONSECUTIVE_FAIL_BATCHES) {
                    log.warn("连续 {} 批失败，提前结束本次补偿", consecutiveFail);
                    break;
                }
            }
        }
        progress.setDimension(embeddingService.dimension());
    }

    /**
     * 拼向量化输入：标题路径 + 正文。
     *
     * <p>和入库时保持一致，否则补出来的向量和实时入库的向量不在同一语义空间。</p>
     *
     * @param chunk 片段
     * @return 待向量化文本
     */
    private String toEmbedText(MaterialChunk chunk) {
        String text = (chunk.getHeadingPath() == null ? "" : chunk.getHeadingPath())
                + "\n" + (chunk.getContent() == null ? "" : chunk.getContent());
        return text.length() > MAX_EMBED_CHARS ? text.substring(0, MAX_EMBED_CHARS) : text;
    }

    /**
     * 补偿进度。既能当同步调用的返回值，也能当异步任务的实时状态。
     *
     * <p>字段全部用原子类型/volatile，异步线程写、HTTP 线程读，不加锁也能保证可见性。
     * 这里不用 Lombok：计数字段是 AtomicInteger，生成的 getter 返回 AtomicInteger
     * 会和下面按 int 读的方法签名冲突，手写更清楚。</p>
     */
    public static class Progress {
        /** 是否正在跑 */
        private volatile boolean running;
        /** 本次计划处理条数（任务开始时的待处理总数） */
        private volatile long totalPending;
        /** 剩余待处理条数（读进度时实时算） */
        private volatile long remaining;
        /** 已捞取条数 */
        private final AtomicInteger scanned = new AtomicInteger();
        /** 成功写回条数 */
        private final AtomicInteger updated = new AtomicInteger();
        /** 失败条数 */
        private final AtomicInteger failed = new AtomicInteger();
        /** 向量维度 */
        private volatile int dimension;
        /** 开始时间戳 */
        private volatile long startedAt;
        /** 耗时，任务结束后才有值 */
        private volatile long costMs;
        /** 最近一次错误信息 */
        private volatile String error;

        /** 完成百分比 0~100，前端进度条直接用 */
        public int getPercent() {
            if (totalPending <= 0) {
                return running ? 0 : 100;
            }
            int p = (int) (scanned.get() * 100L / totalPending);
            return Math.min(100, p);
        }

        public boolean isRunning() { return running; }
        public void setRunning(boolean running) { this.running = running; }

        public long getTotalPending() { return totalPending; }
        public void setTotalPending(long totalPending) { this.totalPending = totalPending; }

        public long getRemaining() { return remaining; }
        public void setRemaining(long remaining) { this.remaining = remaining; }

        public int getScanned() { return scanned.get(); }
        public void setScanned(int v) { scanned.set(v); }
        public void addScanned(int v) { scanned.addAndGet(v); }

        public int getUpdated() { return updated.get(); }
        public void setUpdated(int v) { updated.set(v); }
        public void addUpdated(int v) { updated.addAndGet(v); }

        public int getFailed() { return failed.get(); }
        public void setFailed(int v) { failed.set(v); }
        public void addFailed(int v) { failed.addAndGet(v); }

        public int getDimension() { return dimension; }
        public void setDimension(int dimension) { this.dimension = dimension; }

        public long getStartedAt() { return startedAt; }
        public void setStartedAt(long startedAt) { this.startedAt = startedAt; }

        public long getCostMs() { return costMs; }
        public void setCostMs(long costMs) { this.costMs = costMs; }

        public String getError() { return error; }
        public void setError(String error) { this.error = error; }
    }
}
