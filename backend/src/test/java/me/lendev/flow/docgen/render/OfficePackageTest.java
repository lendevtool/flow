package me.lendev.flow.docgen.render;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 通过实际包解析入口检查主部件、图表工作簿和包级资源上限。
 */
class OfficePackageTest {
    private static final String MAIN = "word/document.xml";
    private static final String MANIFEST = "[Content_Types].xml";
    private static final String ROOT = "_rels/.rels";
    private static final String BOOK = "word/embeddings/book.xlsx";
    private static final String CHART_RELS = "word/charts/_rels/chart1.xml.rels";
    private static final String BOOK_TARGET = "../embeddings/book.xlsx";
    private static final String OFFICE = "application/vnd.openxmlformats-officedocument.";
    private static final String WORD_TYPE = OFFICE + "wordprocessingml.document.main+xml";
    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String TYPES_NS = "http://schemas.openxmlformats.org/package/2006/content-types";

    private static byte[] xml(String text) {
        return text.getBytes(UTF_8);
    }

    private static byte[] manifest(String namespace, String tag, String main, String type) {
        return xml("<%s xmlns='%s'>%n<Override PartName='/%s' ContentType='%s'/>%n</%s>"
                .formatted(tag, namespace, main, type, tag));
    }

    private static String relation(int id, String kind, String target) {
        return "<Relationship Id='rId%d' Type='http://schemas.openxmlformats.org/officeDocument/2006/relationships/%s' Target='%s'/>"
                .formatted(id, kind, target);
    }

    private static byte[] relations(String... links) {
        return xml("<Relationships xmlns='http://schemas.openxmlformats.org/package/2006/relationships'>"
                + String.join("", links) + "</Relationships>");
    }

    private static Map<String, byte[]> parts(String main, String type, String document) {
        var parts = new LinkedHashMap<String, byte[]>();
        parts.put(MANIFEST, manifest(TYPES_NS, "Types", main, type));
        parts.put(ROOT, relations(relation(1, "officeDocument", main)));
        parts.put(main, xml(document));
        return parts;
    }

    private static Map<String, byte[]> word(String content) {
        return parts(MAIN, WORD_TYPE, "<document xmlns='" + WORD_NS + "'><body>" + content + "</body></document>");
    }

    private static Map<String, byte[]> workbook(String content) {
        return parts("xl/workbook.xml", OFFICE + "spreadsheetml.sheet.main+xml",
                "<workbook xmlns='http://schemas.openxmlformats.org/spreadsheetml/2006/main'>" + content + "</workbook>");
    }

    private static Map<String, byte[]> chart(Map<String, byte[]> book) throws IOException {
        var parts = word("");
        parts.put("word/charts/chart1.xml", xml("<chart/>"));
        parts.put("word/_rels/document.xml.rels", relations(relation(1, "chart", "charts/chart1.xml")));
        parts.put(CHART_RELS, relations(relation(1, "package", BOOK_TARGET)));
        parts.put(BOOK, zip(book));
        return parts;
    }

    private static byte[] zip(Map<String, byte[]> parts) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static RenderFailure rejected(byte[] data, String code) {
        var parser = new OfficePackage();
        var failure = assertThrows(RenderFailure.class, () -> parser.inspect(data));
        assertEquals(code, failure.code(), failure::getMessage);
        assertEquals("$", failure.path());
        return failure;
    }

    private static void invalid(Map<String, byte[]> parts, String reason) throws IOException {
        assertEquals(reason, rejected(zip(parts), "INVALID_TEMPLATE").getMessage());
    }

    @Test
    void validFieldsAndChartWorkbookStayInTheirOwnPackage() throws IOException {
        var word = word("<instrText>PAGE</instrText><instrText> TOC \\h </instrText>");
        assertEquals("document", new OfficePackage().inspect(zip(word)).get(MAIN).getDocumentElement().getLocalName());
        var inspected = new OfficePackage().inspect(zip(chart(workbook("<sheets/>"))));
        assertTrue(inspected.containsKey(CHART_RELS));
        assertFalse(inspected.containsKey("xl/workbook.xml"));
    }

