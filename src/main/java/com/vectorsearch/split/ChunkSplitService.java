package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocElement;
import com.vectorsearch.split.model.DocxParseResult;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 切分门面：外部只需要调这里。
 *
 * <p>内部由三个协作对象组成：DocxParser（解析）→ HeadingDetector（标题识别）→
 * ChunkSplitter（切分）。参数全部来自 application.yml 的 split 节点。</p>
 *
 * <p>解析结果现在比"一堆文字"多两样东西：每个元素在原文中的 body 下标，
 * 以及原文的全部图片。前者用于裁片段，后者用于图片检索。</p>
 */
@Slf4j
@Service
public class ChunkSplitService {

    private final DocxParser parser;

    private final SplitProperties defaultProperties;

    public ChunkSplitService(SplitProperties properties) {
        HeadingDetector detector = new HeadingDetector();
        detector.setMaxHeadingLength(properties.getMaxHeadingLength());
        this.parser = new DocxParser(detector, new MarkdownTableConverter());
        this.defaultProperties = properties;
    }

    /**
     * 从输入流切分，使用配置文件里的默认参数。
     *
     * @param in       docx 输入流，由调用方关闭外层流
     * @param fileName 文件名，用于生成标题路径根节点
     * @return 切分结果
     * @throws IOException 读取失败
     */
    public SplitResult split(InputStream in, String fileName) throws IOException {
        return split(in, fileName, null);
    }

    /**
     * 从输入流切分，可临时覆盖参数。
     *
     * @param in         docx 输入流
     * @param fileName   文件名
     * @param override   覆盖参数，null 表示用默认
     * @return 切分结果
     * @throws IOException 读取失败
     */
    public SplitResult split(InputStream in, String fileName, SplitProperties override) throws IOException {
        DocxParseResult parsed = parser.parseDocument(in);
        return build(fileName, parsed, override);
    }

    /**
     * 从文件切分，带图片信息。入库走这个。
     *
     * @param file     docx 文件
     * @param override 覆盖参数，null 用默认
     * @return 切分结果
     * @throws IOException 读取失败
     */
    public SplitResult splitDocument(File file, SplitProperties override) throws IOException {
        return splitDocument(file, file.getName(), override);
    }

    /**
     * 按磁盘文件切分，并显式指定用于生成标题路径根节点的文件名。
     *
     * <p>上传接口拿到的是 {@code MultipartFile}，落盘时不得不存成 {@code upload-123456.docx}
     * 这种临时名。若直接用 {@code File#getName()} 当根节点，标题路径第一段就会变成
     * {@code upload-123456}，检索结果页上全是这种看不出是什么的串。所以要能单独传原始文件名。</p>
     *
     * @param file     磁盘上的 docx 文件
     * @param fileName 原始文件名，用于标题路径根节点
     * @param override 临时覆盖的切分参数，可空
     * @return 切分结果
     * @throws IOException 文件打不开或格式不对
     */
    public SplitResult splitDocument(File file, String fileName, SplitProperties override) throws IOException {
        if (file == null || !file.exists()) {
            throw new IllegalArgumentException("文件不存在：" + (file == null ? "null" : file.getAbsolutePath()));
        }
        try (InputStream in = Files.newInputStream(file.toPath())) {
            DocxParseResult parsed = parser.parseDocument(in);
            return build(fileName, parsed, override);
        }
    }

    private SplitResult build(String fileName, DocxParseResult parsed, SplitProperties override) {
        SplitProperties effective = override == null ? defaultProperties : override;
        List<ChunkDraft> chunks = new ChunkSplitter(effective).split(fileName, parsed.getElements());
        SplitResult result = new SplitResult(fileName, chunks);
        result.setBodyElementCount(parsed.getBodyElementCount());
        result.setImages(parsed.getImages());
        log.info("切分完成：{}", result.getReport().summary());
        return result;
    }

    /**
     * 默认参数的一份拷贝，供调用方在默认值基础上做局部覆盖。
     *
     * @return 参数副本
     */
    public SplitProperties copyDefaultProperties() {
        SplitProperties copy = new SplitProperties();
        copy.setMinChars(defaultProperties.getMinChars());
        copy.setMaxChars(defaultProperties.getMaxChars());
        copy.setOverlapChars(defaultProperties.getOverlapChars());
        copy.setIncludeFileName(defaultProperties.isIncludeFileName());
        copy.setMaxHeadingLength(defaultProperties.getMaxHeadingLength());
        return copy;
    }

    /**
     * 从文件切分（不带图片信息的老接口）。
     *
     * @param file docx 文件（老格式 .doc 需先转成 docx）
     * @return 切分结果
     * @throws IOException 读取失败
     */
    public SplitResult split(File file) throws IOException {
        return splitDocument(file, null);
    }

    /**
     * 直接对已解析的元素列表切分，方便单测和调试。
     *
     * @param fileName 文件名
     * @param elements 元素列表
     * @return 切分结果
     */
    public SplitResult splitElements(String fileName, List<DocElement> elements) {
        List<ChunkDraft> chunks = new ChunkSplitter(defaultProperties).split(fileName, elements);
        return new SplitResult(fileName, chunks);
    }

    /**
     * 带参数覆盖的元素级切分，供调试页临时调阈值。
     *
     * @param fileName 文件名
     * @param elements 元素列表
     * @param override 覆盖参数
     * @return 切分结果
     */
    public SplitResult splitElements(String fileName, List<DocElement> elements, SplitProperties override) {
        SplitProperties effective = override == null ? defaultProperties : override;
        List<ChunkDraft> chunks = new ChunkSplitter(effective).split(fileName, elements);
        return new SplitResult(fileName, chunks);
    }

    /**
     * 供预览接口使用：解析 + 切分，返回完整解析结果（含图片）。
     *
     * @param in       输入流
     * @param fileName 文件名
     * @param override 覆盖参数
     * @return 解析结果
     * @throws IOException 读取失败
     */
    public DocxParseResult parseOnly(InputStream in, String fileName, SplitProperties override) throws IOException {
        return parser.parseDocument(in);
    }
}
