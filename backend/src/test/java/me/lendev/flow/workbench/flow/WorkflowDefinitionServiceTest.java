package me.lendev.flow.workbench.flow;

import static me.lendev.flow.workbench.flow.WorkflowDefinitionModels.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 从模板管理入口验证草稿约束，通过回读检查发布和编辑失败后的版本。
 */
class WorkflowDefinitionServiceTest extends ApiTestBase {
    private static final String PATH = "/workflow/definitions";
    private static final String CODE = "BRANCH_REVIEW";
    private static final String ROLE = "ROLE_QA";
    private static final List<String> FIELDS = List.of("amount");
    private static final List<String> NONE = List.of();
    private String admin;

    @BeforeEach
    void authenticate() throws Exception {
        admin = loginAsAdmin();
    }

    private static Node leaf(String key, String parent, int order) {
        return new Node(key, parent, order, key, ROLE, NONE, Mode.BROADCAST, NONE, NONE, null, null, null);
    }

    private static Node review(String role, List<String> roles, Mode mode, List<String> editable,
                               List<String> required, Integer due) {
        return new Node("review", null, 1, "审核", role, roles, mode, editable, required, due, null, null);
    }

    private static Write draft(List<String> fields, Node... nodes) {
        return new Write(CODE, "审批", null, fields, List.of(nodes), null);
    }

    private void rejectDraft(Write request) throws Exception {
        body(postJson(PATH, admin, request), 400);
        var page = data(getJson(PATH, admin, "keyword", CODE));
        assertEquals(0, page.path("total").asInt());
    }

    @Test
    void duplicateKeysMissingParentsAndThirdLevelNodesAreRejected() throws Exception {
        var root = review(null, NONE, null, NONE, NONE, null);
        var child = leaf("child", "review", 1);
        rejectDraft(draft(NONE, root, root));
        rejectDraft(draft(NONE, child));
        rejectDraft(draft(NONE, root, leaf("child", "missing", 1)));
        var nested = new Node("nested", "review", 1, "汇总", null, NONE, null, NONE, NONE, null, null, null);
        rejectDraft(draft(NONE, root, nested, leaf("third", "nested", 1)));
    }

    @Test
    void siblingPositionsMustBeUniqueAndContiguous() throws Exception {
        var first = leaf("first", null, 1);
        // 序号下限由请求参数校验拦截，其余顺序冲突由服务校验。
        code(postJson(PATH, admin, draft(NONE, leaf("second", null, 0))), 400);
        rejectDraft(draft(NONE, leaf("second", null, 2)));
        rejectDraft(draft(NONE, first, leaf("second", null, 1)));
        var valid = data(postJson(PATH, admin, draft(NONE, first, leaf("second", null, 2))));
        assertEquals(2, valid.path("nodes").size());
    }

    @Test
    void summaryNodeDoesNotAcceptAnyHandlingProperty() throws Exception {
        var child = leaf("child", "review", 1);
        for (var root : List.of(review(ROLE, NONE, null, NONE, NONE, null),
                review(null, List.of(ROLE), null, NONE, NONE, null),
                review(null, NONE, Mode.ALL, NONE, NONE, null),
                review(null, NONE, null, FIELDS, NONE, null),
                review(null, NONE, null, NONE, FIELDS, null),
                review(null, NONE, null, NONE, NONE, 1))) {
            rejectDraft(draft(FIELDS, root, child));
        }
    }

    @Test
    void fieldBindingsAndNodeFieldListsMustBeUniqueAndKnown() throws Exception {
        var duplicate = List.of("amount", "amount");
        rejectDraft(draft(duplicate, leaf("review", null, 1)));
        rejectDraft(draft(FIELDS, review(ROLE, NONE, Mode.BROADCAST, duplicate, NONE, null)));
        rejectDraft(draft(FIELDS, review(ROLE, NONE, Mode.BROADCAST, FIELDS, duplicate, null)));
        rejectDraft(draft(NONE, review(ROLE, NONE, Mode.BROADCAST, FIELDS, NONE, null)));
    }

