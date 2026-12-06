package me.lendev.flow.workbench.flow;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.workbench.flow.WorkflowBusinessService.INVALID_REQUEST;

import jakarta.validation.Validator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.field.FieldModels.Option;
import me.lendev.flow.workbench.flow.FlowModels.DefinitionStatus;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.FieldSchema;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TemplateStep;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TemplateVersion;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.FieldBinding;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Mode;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Node;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.View;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Write;
import org.springframework.stereotype.Component;

/**
 * 发布业务模块的专用串行模板，并读取已发布版本冻结的表单配置。
 */
@Component
@RequiredArgsConstructor
class WorkflowBusinessTemplates {

    private final WorkflowBusinessRegistry modules;
    private final WorkflowDefinitionRepository definitions;
    private final WorkflowDefinitionService templates;
    private final Validator validator;

    TemplateVersion publish(String code, String name, List<String> fieldCodes, List<TemplateStep> steps) {
        if (code == null || !modules.managesVersions(code) || steps == null || steps.isEmpty()) {
            throw localized(INVALID_REQUEST);
        }
        var nodes = new ArrayList<Node>(steps.size());
        for (var step : steps) {
            nodes.add(new Node(step.key(), null, nodes.size() + 1, step.title(), step.roleCode(), null, Mode.PRIMARY,
                    step.editableFields(), step.requiredFields(), null, null, null));
        }
        var request = new Write(code, name, null, fieldCodes, nodes, null);
        if (!validator.validate(request).isEmpty()) throw localized(INVALID_REQUEST);

        var draft = templates.createForBusiness(request).after();
        var published = templates.publishForBusiness(draft.id(), draft.version()).after();
        return new TemplateVersion(published.id(), published.code(), published.revision());
    }

    TemplateVersion publishedVersion(long id, String code) {
        var template = publishedDefinition(id, code);
        return new TemplateVersion(template.id(), template.code(), template.revision());
    }

    List<FieldSchema> publishedSchemas(long id, String code) {
        return schemas(publishedDefinition(id, code));
    }

    Optional<Map<String, List<String>>> publishedOptions(String code) {
        return definitions.published(code, null, false)
                .map(view -> view.fields().stream().collect(Collectors.toUnmodifiableMap(
                        FieldBinding::code, field -> field.options().stream().map(Option::code).toList())));
    }

    static List<FieldSchema> schemas(View definition) {
        return definition.fields().stream().map(field -> new FieldSchema(field.code(), field.config(), field.options())).toList();
    }

    private View publishedDefinition(long id, String code) {
        return definitions.find(id, false).filter(template -> template.code().equals(code)
                        && template.status() == DefinitionStatus.PUBLISHED && modules.businessOnlyTemplates().contains(code))
                .orElseThrow(() -> localized("error.flow.definition.unpublished"));
    }
}