    @Test
    void absentEmptyAndOversizeFilesAreDistinguished() {
        rejected(null, "UNSUPPORTED_FILE_TYPE");
        rejected(new byte[0], "UNSUPPORTED_FILE_TYPE");
        rejected(new byte[OfficePackage.MAX_FILE + 1], "FILE_TOO_LARGE");
    }

    @ParameterizedTest
    @ValueSource(strings = {MAIN, MANIFEST, ROOT})
    void missingRequiredPartIsUnsupported(String key) throws IOException {
        var parts = word("");
        parts.remove(key);
        rejected(zip(parts), "UNSUPPORTED_FILE_TYPE");
    }

    @Test
    void documentAndManifestMustMatchBothNamespaceAndRootElement() throws IOException {
        var parts = word("");
        parts.put(MAIN, xml("<document xmlns='urn:other'/>"));
        invalid(parts, "包主部件与文件类型不一致");
        parts.put(MAIN, xml("<body xmlns='" + WORD_NS + "'/>"));
        invalid(parts, "包主部件与文件类型不一致");

        parts = word("");
        parts.put(MANIFEST, manifest("urn:other", "Types", MAIN, WORD_TYPE));
        invalid(parts, "包的类型清单格式不正确");
        parts.put(MANIFEST, manifest(TYPES_NS, "Type", MAIN, WORD_TYPE));
        invalid(parts, "包的类型清单格式不正确");
        parts.put(MANIFEST, manifest(TYPES_NS, "Types", MAIN, "application/xml"));
        rejected(zip(parts), "UNSUPPORTED_FILE_TYPE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/plain", OFFICE + "unknown", OFFICE + "unknown+xml"})
    void unknownContentTypeIsRejected(String type) throws IOException {
        var parts = word("");
        parts.put(MANIFEST, manifest(TYPES_NS, "Types", MAIN, type));
        invalid(parts, "不允许的部件类型");
    }

    @ParameterizedTest
    @ValueSource(strings = {"note.xml", "other/note.xml", "word/a:b.xml", "word/note", "word/note.txt", "word/a..b.xml"})
    void invalidPartNamesAreRejectedBeforeParsing(String name) throws IOException {
        var parts = word("");
        parts.put(name, xml("<note/>"));
        invalid(parts, "不允许的包部件");
    }

    @Test
    void partNameLimitIncludesDirectoryAndExtension() throws IOException {
        var parts = word("");
        parts.put("word/" + "a".repeat(247) + ".xml", xml("<note/>"));
        assertEquals(4, new OfficePackage().inspect(zip(parts)).size());
        parts.put("word/" + "b".repeat(248) + ".xml", xml("<note/>"));
        invalid(parts, "不允许的包部件");
    }

    @Test
    void directoriesMustBeEmptyAndCountTowardsEntryLimit() throws IOException {
        var parts = word("");
        parts.put("word/", xml("content"));
        invalid(parts, "目录条目不可包含内容");
        parts.remove("word/");
        for (int i = 0; i < 1197; i++) {
            parts.put("word/folder" + i + "/", new byte[0]);
        }
        assertEquals(3, new OfficePackage().inspect(zip(parts)).size());
        parts.put("word/extra/", new byte[0]);
        invalid(parts, "压缩包条目过多");
    }

    @Test
    void mainRelationshipMustBeUniqueAndPointToDocumentFromPackageRoot() throws IOException {
        var parts = word("");
        var main = relation(1, "officeDocument", MAIN);
        parts.put(ROOT, relations());
        invalid(parts, "包须有唯一主文档关系");
        parts.put(ROOT, relations(main, relation(2, "officeDocument", MAIN)));
        invalid(parts, "包须有唯一主文档关系");
        parts.put("word/styles.xml", xml("<styles/>"));
        parts.put(ROOT, relations(relation(1, "officeDocument", "word/styles.xml")));
        invalid(parts, "包主关系未指向正确部件");
        parts.put(ROOT, relations(main));
        parts.put("word/_rels/document.xml.rels", relations(relation(1, "officeDocument", "document.xml")));
        invalid(parts, "包主关系未指向正确部件");
    }

