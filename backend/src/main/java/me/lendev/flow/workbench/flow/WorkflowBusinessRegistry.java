package me.lendev.flow.workbench.flow;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 新版流程适配器按业务模块编码路由。
 */
@Component
@Slf4j
class WorkflowBusinessRegistry {

    private final Map<String, WorkflowBusinessSource> modules;
    private final Set<String> businessOnlyTemplates;
    private final Set<String> managedBusinessTemplates;

    /**
     * 启动时登记全部适配器，编码无效、保留或重复时直接终止启动。
     */
    WorkflowBusinessRegistry(List<WorkflowBusinessSource> sources) {
        var registry = new HashMap<String, WorkflowBusinessSource>();
        for (var source : sources) {
            String code = source.module();
            if (code == null || !code.matches("[a-z][a-z0-9._-]{0,63}") || code.equals("workflow")
                    || registry.putIfAbsent(code, source) != null) {
                throw new IllegalArgumentException("流程业务模块编码无效或重复：" + code);
            }
        }
        modules = Map.copyOf(registry);
        businessOnlyTemplates = sources.stream().flatMap(source -> source.businessOnlyTemplates().stream())
                .collect(Collectors.toUnmodifiableSet());
        managedBusinessTemplates = sources.stream().flatMap(source -> source.managedBusinessTemplates().stream())
                .collect(Collectors.toUnmodifiableSet());
        log.info("流程业务适配器登记完成，模块数={}，模块={}", modules.size(), modules.keySet());
    }

    Set<String> businessOnlyTemplates() {
        return businessOnlyTemplates;
    }

    boolean managesVersions(String code) {
        return managedBusinessTemplates.contains(code);
    }

    List<String> editableFields(WorkflowRun flow, WorkflowDefinitionModels.Node node) {
        var template = flow.editable(node);
        var source = flow.source();
        if (source == null || template.isEmpty()) {
            return template;
        }
        var allowed = require(source.module()).editableFields(source, template);
        return template.stream().filter(allowed::contains).toList();
    }

    List<String> rejectTargets(WorkflowRun flow, String nodeKey) {
        var candidates = flow.rejectTargets();
        var source = flow.source();
        if (source == null || candidates.isEmpty()) {
            return candidates;
        }
        var limited = require(source.module()).rejectTargets(source, nodeKey, candidates);
        return candidates.stream().filter(limited::contains).toList();
    }

    boolean mayRecall(WorkflowRun flow, String fromNodeKey, String toNodeKey) {
        var source = flow.source();
        return source == null || require(source.module()).mayRecall(source, fromNodeKey, toNodeKey);
    }

    boolean mayReadInstance(WorkflowRun flow, int actor) {
        var source = flow.source();
        if (source == null) {
            return true;
        }
        var module = require(source.module());
        return !module.restrictInstanceRead() || module.mayRead(source, actor);
    }

    Map<String, JsonNode> visibleValues(WorkflowRun flow, int actor, String nodeKey, Map<String, JsonNode> values) {
        var source = flow.source();
        if (source == null || values.isEmpty()) {
            return values;
        }
        var allowed = require(source.module()).visibleFields(source, actor, nodeKey, Set.copyOf(values.keySet()));
        var result = new LinkedHashMap<>(values);
        result.keySet().retainAll(allowed);
        return result;
    }

    /**
     * 按模块编码取得适配器。
     *
     * @throws BadRequestException 模块未登记
     */
    WorkflowBusinessSource require(String module) {
        var source = modules.get(module);
        if (source == null) {
            throw BadRequestException.localized("error.todo.source");
        }
        return source;
    }
}
