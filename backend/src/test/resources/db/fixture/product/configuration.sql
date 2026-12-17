-- 仅用于独立测试库。角色和对应账号使用相同的 ID，每个办理角色有一名主办。
INSERT INTO `role` (id, code, name) VALUES
    (101, 'PCL_OPERATOR', '商品验收运营'),
    (102, 'PCL_QA', '商品验收质控'),
    (103, 'PCL_FINANCE', '商品验收财务'),
    (104, 'PCL_OWNER', '商品验收负责人'),
    (105, 'PCL_CONFIG', '商品验收配置'),
    (106, 'PCL_VIEWER', '商品验收查看'),
    (107, 'PCL_DENIED', '商品验收无权限');

INSERT INTO `user` (id, username, nameCn, password, identityKey)
SELECT id, LOWER(code), name, '$2a$05$RRFsX9Sg/Nl00qnxZKAul.yNRv5vEjJYI25RV/JNaxlQmQA9FuYcq',
       CONCAT('00000000-0000-4000-8000-000000000', id)
FROM `role` WHERE id BETWEEN 101 AND 107;

INSERT INTO profile (userId, nickName)
SELECT id, name FROM `role` WHERE id BETWEEN 101 AND 107;

INSERT INTO user_roles_role (userId, roleId)
SELECT id, id FROM `role` WHERE id BETWEEN 101 AND 107;

INSERT INTO wf_role_handler (userId, roleId, kind, primaryRoleId)
SELECT id, id, 'PRIMARY', id FROM `role` WHERE id BETWEEN 101 AND 104;

INSERT INTO role_permissions_permission (roleId, permissionId)
SELECT r.id, p.id FROM `role` r CROSS JOIN permission p
WHERE (r.id IN (101, 102, 103, 104, 106) AND p.code IN ('ProductCenter', 'ProductCenterDetail'))
   OR (r.id = 101 AND p.code = 'ProductCenterCreate')
   OR (r.id = 105 AND p.code IN ('ProductLifecycleConfig', 'ProductCenterManage'));

INSERT INTO sys_field_definition (code, name, nameEn, dataType) VALUES
    ('pcl_name', '商品名称', 'Product name', 'TEXT'),
    ('pcl_category', '分类', 'Category', 'TEXT'),
    ('pcl_brand', '品牌', 'Brand', 'TEXT'),
    ('pcl_unit', '计量单位', 'Unit', 'TEXT'),
    ('pcl_package_type', '包装类型', 'Packaging', 'TEXT'),
    ('pcl_transport_conditions', '运输条件', 'Transport conditions', 'TEXT'),
    ('pcl_sku_code', '规格编码', 'SKU code', 'TEXT'),
    ('pcl_price_type', '价格类型', 'Price type', 'TEXT'),
    ('pcl_currency', '币种', 'Currency', 'TEXT'),
    ('pcl_next_price', '申请价格', 'Proposed price', 'DECIMAL'),
    ('pcl_reason', '申请原因', 'Reason', 'TEXT');

-- 由测试通过发布接口生成流程模板、字段快照以及模板绑定。
INSERT INTO wb_product_lifecycle_definition
    (id, code, revision, name, status, created_by, node_tree_json, operations_json)
VALUES (1, 'PRODUCT_LIFECYCLE', 1, '商品验收配置', 'DRAFT', 105,
'[
  {"key":"prepare","order":1,"title":"商品准备","steps":[]},
  {"key":"basic","parentKey":"prepare","order":1,"title":"基础资料","steps":[
    {"key":"basic_fill","title":"基础资料填报","roleCode":"PCL_OPERATOR",
     "visibleFields":["pcl_name","pcl_category","pcl_brand","pcl_unit"],
     "editableFields":["pcl_name","pcl_category","pcl_brand","pcl_unit"],"requiredFields":["pcl_name"]},
    {"key":"basic_review","title":"基础资料复核","roleCode":"PCL_QA",
     "visibleFields":["pcl_name","pcl_category","pcl_brand","pcl_unit"]}
  ]},
  {"key":"pack","parentKey":"prepare","order":2,"title":"包装资料","steps":[
    {"key":"pack_fill","title":"包装填报","roleCode":"PCL_OPERATOR",
     "visibleFields":["pcl_package_type","pcl_transport_conditions"],
     "editableFields":["pcl_package_type","pcl_transport_conditions"]},
    {"key":"pack_review","title":"包装质控","roleCode":"PCL_QA",
     "visibleFields":["pcl_package_type","pcl_transport_conditions"],"editableFields":["pcl_transport_conditions"]}
  ]},
  {"key":"pricing","order":2,"title":"商品定价","steps":[
    {"key":"pricing_fill","title":"定价填报","roleCode":"PCL_OPERATOR",
     "visibleFields":["pcl_sku_code","pcl_price_type","pcl_currency","pcl_next_price"],
     "editableFields":["pcl_sku_code","pcl_price_type","pcl_currency","pcl_next_price"]},
    {"key":"pricing_review","title":"定价审批","roleCode":"PCL_FINANCE",
     "visibleFields":["pcl_sku_code","pcl_price_type","pcl_currency","pcl_next_price"],"editableFields":["pcl_next_price"]}
  ]},
  {"key":"listing","order":3,"title":"商品上架","steps":[
    {"key":"listing_fill","title":"上架申请","roleCode":"PCL_OPERATOR","visibleFields":["pcl_name","pcl_transport_conditions","pcl_next_price"]},
    {"key":"listing_review","title":"上架审批","roleCode":"PCL_OWNER","visibleFields":["pcl_name","pcl_transport_conditions","pcl_next_price"]}
  ]}
]',
'[
  {"key":"reprice","order":1,"title":"修改定价","kind":"REPRICE","enabled":true,"steps":[
    {"key":"reprice_fill","title":"调价申请","roleCode":"PCL_OPERATOR",
     "visibleFields":["pcl_sku_code","pcl_price_type","pcl_currency","pcl_next_price","pcl_reason"],
     "editableFields":["pcl_next_price","pcl_reason"],"requiredFields":["pcl_next_price","pcl_reason"]},
    {"key":"reprice_review","title":"财务审批","roleCode":"PCL_FINANCE",
     "visibleFields":["pcl_sku_code","pcl_price_type","pcl_currency","pcl_next_price","pcl_reason"],"editableFields":["pcl_next_price"]},
    {"key":"reprice_final","title":"调价终审","roleCode":"PCL_OWNER","visibleFields":["pcl_next_price","pcl_reason"]}
  ]},
  {"key":"delist","order":2,"title":"商品下架","kind":"DELIST","enabled":true,"steps":[
    {"key":"delist_fill","title":"下架申请","roleCode":"PCL_OPERATOR",
     "visibleFields":["pcl_reason"],"editableFields":["pcl_reason"],"requiredFields":["pcl_reason"]},
    {"key":"delist_review","title":"下架审批","roleCode":"PCL_OWNER","visibleFields":["pcl_reason"]}
  ]}
]');
