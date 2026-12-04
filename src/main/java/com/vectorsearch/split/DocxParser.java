package com.vectorsearch.split;

import com.vectorsearch.split.model.DocElement;
import com.vectorsearch.split.model.DocImage;
import com.vectorsearch.split.model.DocxParseResult;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;

/**
 * docx 解析器：按文档顺序把段落和表格摊平成一维元素列表，同时记录每张图片。
 *
 * <p>关键点：必须用 {@code getBodyElements()} 顺序遍历，不能先取所有段落再取所有表格，
 * 否则表格会全部跑到文末，切分时"表格属于哪一节"就丢了。</p>
 *
 * <p>每个元素都带上 {@code bodyIndex}（它在 body 里的下标）。这是裁片段的锚点：
 * 片段入库时存下起止下标，需要时照着区间把原文档裁一份，样式和图片原样保留。</p>
 *
 * <p>图片处理的三个要点：</p>
 * <ol>
 *   <li><b>纯图段落不能跳过</b>。老实现遇到 {@code getText()} 为空就 continue，
 *       一张独占一段的图会连同图片一起消失，正文里"如下图所示"的图题就成了悬空引用。</li>
 *   <li>图片二进制单独收集，不塞进 DocElement，靠 bodyIndex 对应回来。</li>
 *   <li>表格单元格里的图也要收，标书里"营业执照扫件放表格里"很常见。</li>
 * </ol>
 *
 * <p>局限：文本框、页眉页脚、脚注里的内容 POI 默认取不到；老格式 .doc 不支持，
 * 需先转 docx（LibreOffice 或 Word 另存）。</p>
 */
@Slf4j
public class DocxParser {

    /**
     * POI 默认的 zip 压缩比保护阈值是 1%（{@code ZipSecureFile.MIN_INFLATE_RATIO = 0.01}），
     * 也就是"解压后体积 / 压缩后体积 < 1%"时直接抛 Zip bomb detected。
     *
     * <p>现实里的招标/方案类 docx 经常内嵌几十上百个极小的 EMF/WMF 矢量图
     * （每个压缩后几百字节、解压后几十 KB，比值 0.008 左右），会被这条规则误杀。
     * 这里把阈值降到 0.1%，同时给单个条目设一个体积上限，防止真的炸弹文件。</p>
     */
    /** 单个 zip 条目解压后允许的最大体积：512MB，防止恶意文件把内存打爆。 */
    private static final long MAX_ENTRY_SIZE = 512L * 1024 * 1024;

