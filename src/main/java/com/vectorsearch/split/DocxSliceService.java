package com.vectorsearch.split;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按 body 元素区间从原 docx 裁出片段文件。
 *
 * <p>为什么用"删元素"而不是"拷贝元素"：一只文档里的一切（样式表、编号定义、图片关系、
 * 页眉页脚）都挂在包内的各个 part 上。拷贝元素到新文档要手工重建这些关系，
 * 图片的 r:embed 会失效、段落样式会退化成默认。反过来做——以原文档为模子，
 * 删掉不属于本片的元素——剩下的都是原对象，格式天然完整。</p>
 *
 * <p>裁剪的副作用是每个输出文件都还揣着原文档的全套图片二进制。实测 210 KB 的
 * 短文档裁出来三个片段全是 201 KB，其中有一个片段一张图都没有。所以必须补一步
 * "清理未被引用的图片"，否则 1267 个片段会把存储撑爆。</p>
 */
public final class DocxSliceService {

    /** 匹配 document.xml 里引用图片的关系 id，如 r:embed="rId5" */
    private static final Pattern IMAGE_REF = Pattern.compile("r:(?:embed|id|link)=\"(rId\\d+)\"");

    /** 图片关系的标准类型 */
    private static final String IMAGE_REL_TYPE =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image";

    private DocxSliceService() {
    }

    /**
     * 裁出 [start, end] 这段 body 元素，另存为一个独立 docx，并清理未引用的图片。
     *
     * @param source 原文档
     * @param start  起始 body 元素下标（含）
     * @param end    结束 body 元素下标（含）
     * @param target 输出文件
     * @return 输出文件的实际字节数
     * @throws Exception 读写失败
     */
    public static long slice(File source, int start, int end, File target) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(new FileInputStream(source))) {
            List<IBodyElement> body = doc.getBodyElements();
            if (body.isEmpty()) {
                throw new IllegalStateException("文档没有 body 元素：" + source);
            }
            int realStart = Math.max(0, start);
            int realEnd = Math.min(end, body.size() - 1);
            // 必须倒序删：正序删会让后续元素下标整体前移，区间判断随之失真
            for (int i = body.size() - 1; i >= 0; i--) {
                if (i < realStart || i > realEnd) {
                    doc.removeBodyElement(i);
                }
            }
            try (FileOutputStream fos = new FileOutputStream(target)) {
                doc.write(fos);
            }
        }
        removeUnusedImages(target);
        return target.length();
    }

    /**
     * 删掉包里没被 document.xml 引用的图片 part。
     *
     * <p>判断依据：document.xml 里出现 r:embed="rIdN"，才说明这张图还在正文里；
     * 不出现的说明它的段落已被裁掉，二进制留着只是白占体积。</p>
     *
     * @param docx 已经裁剪好的 docx
     * @throws Exception 读写失败
     */
    private static void removeUnusedImages(File docx) throws Exception {
        OPCPackage pkg = OPCPackage.open(docx, PackageAccess.READ_WRITE);
        try {
            PackagePart main = pkg.getPart(
                    org.apache.poi.openxml4j.opc.PackagingURIHelper
                            .createPartName("/word/document.xml"));
            if (main == null) {
                return;
            }
            String xml = readAll(main);

            List<String> candidates = new ArrayList<String>();
            for (org.apache.poi.openxml4j.opc.PackageRelationship rel : main.getRelationships()) {
                if (!IMAGE_REL_TYPE.equals(rel.getRelationshipType())) {
                    continue;
                }
                // 只认 r:embed="rIdN" 这种精确形式，避免 rId5 误命中 rId50
                Matcher m = IMAGE_REF.matcher(xml);
                boolean used = false;
                while (m.find()) {
                    if (m.group(1).equals(rel.getId())) {
                        used = true;
                        break;
                    }
                }
                if (!used) {
                    candidates.add(rel.getId());
                }
            }

            // 先收集关系再删除：边遍历边删关系会抛并发修改异常
            for (String rid : candidates) {
                PackagePart part = pkg.getPart(
                        org.apache.poi.openxml4j.opc.PackagingURIHelper
                                .createPartName(main.getRelationship(rid).getTargetURI().toString()));
                if (part != null) {
                    pkg.removePart(part);
                }
                main.removeRelationship(rid);
            }
        } finally {
            pkg.close();
        }
    }

    private static String readAll(PackagePart part) throws Exception {
        try (InputStream is = part.getInputStream()) {
            byte[] buf = new byte[8192];
            StringBuilder sb = new StringBuilder();
            int n;
            while ((n = is.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
            return sb.toString();
        }
    }
}
