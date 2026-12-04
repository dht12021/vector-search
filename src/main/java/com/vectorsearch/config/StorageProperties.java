package com.vectorsearch.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 素材文件存储配置，对应 application.yml 里的 storage 节点。
 *
 * <p>存的是原文档和裁出来的片段 docx，不放数据库。SQL Server 存二进制
 * 会让备份体积成倍涨，而且下载还得走接口转发，不如直接给路径。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "storage")
public class StorageProperties {

    /**
     * 存储根目录。支持绝对路径；填相对路径时相对进程工作目录。
     *
     * <p>目录结构：</p>
     * <pre>
     * data/
     *   source/{fileId}/v{version}.docx     原始文档留档
     *   slices/{fileId}/v{version}/{n}.docx 裁出来的片段
     *   images/{fileId}/v{version}/{n}_{k}.png  片段里的图
     * </pre>
     */
    private String root = "data";

    /** 是否给片段文件设成只读，防止误改导致和库里文字对不上 */
    private boolean readOnlySlice = true;
}
