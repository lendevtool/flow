package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductModels.*;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TemplateStep;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import org.springframework.stereotype.Component;

/**
 * 在配置发布事务中先发布工作流模板，随后保存绑定并写入配置审计。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductDefinitionPublisher {
    private final ProductRepository repository;
    private final WorkflowBusinessService workflows;
    private final ProductConfigurationAudit audit;
    private final ProductDefinitionQueries queries;
    private final ProductTime time;

    /**
     * 发布与各模板写入同事务。
     *
     * <p>校验通过后为首发和每个启用的运维节点发布流程模板，并把模板 ID 与修订号写回配置；
     * 任一步骤失败时模板与配置一并回滚。
     *
     * @param id      配置修订 ID
     * @param version 期望的数据版本
     * @return 发布后的配置
     * @throws TodoNotFoundException 配置修订不存在
     * @throws TodoConflictException 状态不是草稿或数据版本不符
     * @throws BadRequestException   配置未通过发布校验
     */
    Config publish(long id, long version) {
        var row = require(repository.definition(id, true));
        expect(row, version, DRAFT);
        var config = queries.resolve(row);
        try {
            ProductDefinitionValidator.validate(config);
        } catch (BadRequestException e) {
            log.info("商品业务节点配置发布校验未通过，requestId={} definitionId={} code={} revision={} reason={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), e.getMessage());
            throw e;
        }
        var launch = workflows.publishBusinessTemplate(LAUNCH_TEMPLATE, config.name(), codes(launchSteps(config)),
                templateSteps(launchSteps(config)));
        List<Operation> bound = new ArrayList<>();
        for (var op : config.operations()) {
            if (!op.enabled()) {
                bound.add(op);
                continue;
            }
            var template = workflows.publishBusinessTemplate(templateCode(op.kind()), op.title(), codes(op.steps()),
                    templateSteps(op.steps()));
            bound.add(op.withTemplate(template.id(), template.revision()));
        }
        row.setLaunchDefinitionId(launch.id());
        row.setStatus(PUBLISHED);
        row.setPublishedAt(time.current());
        queries.snapshot(row, config.nodes(), bound);
        touch(row, time.current());
        repository.update(row);
        log.info("商品业务节点配置已发布，requestId={} definitionId={} code={} revision={} launchTemplateId={} enabledOperations={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), launch.id(),
                bound.stream().filter(Operation::enabled).count());
        // 两层审计的顺序须分开，流程模板审计在配置审计开始前已经完成。
        return audit.published(config, queries.resolve(row));
    }

    /**
     * 将步骤配置转换为流程模板步骤。
     *
     * @param steps 步骤列表
     * @return 模板步骤列表
     */
    private static List<TemplateStep> templateSteps(List<Step> steps) {
        return steps.stream().map(step -> new TemplateStep(step.key(), step.title(), step.roleCode(),
                step.editableFields(), step.requiredFields())).toList();
    }
}
