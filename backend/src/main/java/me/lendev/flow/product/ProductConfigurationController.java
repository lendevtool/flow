package me.lendev.flow.product;

import static me.lendev.flow.product.ProductModels.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;

import java.util.List;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.common.response.R;
import me.lendev.flow.pms.service.RoleService;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.web.bind.annotation.*;

/**
 * 两级商品业务节点配置、字段目录和发布。
 *
 * <p>所有接口要求登录并具备 {@link ProductAccess#MANAGE} 权限：未登录返回 401，
 * 权限不足返回业务码 11003。响应统一包装为 {@link R}，参数校验失败返回业务码 400。
 */
@RestController
@RequestMapping("/workbench/product-lifecycle-definitions")
@RequiredArgsConstructor
class ProductConfigurationController {

    private final ProductConfigurations configurations;
    private final ProductData data;
    private final RoleService roles;

    /**
     * 分页查询配置修订。
     *
     * @param pageNo   页码，从 1 开始，默认 1
     * @param pageSize 每页条数，1-100，默认 20
     * @return 配置详情分页数据，按配置编码升序、修订号倒序，总数为全部配置修订数
     */
    @GetMapping
    R<Page<Config>> list(@RequestParam(defaultValue = "1") @Min(1) int pageNo,
                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(configurations.page(pageNo, pageSize));
    }

    /**
     * 读取配置修订详情。
     *
     * @param id 配置修订 ID（路径参数）
     * @return 配置详情，含首发节点和运维节点
     * @throws TodoNotFoundException 配置修订不存在，返回 404
     */
    @GetMapping("/{id}")
    R<Config> detail(@PathVariable @Positive long id) {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(configurations.detail(id));
    }

    /**
     * 创建配置草稿。
     *
     * @param request 配置内容（请求体），含配置编码、名称、首发节点和运维节点
     * @return 新建的配置草稿，修订号在同一编码下递增
     * @throws TodoConflictException 同编码同修订号已存在，返回 409
     */
    @PostMapping
    R<Config> create(@Valid @RequestBody ConfigWrite request) {
        return R.ok(configurations.create(request, ProductAccess.permit(ProductAccess.MANAGE)));
    }

    /**
     * 覆盖保存配置草稿。
     *
     * @param id      配置修订 ID（路径参数）
     * @param request 完整的新配置内容（请求体），编码须与创建时一致，并携带期望的数据版本
     * @return 保存后的配置草稿
     * @throws TodoNotFoundException                               配置修订不存在，返回 404
     * @throws TodoConflictException                               状态不是草稿或数据版本不符，返回 409
     * @throws me.lendev.flow.common.exception.BadRequestException 配置编码被修改，返回 400
     */
    @PatchMapping("/{id}")
    R<Config> update(@PathVariable @Positive long id, @Valid @RequestBody ConfigWrite request) {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(configurations.update(id, request));
    }

    /**
     * 发布配置草稿，并为首发和启用的运维节点写入流程模板。
     *
     * @param id      配置修订 ID（路径参数）
     * @param version 期望的数据版本（请求体）
     * @return 发布后的配置，运维节点附带流程模板 ID 和修订号
     * @throws TodoNotFoundException                               配置修订不存在，返回 404
     * @throws TodoConflictException                               状态不是草稿或数据版本不符，返回 409
     * @throws me.lendev.flow.common.exception.BadRequestException 配置未通过发布校验，返回 400
     */
    @PostMapping("/{id}/publish")
    R<Config> publish(@PathVariable @Positive long id, @Valid @RequestBody Version version) {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(configurations.publish(id, version.version()));
    }

    /**
     * 停用已发布的配置修订。
     *
     * @param id      配置修订 ID（路径参数）
     * @param version 期望的数据版本（请求体）
     * @return 停用后的配置；已绑定该修订的商品仍按原配置办理
     * @throws TodoNotFoundException 配置修订不存在，返回 404
     * @throws TodoConflictException 状态不是已发布或数据版本不符，返回 409
     */
    @PostMapping("/{id}/retire")
    R<Config> retire(@PathVariable @Positive long id, @Valid @RequestBody Version version) {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(configurations.retire(id, version.version()));
    }

    /**
     * 读取可编排的字段目录。
     *
     * @return 启用中的字段列表，不含取值和权限
     */
    @GetMapping("/fields")
    R<List<Field>> fields() {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(data.available());
    }

    /**
     * 读取可用于流程步骤的角色选项。
     *
     * @return 启用中的角色编码和名称列表
     */
    @GetMapping("/roles")
    R<List<Option>> roles() {
        ProductAccess.permit(ProductAccess.MANAGE);
        return R.ok(roles.list().stream().filter(item -> Boolean.TRUE.equals(item.getEnable()))
                .map(item -> new Option(item.getCode(), item.getName())).toList());
    }
}
