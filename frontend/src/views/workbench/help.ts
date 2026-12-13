const schedule = [
  '计划日期决定日历上的跨度，截止日期用于到期提醒。只有截止日期时，待办显示在截止日。',
  '单次待办在新建时设置排期。重复任务请在周期管理中选择首期和间隔，预览排期后保存。',
  '交易日排期需要先预览。修改市场或偏移后，请重新核对预览日期。',
]
const flow = [
  '从流程目录确认发起后，打开当前待办，填完必填项并单独提交。',
  '并行办理时先核对当前节点和身份。切换节点前保存需要的内容，上传附件后仍需提交。',
  '待分派时核对办理角色的主办配置。没有重新分派权限时请联系管理员。',
]
const product = [
  '点击商品名进入工作区。查看信息只打开只读资料，选择节点可查看当前步骤和办理角色。',
  '调价前核对销售规格、币种和现价。切换规格会清除本次申请输入。',
  '审批后若仍待生效，请刷新生效状态核对实际售价。下架不可恢复，仍可查看历史资料。',
]
export const workbenchHelp = {
  WorkbenchTodo: schedule,
  WorkbenchTodoCalendar: schedule,
  WorkflowMine: flow,
  WorkflowCatalog: flow,
  WorkflowTask: flow,
  ProductCenter: product,
  ProductCenterDetail: product,
}
