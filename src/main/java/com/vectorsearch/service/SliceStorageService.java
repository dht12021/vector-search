package com.vectorsearch.service;

import com.vectorsearch.config.StorageProperties;
import com.vectorsearch.split.DocxSliceService;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 素材存储服务：原文档留档、片段裁片、图片导出。
 *
 * <p>库里只存相对路径（相对 {@code storage.root}），换机器、换目录时不用改数据。
 * 相对路径统一用正斜杠，Linux 部署也不会出岔子。</p>
 */
@Slf4j
@Service
public class SliceStorageService {

    private final StorageProperties properties;

    public SliceStorageService(StorageProperties properties) {
        this.properties = properties;
    }

    /** 存储根目录的绝对路径 */
    public Path root() {
        Path root = Paths.get(properties.getRoot());
        return root.toAbsolutePath();
    }

    /**
     * 把原始 docx 存一份档。
     *
     * <p>没有原文档就裁不出片段，所以入库时一定要留。
     * 已经存在同版本文件时直接覆盖（同一版本重复入库没什么好保留的）。</p>
     *
     * @param source  上传的原始文件
     * @param fileId  文件ID
     * @param version 版本号
     * @return 相对路径，如 {@code source/1796178775466/v1.docx}
     * @throws IOException 复制失败
     */
    public String saveSource(File source, long fileId, int version) throws IOException {
        Path dir = root().resolve("source").resolve(String.valueOf(fileId));
        Files.createDirectories(dir);
        Path target = dir.resolve("v" + version + ".docx");
        if (source.getAbsoluteFile().toPath().equals(target.toAbsolutePath())) {
            return relativize(target);
        }
        Files.copy(source.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
        log.debug("原文档已留档：{}", target);
        return relativize(target);
    }

    /**
     * 按元素区间裁出一个片段文件。
     *
     * @param sourceFile   原文档绝对路径
     * @param fileId       文件ID
     * @param version      版本号
     * @param chunkNo      片段序号
     * @param elementStart 起始 body 元素下标
     * @param elementEnd   结束 body 元素下标（含）
     * @return 相对路径；区间无效时返回 null
     * @throws IOException 裁片失败
     */
    public String saveSlice(Path sourceFile, long fileId, int version, int chunkNo,
                            int elementStart, int elementEnd) throws IOException {
        if (elementStart < 0 || elementEnd < elementStart) {
            return null;
        }
        Path dir = root().resolve("slices").resolve(String.valueOf(fileId)).resolve("v" + version);
        Files.createDirectories(dir);
        Path target = dir.resolve(chunkNo + ".docx");

        try {
            DocxSliceService.slice(sourceFile.toFile(), elementStart, elementEnd, target.toFile());
        } catch (Exception e) {
            throw new IOException("裁片失败 chunkNo=" + chunkNo + "：", e);
        }
        if (properties.isReadOnlySlice()) {
            target.toFile().setReadOnly();
        }
        return relativize(target);
    }

    /**
     * 导出一张图片。
     *
     * @param data    图片二进制
     * @param fileId  文件ID
     * @param version 版本号
     * @param chunkNo 片段序号
     * @param seq     片段内图片序号
     * @param ext     扩展名
     * @return 相对路径
     * @throws IOException 写盘失败
     */
    public String saveImage(byte[] data, long fileId, int version, int chunkNo,
                            int seq, String ext) throws IOException {
        Path dir = root().resolve("images").resolve(String.valueOf(fileId)).resolve("v" + version);
        Files.createDirectories(dir);
        String safeExt = (ext == null || ext.isEmpty()) ? "bin" : ext.replaceAll("[^a-zA-Z0-9]", "");
        Path target = dir.resolve(chunkNo + "_" + seq + "." + safeExt);
        Files.write(target, data);
        return relativize(target);
    }

    /** 相对路径 → 绝对路径，用于下载 */
    public Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) {
            return null;
        }
        return root().resolve(relativePath.replace('\\', '/'));
    }

    /** 绝对路径 → 相对 root 的路径，统一正斜杠 */
    private String relativize(Path absolute) {
        Path rootPath = root();
        Path normalized = absolute.toAbsolutePath().normalize();
        if (normalized.startsWith(rootPath)) {
            return rootPath.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString().replace('\\', '/');
    }
}
