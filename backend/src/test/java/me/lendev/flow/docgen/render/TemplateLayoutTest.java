package me.lendev.flow.docgen.render;

import static me.lendev.flow.docgen.render.InputSchema.JSON;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import tools.jackson.databind.JsonNode;

/**
 * 用最小 Word 段落和表格校验标签作用域、配置路径和分组合并边界。
 */
class TemplateLayoutTest {
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final JsonNode ROOT = JSON.readTree("""
            {"type":"object","properties":{
               "flag":{"type":"boolean"},"title":{"type":"string"},"info":{"type":"object"},
               "rows":{"type":"array","items":{"type":"object","properties":{"id":{"type":"integer"}}}}
            }}
            """);
    private static final InputSchema SCHEMA = new InputSchema(ROOT);
    private static final String GROUP = """
            {"rowLoops":{"rows":{"groupBy":"id","mergeColumn":0}}}
            """;

    private static Document body(String... paragraphs) throws Exception {
        var doc = DocumentBuilderFactory.newNSInstance().newDocumentBuilder().newDocument();
        var body = doc.appendChild(doc.createElementNS(WORD, "body"));
        for (String text : paragraphs) {
            var p = body.appendChild(doc.createElementNS(WORD, "p"));
            p.appendChild(doc.createElementNS(WORD, "t")).setTextContent(text);
        }
        return doc;
    }

    private static TemplateLayout validate(String config, Document doc) {
        var layout = new TemplateLayout(SCHEMA, ROOT, JSON.readTree(config));
        layout.validate(Map.of("word/document.xml", doc));
        return layout;
    }

    private static void reject(String config, Document doc, String reason) {
        var failure = assertThrows(RenderFailure.class, () -> validate(config, doc));
        assertEquals("INVALID_TEMPLATE", failure.code());
        assertEquals(reason, failure.getMessage());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"conditions":{"flag":{"not":"flag"}}} | 派生条件必须使用新字段
            {"conditions":{"title.hidden":{"not":"flag"}}} | 派生条件必须使用新字段
            {"conditions":{"hidden":false}} | 派生条件必须使用新字段
            {"conditions":{"hidden":{}}} | 派生条件必须使用新字段
            {"conditions":{"hidden":{"not":true}}} | 派生条件必须使用新字段
            {"conditions":{"hidden":{"not":"title"}}} | 条件来源须为布尔字段
            {"conditions":{"hidden":{"not":"a..b"}}} | 条件来源须为布尔字段
            {"charts":{"title":"BAR"}} | 图表类型非法
            {"charts":{"info":"OTHER"}} | 图表类型非法
            {"charts":{"info":"BAR"},"subtemplates":{"info":{"templateVersionId":1}}} | 渲染配置路径非法或重复
            {"rowLoops":{"rows":1}} | 行循环必须引用数组
            {"rowLoops":{"title":{}}} | 行循环必须引用数组
            {"rowLoops":{"rows":{"groupBy":1,"mergeColumn":0}}} | 分组规则非法
            {"rowLoops":{"rows":{"groupBy":"id","mergeColumn":0.5}}} | 分组规则非法
            {"rowLoops":{"rows":{"groupBy":"id","mergeColumn":2147483648}}} | 分组规则非法
            {"rowLoops":{"rows":{"groupBy":"id","mergeColumn":-1}}} | 分组规则非法
            {"rowLoops":{"rows":{"groupBy":"..","mergeColumn":0}}} | 分组字段不存在
            {"rowLoops":{"rows":{"groupBy":"name","mergeColumn":0}}} | 分组字段不存在
            {"subtemplates":{"title":{"templateVersionId":1}}} | 子模板配置无效
            {"subtemplates":{"rows":false}} | 子模板配置无效
            {"subtemplates":{"info":{}}} | 子模板配置无效
            {"subtemplates":{"rows":{"templateVersionId":0}}} | 子模板版本非法
            """)
    void rejectsInconsistentConfiguration(String config, String reason) throws Exception {
        reject(config, body(), reason);
    }

    @Test
    void checksParagraphAndBlockScope() throws Exception {
        reject("{}", body("}}"), "模板标签未配对");
        reject("{}", body("{{title"), "模板标签未配对");
        reject("{}", body("{{=#this}}"), "当前元素标签只可用于标量列表");
        reject("{}", body("{{?rows}}", "{{=#this}}", "{{/rows}}"), "当前元素标签只可用于标量列表");
        reject("{}", body("{{/flag}}"), "章节标签未配对");
        reject("{}", body("{{?flag}}", "{{/rows}}"), "章节标签未配对");
        reject("{}", body("{{=title}}"), "普通标签仅可绑定标量");
        reject("{}", body("{{info}}"), "普通标签仅可绑定标量");
        reject("{}", body("{{rows}}"), "普通标签仅可绑定标量");
        reject("{}", body("{{+info}}"), "子模板必须位于正文顶层独立段落");
        var config = """
                {"conditions":{"info.hidden":{"not":"flag"}}}
                """;
        var layout = validate(config, body("{{?info.hidden}}", "{{title}}", "{{/info.hidden}}"));
        assertTrue(layout.blockWeights().get("info.hidden") > 0);
        assertTrue(layout.bodyWeight() > layout.blockWeights().get("info.hidden"));
    }

    private static Document table(String field, String merge) throws Exception {
        var doc = body("{{rows}}", field);
        var body = doc.getDocumentElement();
        var table = body.appendChild(doc.createElementNS(WORD, "tbl"));
        for (int i = 0; i < 2; i++) {
            var row = table.appendChild(doc.createElementNS(WORD, "tr"));
            var cell = row.appendChild(doc.createElementNS(WORD, "tc"));
            if (i == 1 && merge != null) cell.appendChild(doc.createElementNS(WORD, merge));
            cell.appendChild(body.getFirstChild());
            table.appendChild(doc.createTextNode("\n"));
        }
        return doc;
    }

    @Test
    void requiresIndependentGroupCellAndDeclaredFields() throws Exception {
        assertTrue(validate(GROUP, table("[id]", null)).blockWeights().get("rows") > 0);
        reject(GROUP, body("{{rows}}"), "缺少循环样板行");
        for (String merge : new String[]{"gridSpan", "vMerge"}) {
            reject(GROUP, table("[id]", merge), "分组合并列必须是独立单元格");
        }
        reject(GROUP.replace(":0", ":1"), table("[id]", null), "分组合并列必须是独立单元格");
        reject(GROUP, table("[unknown]", null), "样板行字段未在 Schema 声明");
        reject(GROUP, table("[.id]", null), "样板行字段未在 Schema 声明");
    }

    @ParameterizedTest
    @ValueSource(strings = {"prefix{{info}}", "{{info", "{{}}"})
    void invalidChartDescription(String description) throws Exception {
        var doc = body();
        var drawing = doc.createElementNS(WORD, "docPr");
        drawing.setAttribute("descr", description);
        doc.getDocumentElement().appendChild(drawing);
        reject("{}", doc, "非法图表标签");
    }

    @Test
    void pathsAreBoundedAndEachSegmentStartsWithLowercaseAscii() {
        assertTrue(TemplateLayout.validPath("a".repeat(256)));
        assertFalse(TemplateLayout.validPath("a".repeat(257)));
        assertTrue(TemplateLayout.validPath("aAZ09.z"));
        for (var path : new String[]{"", "a.", ".a", "a.Z", "a..b", "a_", "a[", "a:", "a/", "a{", "a@"}) {
            assertFalse(TemplateLayout.validPath(path), path);
        }
    }
}