    @Test
    void singleAndMultiRoleSettingsCannotBeCombined() throws Exception {
        rejectDraft(draft(NONE, review(ROLE, List.of(ROLE), Mode.BROADCAST, NONE, NONE, null)));
        rejectDraft(draft(NONE, review(ROLE, List.of("A", "B"), Mode.MULTI_ALL, NONE, NONE, null)));
        rejectDraft(draft(NONE, review(null, List.of(ROLE), Mode.MULTI_ALL, NONE, NONE, null)));
        rejectDraft(draft(NONE, review(null, List.of(ROLE, ROLE), Mode.MULTI_ALL, NONE, NONE, null)));
    }

    @ParameterizedTest
    @CsvSource({"ROLE_QA,,false", ",BROADCAST,false", "MISSING_ROLE,BROADCAST,false", "ROLE_QA,BROADCAST,true"})
    void incompleteRolesOrUnavailableFieldsPreventPublication(String role, Mode mode, boolean missingField) throws Exception {
        var node = review(role, NONE, mode, NONE, NONE, null);
        var request = draft(missingField ? List.of("missing_branch_field") : NONE, node);
        var saved = data(postJson(PATH, admin, request));
        String path = PATH + "/" + saved.path("id").asLong();
        long version = saved.path("version").asLong();
        body(postJson(path + "/publish", admin, map("version", version)), 400);
        var unchanged = data(getJson(path, admin));
        assertEquals("DRAFT", unchanged.path("status").asString());
        assertEquals(version, unchanged.path("version").asLong());
    }

    @Test
    void draftIsUniqueCannotBeCopiedOrRecodedAndPublicationFreezesIt() throws Exception {
        var request = draft(NONE, leaf("review", null, 1));
        var saved = data(postJson(PATH, admin, request));
        long id = saved.path("id").asLong();
        long version = saved.path("version").asLong();
        String path = PATH + "/" + id;
        body(postJson(PATH, admin, request), 409);
        var copy = new Write("OTHER", "复制", null, NONE, request.nodes(), id);
        body(postJson(PATH, admin, copy), 400);
        var edit = new Write("OTHER", "改名", version, NONE, request.nodes(), null);
        body(patchJson(path, admin, edit), 400);
        assertEquals(CODE, data(getJson(path, admin)).path("code").asString());

        var published = data(postJson(path + "/publish", admin, map("version", version)));
        var frozen = new Write(CODE, "改名", published.path("version").asLong(), NONE, request.nodes(), null);
        body(patchJson(path, admin, frozen), 409);
        assertEquals("审批", data(getJson(path, admin)).path("name").asString());
        var revision = data(postJson(PATH, admin, request));
        assertEquals(2, revision.path("revision").asInt());
    }

    @Test
    void businessServiceAlsoRejectsZeroOrderWithoutHttpValidation(@Autowired WorkflowDefinitionService service) {
        var request = new Write("PRODUCT_LAUNCH", "商品首发", null, NONE,
                List.of(leaf("review", null, 0)), null);
        var failure = assertThrows(BadRequestException.class, () -> service.createForBusiness(request));
        assertEquals("error.workflow.node.order", failure.getMessage());
    }

    @Test
    void businessEntryCannotTakeOverStandaloneCode(@Autowired WorkflowDefinitionService service) {
        var request = draft(NONE, leaf("review", null, 1));
        var failure = assertThrows(BadRequestException.class, () -> service.createForBusiness(request));
        assertEquals("error.workflow.template.business-managed", failure.getMessage());
    }

    @Test
    void defaultEditableFieldsAreLimitedToFirstTopLevelSingleRoleNode() {
        var first = review(ROLE, NONE, Mode.BROADCAST, null, NONE, null);
        var second = new Node("other", null, 2, "复核", ROLE, NONE, Mode.BROADCAST, null, NONE, null, null, null);
        var multi = review(null, List.of("A", "B"), Mode.MULTI_ALL, null, NONE, null);
        assertEquals(FIELDS, WorkflowDefinitionService.editable(first, FIELDS, false));
        assertEquals(NONE, WorkflowDefinitionService.editable(second, FIELDS, false));
        assertEquals(NONE, WorkflowDefinitionService.editable(multi, FIELDS, false));
    }
}