    static {
        ZipSecureFile.setMinInflateRatio(0.001d);
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE);
    }

    private final HeadingDetector headingDetector;

    private final MarkdownTableConverter tableConverter;

    public DocxParser(HeadingDetector headingDetector, MarkdownTableConverter tableConverter) {
        this.headingDetector = headingDetector;
        this.tableConverter = tableConverter;
    }

    /**
     * 解析 docx：元素 + 图片 + body 元素总数。
     *
     * @param document POI 文档对象
     * @return 解析结果
     */
    public DocxParseResult parseDocument(XWPFDocument document) {
        DocxParseResult result = new DocxParseResult();
        List<IBodyElement> body = document.getBodyElements();
        List<DocElement> elements = new ArrayList<>();
        List<DocImage> images = new ArrayList<>();

        // 先扫一遍全文的自动编号，才知道哪个 numId 是多级列表。
        // 只认多级列表，是因为单级 numPr 多半是正文里的项目符号列表，
        // 把它当标题会把一整段话切成一堆碎片。
        Map<String, Integer> numLevelCounts = collectNumLevelCounts(body);

        for (int i = 0; i < body.size(); i++) {
            IBodyElement bodyElement = body.get(i);
            if (bodyElement instanceof XWPFParagraph) {
                XWPFParagraph paragraph = (XWPFParagraph) bodyElement;
                String text = HeadingDetector.normalize(paragraph.getText());

                List<DocImage> paragraphImages = new ArrayList<>();
                collectParagraphPictures(paragraph, i, text, paragraphImages);

                // 有图就必须留：哪怕没有文字，这一段也是正文的一部分
                if (text.isEmpty() && paragraphImages.isEmpty()) {
                    continue;
                }

                int level = text.isEmpty() ? 0 : headingDetector.detect(paragraph, numLevelCounts);

                // 纯图段落文字留空：正文里不写占位符，免得复制出来还要手动删。
                // 图的存在由 imageCount 和 material_image 表表达。
                DocElement element = DocElement.paragraph(text, level);
                element.setBodyIndex(i);
                element.setImageCount(paragraphImages.size());
                elements.add(element);

                images.addAll(paragraphImages);
            } else if (bodyElement instanceof XWPFTable) {
                XWPFTable table = (XWPFTable) bodyElement;
                List<DocImage> tableImages = new ArrayList<>();
                collectTablePictures(table, i, tableImages);

                String markdown = tableConverter.convert(table);
                if (markdown.isEmpty() && tableImages.isEmpty()) {
                    continue;
                }

                DocElement element = DocElement.table(markdown);
                element.setBodyIndex(i);
                element.setImageCount(tableImages.size());
                elements.add(element);

                images.addAll(tableImages);
            }
        }

        // 图片按出现顺序编号，便于落盘时命名
        int seq = 1;
        for (DocImage image : images) {
            image.setSeq(seq++);
        }

        result.setElements(elements);
        result.setImages(images);
        result.setBodyElementCount(body.size());
        log.debug("文档解析完成：body 元素 {} 个，有效元素 {} 个，图片 {} 张",
                body.size(), elements.size(), images.size());
        return result;
    }

    /**
     * 统计每个自动编号 numId 在本文档里用到了几个层级。
     *
     * <p>多级列表（如"一、"下面挂"（一）"再挂"1."）在 Word 里是同一个 numId 的不同 ilvl；
     * 单级列表只有 ilvl=0。后者通常是正文条目，不参与标题判定。</p>
     *
     * @param body body 元素列表
     * @return numId → 用到的层级数
     */
    private Map<String, Integer> collectNumLevelCounts(List<IBodyElement> body) {
        Map<String, Set<Integer>> levels = new HashMap<>();
        for (IBodyElement bodyElement : body) {
            if (!(bodyElement instanceof XWPFParagraph)) {
                continue;
            }
            XWPFParagraph paragraph = (XWPFParagraph) bodyElement;
            CTPPr ppr = paragraph.getCTP() == null ? null : paragraph.getCTP().getPPr();
            if (ppr == null || !ppr.isSetNumPr() || ppr.getNumPr() == null) {
                continue;
            }
            CTNumPr numPr = ppr.getNumPr();
            if (numPr.getNumId() == null || numPr.getNumId().getVal() == null) {
                continue;
            }
            int ilvl = numPr.getIlvl() != null && numPr.getIlvl().getVal() != null
                    ? numPr.getIlvl().getVal().intValue() : 0;
            levels.computeIfAbsent(String.valueOf(numPr.getNumId().getVal()),
                    key -> new HashSet<>()).add(ilvl);
        }
        Map<String, Integer> counts = new HashMap<>();
        levels.forEach((numId, set) -> counts.put(numId, set.size()));
        return counts;
    }

    /**
     * 兼容旧调用：只要元素列表。
     *
     * @param document POI 文档对象
     * @return 元素列表
     */
    public List<DocElement> parse(XWPFDocument document) {
        return parseDocument(document).getElements();
    }

    /**
     * 解析 docx 输入流。调用方负责关闭外层流。
     *
     * @param in docx 输入流
     * @return 元素列表
     * @throws IOException 读取失败
     */
    public List<DocElement> parse(InputStream in) throws IOException {
        try (XWPFDocument document = new XWPFDocument(in)) {
            return parse(document);
        }
    }

    /**
     * 解析 docx 输入流，带图片。
     *
     * @param in docx 输入流，由调用方关闭
     * @return 解析结果
     * @throws IOException 读取失败
     */
    public DocxParseResult parseDocument(InputStream in) throws IOException {
        try (XWPFDocument document = new XWPFDocument(in)) {
            return parseDocument(document);
        }
    }

    /** 收集一个段落里所有 run 的内嵌图 */
    private void collectParagraphPictures(XWPFParagraph paragraph, int bodyIndex, String text,
                                          List<DocImage> target) {
        for (XWPFRun run : paragraph.getRuns()) {
            for (XWPFPicture picture : run.getEmbeddedPictures()) {
                XWPFPictureData data = picture.getPictureData();
                if (data == null) {
                    continue;
                }
                DocImage image = new DocImage();
                image.setBodyIndex(bodyIndex);
                image.setMediaName(data.getFileName());
                image.setExtension(extensionOf(data.getFileName(), data.getPackagePart().getContentType()));
                image.setContentType(data.getPackagePart().getContentType());
                image.setData(data.getData());
                image.setParagraphText(text);
                fillPixelSize(image);
                target.add(image);
            }
        }
    }

    /** 收集表格（含嵌套表格）里所有单元格段落的图 */
    private void collectTablePictures(XWPFTable table, int bodyIndex, List<DocImage> target) {
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFParagraph paragraph : cell.getParagraphs()) {
                    String text = HeadingDetector.normalize(paragraph.getText());
                    collectParagraphPictures(paragraph, bodyIndex, text, target);
                }
                // 单元格里可能还有嵌套表格，逐层收
                for (XWPFTable nested : cell.getTables()) {
                    collectTablePictures(nested, bodyIndex, target);
                }
            }
        }
    }

    /** 用 ImageIO 读真实像素尺寸；EMF/WMF 读不出来，留 0 不报错 */
    private void fillPixelSize(DocImage image) {
        byte[] data = image.getData();
        if (data == null || data.length == 0) {
            return;
        }
        try {
            BufferedImage buffered = ImageIO.read(new ByteArrayInputStream(data));
            if (buffered != null) {
                image.setWidth(buffered.getWidth());
                image.setHeight(buffered.getHeight());
            }
        } catch (IOException | RuntimeException e) {
            log.debug("读图片尺寸失败，跳过：{}", image.getMediaName());
        }
    }

    /** 从文件名或 content-type 推扩展名 */
    private String extensionOf(String fileName, String contentType) {
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot > 0 && dot < fileName.length() - 1) {
                return fileName.substring(dot + 1).toLowerCase();
            }
        }
        if (contentType != null) {
            int slash = contentType.lastIndexOf('/');
            if (slash > 0 && slash < contentType.length() - 1) {
                String sub = contentType.substring(slash + 1).toLowerCase();
                return "jpg".equals(sub) ? "jpeg" : sub;
            }
        }
        return "bin";
    }
}