    @ParameterizedTest
    @CsvSource({"unknown,word/document.xml", "styles,word/styles.xml?version=1", "styles,//example.invalid/styles.xml",
            "styles,urn:styles"})
    void onlySupportedLocalRelationshipsAreAccepted(String kind, String target) throws IOException {
        var parts = word("");
        parts.put(ROOT, relations(relation(1, "officeDocument", MAIN), relation(2, kind, target)));
        invalid(parts, "文档包含未允许的关系");
    }

    @Test
    void internalRelationshipMustIdentifyExistingPart() throws IOException {
        var parts = word("");
        parts.put(ROOT, relations(relation(1, "officeDocument", MAIN), relation(2, "styles", "word/styles.xml")));
        invalid(parts, "内部关系未指向文档部件");
    }

    @Test
    void onlyChartCanBindWorkbookAndOnlyOnce() throws IOException {
        var parts = chart(workbook(""));
        parts.remove(CHART_RELS);
        invalid(parts, "内嵌工作簿必须属于图表");
        parts.put(CHART_RELS, relations(relation(1, "package", BOOK_TARGET), relation(2, "package", BOOK_TARGET)));
        invalid(parts, "只允许图表绑定内嵌工作簿");
        parts.put(CHART_RELS, relations(relation(1, "package", "chart1.xml")));
        invalid(parts, "只允许图表绑定内嵌工作簿");
        parts.remove(CHART_RELS);
        parts.put(ROOT, relations(relation(1, "officeDocument", MAIN), relation(2, "package", BOOK)));
        invalid(parts, "只允许图表绑定内嵌工作簿");
    }

    @Test
    void workbookMustContainOnlyDataAndCannotNestAnotherWorkbook() throws IOException {
        invalid(chart(workbook("<definedName/>")), "内嵌工作簿仅允许数据");
        var outer = workbook("");
        outer.put(BOOK, zip(workbook("")));
        invalid(chart(outer), "仅允许图表内嵌工作簿");
        var parts = word("");
        parts.put("word/book.xlsx", zip(workbook("")));
        invalid(parts, "仅允许图表内嵌工作簿");
    }

    @Test
    void unsupportedMarkupAndFieldLimitsAreCheckedIndependently() throws IOException {
        invalid(word("<altChunk/>"), "文档包含未支持的可执行或外部内容");
        invalid(word("<instrText>DATE</instrText>"), "仅支持目录和页码域");
        var field = "<instrText>PAGE" + " ".repeat(252);
        assertTrue(new OfficePackage().inspect(zip(word(field + "</instrText>"))).containsKey(MAIN));
        invalid(word(field + " </instrText>"), "仅支持目录和页码域");
    }

    @Test
    void imageLimitExcludesThumbnailAndRejectsUnexpectedLocation() throws IOException {
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes));
        var image = bytes.toByteArray();
        var parts = word("");
        parts.put("word/logo.png", image);
        invalid(parts, "图片部件位置非法");
        parts.remove("word/logo.png");
        parts.put("docProps/thumbnail.png", image);
        for (int i = 1; i <= 10; i++) {
            parts.put("word/media/image" + i + ".png", image);
        }
        assertTrue(new OfficePackage().inspect(zip(parts)).containsKey(MAIN));
        parts.put("word/media/image11.png", image);
        invalid(parts, "模板图片数量超过限制");
    }

    @Test
    void oversizeImageIsRejectedBeforeDecoding() throws IOException {
        var parts = word("");
        var bytes = new byte[1024 * 1024 + 1];
        new Random(13).nextBytes(bytes);
        parts.put("word/media/large.png", bytes);
        invalid(parts, "单张图片超过大小限制");
    }
}
