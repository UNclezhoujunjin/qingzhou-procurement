# 轻舟｜采购与库存协同系统

轻舟是一个个人全栈项目，覆盖采购申请、审批、下单、收货入库和库存预警。前端使用 Vue 3 和 TypeScript，后端使用 Spring Boot、Spring Security、JDBC 和 Flyway，线上业务应用使用 PostgreSQL。

## 业务设计

- 采购申请和库存补货分别记录业务类型。申请、待办和订单都可以追踪业务来源。
- 员工查看自己的申请，主管查看职责范围内的申请，采购和仓库角色分别处理下单和收货。服务端校验角色和数据范围，并拦截申请人自行审批。
- 收货支持分批处理，系统记录库存变化和操作日志。

## 智能体实现节选

自然语言模式由模型生成查询计划。以下是计划解析的简化节选，省略了 JSON 格式检查等外围代码。后端最多接收三个不同的允许操作。执行查询时，服务端沿用当前登录用户的数据范围。补货建议可以带入申请表单，由用户核对后提交。

```java
var actions = new LinkedHashSet<Action>();
for (var node : nodes) {
    String tool = node.path("tool").asText();
    var queryNode = node.path("query");
    if (!queryNode.isMissingNode() && !queryNode.isTextual()) continue;
    String query = queryNode.asText().strip();
    if (Set.of("inspect", "shortages", "tasks", "guide", "plan").contains(tool)
            && query.length() <= 80) {
        actions.add(new Action(tool, query));
    }
    if (actions.size() == 3) break;
}
```

模型不可用时，低库存、待办和使用指南的快捷查询仍由后端直接处理。

预算补货计划在服务端按当前库存、可见在途订单、商品单价和用户预算计算，支持多商品申请草稿。审批负责人和提交动作由用户确认，提交时按最新价格校验预算。

## 验证与部署

- 业务应用部署在阿里云 Ubuntu 服务器上，Nginx 提供 HTTPS，systemd 管理 Java 服务。数据库配置了每日备份，并用临时数据库验证过恢复。
- 2026-11-29 使用 DeepSeek Flash 和合成数据进行两轮 32 条评测。首轮 31/32，发现简短同名商品查询返回空计划；改进提示词和精确名称降级后复测 32/32，平均 874.3 ms、P95 1418 ms。
- 另有 8 类模拟故障及权限、预算和空计划回归验证。管理员可查看智能体最近 500 次请求的成功率、降级比例和响应延迟。上述评测是固定场景的本地数据，线上长期指标尚未采集。
