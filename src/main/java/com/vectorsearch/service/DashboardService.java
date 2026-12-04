package com.vectorsearch.service;

import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.web.dto.DashboardData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 数据大板聚合服务：把库里几张聚合查询拼成一次性返回的结构。
 *
 * <p>四条 SQL 都是单表聚合，1267 行量级下总耗时 20ms 以内；
 * 即使涨到几十万行，走的也都是索引扫描，不需要缓存。</p>
 */
@Slf4j
@Service
public class DashboardService {

    private final MaterialChunkMapper materialChunkMapper;

    public DashboardService(MaterialChunkMapper materialChunkMapper) {
        this.materialChunkMapper = materialChunkMapper;
    }

    /**
     * 汇总大板数据。
     *
     * @return 总量、向量状态、字数分布、文件明细
     */
    public DashboardData load() {
        long start = System.currentTimeMillis();

        DashboardData data = new DashboardData();
        data.setOverview(materialChunkMapper.selectDashboardOverview());

        DashboardData.VectorInfo vector = materialChunkMapper.selectDashboardVector();
        long total = data.getOverview().getChunkCount();
        // 覆盖率、单条字节数在这里算，前端只负责显示
        vector.setCoverage(total > 0 ? vector.getDone() * 100.0 / total : 0.0);
        vector.setBytesPerVector(vector.getDimension() > 0 ? vector.getDimension() * 4 : 0);
        data.setVector(vector);

        DashboardData.BucketCounts counts = materialChunkMapper.selectDashboardBuckets();
        List<DashboardData.Bucket> buckets = new ArrayList<>();
        buckets.add(new DashboardData.Bucket("<200", counts.getB0()));
        buckets.add(new DashboardData.Bucket("200~400", counts.getB1()));
        buckets.add(new DashboardData.Bucket("400~600", counts.getB2()));
        buckets.add(new DashboardData.Bucket("600~800", counts.getB3()));
        buckets.add(new DashboardData.Bucket("800~1000", counts.getB4()));
        buckets.add(new DashboardData.Bucket("≥1000", counts.getB5()));
        data.setBuckets(buckets);

        data.setFiles(materialChunkMapper.selectDashboardFiles());
        data.setDeletedHistory(materialChunkMapper.countDeletedHistory());

        // 图片资产：OCR / caption 覆盖率在这里算，前端只显示
        DashboardData.ImageInfo images = materialChunkMapper.selectDashboardImages();
        images.setOcrCoverage(images.getTotal() > 0 ? images.getOcrDone() * 100.0 / images.getTotal() : 0.0);
        images.setCaptionCoverage(images.getTotal() > 0
                ? images.getCaptionDone() * 100.0 / images.getTotal() : 0.0);
        images.setAvgBytes(images.getTotal() > 0 ? images.getTotalBytes() / images.getTotal() : 0);
        data.setImages(images);

        List<DashboardData.ImageKind> kinds = new ArrayList<>();
        for (DashboardData.ImageKindRow row : materialChunkMapper.selectDashboardImageKinds()) {
            kinds.add(new DashboardData.ImageKind(row.getKind(), kindLabel(row.getKind()), row.getCnt()));
        }
        data.setImageKinds(kinds);

        // 文件明细补图片数：单独一次分组查询再回填，避免在文件聚合 SQL 里塞相关子查询
        Map<Long, Long> imageCountByFile = new HashMap<>();
        for (DashboardData.ImageFileCount row : materialChunkMapper.selectDashboardImageCounts()) {
            imageCountByFile.put(row.getFileId(), row.getImageCount());
        }
        for (DashboardData.FileItem file : data.getFiles()) {
            file.setImageCount(imageCountByFile.getOrDefault(file.getFileId(), 0L));
        }

        data.setGeneratedAt(System.currentTimeMillis());

        log.debug("数据大板聚合完成，耗时 {}ms", System.currentTimeMillis() - start);
        return data;
    }

    /**
     * image_kind 转中文标签。
     *
     * @param kind 入库时打的类型
     * @return 页面展示用文案
     */
    private String kindLabel(String kind) {
        if (kind == null) {
            return "其他";
        }
        switch (kind) {
            case "text": return "文字型";
            case "seal": return "印章";
            case "photo": return "照片";
            case "table": return "表格截图";
            case "signature": return "签名";
            default: return "其他";
        }
    }
}
