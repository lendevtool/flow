package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Start;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import org.springframework.stereotype.Component;

/**
 * 负责商品首次创建、请求重放及首发流程启动。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductCommandService {
    private final ProductRepository repository;
    private final ProductConfigurations configurations;
    private final ProductData data;
    private final WorkflowBusinessService workflows;
    private final ProductTime time;

    /**
     * 创建商品并发起首发流程。
     *
     * <p>同一创建人重复提交相同请求键时返回首次创建的商品，请求内容与首次不一致时按冲突处理。
     *
     * @param request 创建请求
     * @param actor   创建人用户 ID
     * @return 商品摘要；命中幂等记录时进度为空
     * @throws TodoConflictException 没有已发布的配置，或请求键相同但内容不同
     * @throws BadRequestException   商品字段不合法，或绑定的首发流程模板不可发起
     */
    Summary create(Create request, int actor) {
        var name = required(request.name(), 200, "商品名称");
        var category = clean(request.category());
        var brand = clean(request.brand());
        var unit = clean(request.unit());
        var values = data.values(name, category, brand, unit);
        var fingerprint = data.hash(values);
        var found = repository.createRequest(actor, request.requestKey(), false);
        if (found != null) return existing(found, fingerprint);
        var config = configurations.startDefinition(true);
        // 配置行串行化同版本新建；锁定读可见前次已提交的幂等请求。
        found = repository.createRequest(actor, request.requestKey(), true);
        if (found != null) return existing(found, fingerprint);
        var launch = repository.definition(id(config.id()), false);
        var template = workflows.publishedBusinessTemplate(launch.getLaunchDefinitionId(), LAUNCH_TEMPLATE);
        var row = new ProductRow();
        row.setCode("P-" + UUID.randomUUID().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT));
        row.setName(name);
        row.setCategoryCode(category);
        row.setBrand(brand);
        row.setUnit(unit);
        row.setStatus(PENDING_LIST);
        row.setLifecycleDefinitionId(launch.getId());
        row.setLaunchDraftJson("{}");
        row.setProfileJson("{}");
        row.setCreateRequestKey(request.requestKey());
        row.setCreateRequestHash(fingerprint);
        row.setCreatedBy(actor);
        row.setVersion(0L);
        row.setCreatedAt(time.current());
        row.setUpdatedAt(row.getCreatedAt());
        try {
            repository.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            found = repository.createRequest(actor, request.requestKey(), true);
            if (found == null) throw e;
            return existing(found, fingerprint);
        }
        var flow = workflows.startFromBusiness(launchSource(row.getId(), actor),
                new Start("product-create:" + row.getId(), LAUNCH_TEMPLATE, template.revision(), row.getName(),
                        retain(values, codes(launchSteps(config))), Map.of()));
        row.setLaunchFlowInstanceId(flow.flowInstanceId());
        repository.update(row);
        log.info("商品已创建并发起首发流程，requestId={} productId={} code={} definitionId={} flowInstanceId={} actor={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), launch.getId(), flow.flowInstanceId(), actor);
        return summary(row, launchSteps(config).getFirst().title());
    }

    /**
     * 处理命中幂等记录的创建请求。
     *
     * @param row         已存在的商品行
     * @param fingerprint 本次请求内容的摘要
     * @return 商品摘要，进度为空
     * @throws TodoConflictException 请求键相同但内容与首次不一致
     */
    private static Summary existing(ProductRow row, String fingerprint) {
        if (!row.getCreateRequestHash().equals(fingerprint)) {
            log.info("商品创建幂等请求内容不一致，requestId={} productId={} requestKey={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getCreateRequestKey());
            throw conflict("error.todo.request-key");
        }
        log.info("商品创建请求命中幂等记录，requestId={} productId={} requestKey={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCreateRequestKey());
        return summary(row, null);
    }
}
