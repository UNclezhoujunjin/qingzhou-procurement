# 轻舟 · 企业采购与库存协同平台

一个可以在本地直接运行的全栈项目：Vue 3 + TypeScript + Spring Boot + Spring Security + JDBC + Flyway。围绕真实业务实现申请、审批、下单、入库、领用及审计。

这是已部署到阿里云的单组织采购协同应用。默认本地使用 H2，线上使用 PostgreSQL，并通过 GitHub Actions 验证前后端、PostgreSQL 和 Docker 构建。

## 在线产品体验

**[立即体验轻舟工作台（无需登录）](https://www.wszjj.me/#demo)** · [技术与评测说明](docs/qingzhou-portfolio.md) · [CI 与发布记录](https://github.com/UNclezhoujunjin/qingzhou-procurement/actions/runs/46263690359)

游客可操作工作台、采购审批、库存预警和 AI 示例。演示使用浏览器内独立模拟数据，刷新恢复初始状态；无需注册或访问真实业务数据库。游客 AI 是本地交互示例，正式工作空间可调用已配置的模型 API。

v23 已合并 main（`56442c9`）并部署至阿里云。发布前端、后端、PostgreSQL、Docker 构建和发布包任务全部通过；部署脚本完成数据库备份、包校验和健康检查，线上 HTTPS 与新版静态资源核对通过。

### 产品截图

以下截图由 [线上浏览器验收任务](https://github.com/UNclezhoujunjin/qingzhou-procurement/actions/runs/46270582939) 实际访问已部署的 v23 游客入口生成，全部为模拟数据。

![采购协同工作台](docs/screenshots/guest-dashboard.png)

| 采购审批与入库 | 库存预警 |
| --- | --- |
| ![采购审批流程](docs/screenshots/guest-workflow.png) | ![库存预警](docs/screenshots/guest-inventory.png) |

| AI 智能体示例（本地模拟） | 移动端工作台 |
| --- | --- |
| ![AI 补货示例](docs/screenshots/guest-agent.png) | <img src="docs/screenshots/guest-mobile.png" width="240" alt="移动端工作台" /> |

桌面端浏览器验收完整通过申请、审批、采购下单、确认入库及库存更新；移动端以 390px 宽度验证四个页面和 AI 示例，没有页面级横向溢出。游客流程未发起业务 API 请求。

## 系统架构

```mermaid
flowchart LR
    U[用户 / 游客] --> N[Nginx HTTPS]
    N --> V[Vue 3 页面]
    V --> G[游客模拟工作台]
    V --> A[Spring Boot API]
    A --> S[认证与角色权限]
    S --> P[采购 / 审批 / 库存服务]
    P --> D[(PostgreSQL)]
    S --> AG[库存智能体]
    AG --> L[模型 API / 工具选择]
    AG --> T[受控查询与预算计算]
    T --> D
    AG --> M[运行监控与降级]
    T --> C[人工确认采购申请]
    C --> P
    CI[GitHub Actions] --> B[校验与发布 JAR]
    B --> N
```

生产部署由 Ubuntu、Nginx、systemd 和 PostgreSQL 组成。模型只提供受限查询计划，服务端按账号权限执行查询和预算计算，用户核对后提交申请。GitHub Actions 构建的发布包包含校验文件；服务器先备份、更新，再进行健康检查。

## 最新 AI 评测 · v23

使用真实 DeepSeek Flash API、固定合成数据和 32 条业务评测问题复测，另有 8 类模拟模型故障及权限、预算和回归测试。

| 指标 | v22 | v23 |
| --- | ---: | ---: |
| 用例通过 | 31/32 | 32/32 |
| 工具选择正确率 | 96.875% | 100% |
| 业务结果准确率 | 96.875% | 100% |
| 模型有效响应率 | 100% | 100% |
| 平均耗时 | 831.9 ms | 874.3 ms |
| P95 耗时 | 1553 ms | 1418 ms |
| 降级比例 | 0% | 0% |

首次评测发现简短同名商品查询返回空计划。v23 增加商品查询提示词、精确名称/SKU 降级查询及回归测试，复测全部通过。结果为本地固定场景测试，不能代表生产长期准确率或服务可用性。

## 快速开始（Windows）

需要 Java 17+、Maven 3.6.3+、Node.js 22（或满足 Vite 6 要求的版本）以及 npm。

在项目根目录运行：

```powershell
.\start.ps1
```

脚本会安装前端依赖、执行前端构建与后端集成测试，然后在后台启动稳定模式：Java 同时提供构建后的页面和 API，并由守护进程在异常退出后重启。日志在 `.cache/`，不会弹出额外窗口。

- 页面：http://127.0.0.1:5173
- 健康检查：http://127.0.0.1:5173/actuator/health
- 再次启动已有构建：`.\start.ps1 -SkipBuild`
- 停止脚本启动的服务：`.\stop.ps1`
- 安装当前用户登录后自动启动：`.\install-autostart.ps1`；取消：`.\uninstall-autostart.ps1`。
- 代码开发模式：`.\start.ps1 -Dev`，分别运行前端 5173 和后端 8080。
- 如果本站已运行，会提示已有站点；其他程序占用端口时会报错，不会结束其他程序。

项目使用自己的 `backend/settings.xml` 和 `.cache/m2`，不修改全局 Maven 配置。

开发分支、GitHub Actions 自动验证、main 发布包、SSH 自动部署和服务器健康检查见 [开发与发布流程](docs/development-release.md)。首次配置专用部署账号及 GitHub Secrets 后即可启用全自动部署。

也可以在开发时，在两个终端中分别运行：

```powershell
# 终端 1，从项目根目录执行
cd backend
mvn -B -s settings.xml -gs settings.xml "-Dmaven.repo.local=../.cache/m2" package
java '-Dfile.encoding=UTF-8' -jar target/procurement-0.1.0.jar
```

```powershell
# 终端 2，从项目根目录执行
cd frontend
npm.cmd ci --registry=https://registry.npmjs.org
npm.cmd run dev
```

## 演示账号

公开产品体验可通过站点首页的「立即体验产品」按钮或 URL 片段 `/#demo` 直接打开。体验包含工作台、采购审批、库存预警和 AI 示例，全部使用浏览器内模拟数据。AI 示例为本地规则演示，无需 API Key；采购完成后模拟库存和看板同步更新，刷新或重置恢复初始数据。

仅默认 `local` 开发配置自动初始化演示数据。本机演示登录入口显示在本地登录页；云端关闭演示模式，管理员密码仅通过部署平台的私密环境变量配置。

| 账号 | 角色 | 可操作内容 |
| --- | --- | --- |
| admin | 系统管理员 | 跨部门查看和处理业务、成员管理、审计 |
| employee | 产品研发部员工 | 提交申请，查看自己的申请 |
| manager | 产品研发部主管 | 提交申请，查看与审批本部门申请 |
| buyer | 采购专员 | 生成订单、创建商品和供应商 |
| warehouse | 仓库管理员 | 确认入库、登记领用、查看库存流水 |
| employee2 | 市场运营部员工 | 验证不同部门之间的数据隔离 |

任何角色都不能审批自己创建的采购申请。

## 一次完整演示

1. 使用 `employee` 登录，在“采购申请”新建需求，可添加多个商品。
2. 退出，使用 `manager` 登录，审批这笔申请。
3. 使用 `buyer` 登录，在“待下单”中生成订单，系统按供应商拆单。
4. 使用 `warehouse` 登录，在“采购订单”中填写本次验收数量，分批入库，也可关联原单退货并跟进补货。
5. 在“库存管理”登记领用，在“盘点与归还”中处理领用归还、库存盘点与差异。
6. 在“通知中心”查看审批与收货进展，在“个人中心”维护资料、修改密码。
7. 使用 `admin` 查看操作审计，在“运行与备份”中创建、校验与下载备份。

管理员也能对其他人的申请依次审批、下单、收货。首次初始化含 8 个商品、3 家供应商、6 笔申请、1 笔待收货订单和期初库存流水。

## 轻舟智能体

v24 新增 [需求预测、交期采购规划、审批辅助、RAG 采购知识库与经营报告](docs/ai-business-insights.md)。知识库按版本化制度和手册检索相关条款，生成带引用的回答，模型不可用时返回原文。新增能力已进入开发验证流程；线上体验截图仍为已经部署的 v23。

预算补货计划：输入「制定未来 15 天补货计划，预算 5000 元，分类：办公耗材」，或直接设置周期、商品、分类、供应商和预算后点击「生成补货计划」。系统扣除可见待审批、待下单和待到货数量，按剩余缺口占安全库存的比例排序，使用当前单价和整数采购数量分配预算；有权限时根据历史净领用量估计规划周期与登记交期中较长期间的需求。预算明显高于需求时给出合理额度建议，不承诺到货日期。确认后可预填补货申请，服务端重新检查价格、全局采购覆盖、合理需求和额度。

管理员可在「系统管理 → 采购预算策略」配置员工、主管、管理员升级审批额度及大额管理员审批门槛。超过角色额度或达到大额门槛仍可提交，最终须由另一位管理员审批；部门月度、年度预算和申请自身预算才是实际金额约束。策略修改记录在操作审计中，已提交申请保留原审批级别。

「审批与部门预算」支持按金额配置多级审批：申请人选首级负责人，最高匹配金额规则决定后续管理员节点；任一环节驳回结束该轮，全部通过后才能下单。审批记录和重新提交的历史轮次保留。管理员还可配置部门月度、年度预算，主管仅能查看本部门数据。预算以申请归属期间计算，待审、待下单及有效订单未交付金额占用额度，净收货金额为已执行；不代表实际付款。未配置的预算期间不限制部门额度。AI 补货计划与提交申请均检查部门可用预算。

管理员也能发起采购申请。独立主管可以作为管理员申请的首级审批人（即使所属部门不同），仅能查看明确指派其审批的跨部门单据；部门预算仍按申请归属统计。若金额规则配置的后续管理员正好是申请人，则从其他启用且未参与本轮的管理员中自动选择候补。无合格候补时保留草稿，不允许自审或跳过必要级别。

「供应商报价与价格分析」供管理员与采购专员登记、撤销同商品的多家报价，按有效期、起订量及采购数量比较单价和总额；历史价格按订单下单日期分组，使用已净收货数量计算加权均价和月度趋势，不代表付款。智能体可回答「比较办公纸的供应商报价」或「办公纸最近90天采购价格趋势」，也可在问题中指定采购数量。报价仅供决策，不会自动改写商品参考价或已审批订单价格。

「仓库与调拨」：管理员可新增仓库，管理员和仓库管理员可在两个仓库之间调拨库存。收货、退货、出库及盘点支持选择仓库，领用归还自动回原仓。调拨生成成对的进出库流水并保持总量不变；库存不足、旧版本盘点以及重复提交受到后端校验。历史库存自动归入主仓库，安全库存和 AI 补货规划仍按全仓汇总。

「Excel 数据中心」：管理员与采购专员下载 .xlsx 模板、预览校验并批量新增商品或供应商（每批最多 200 行，不覆盖档案）；SKU 和号码使用文本格式。报表使用实际 .xlsx 文件，可按关键词导出商品库存、分仓库存、采购申请以及有权限查看的订单与流水，每份最多 5000 行。

登录后从顶部打开「轻舟智能体」。先点「低库存商品」，选择一件商品查看现存量、安全库存缺口、可见待到货量和参考补货量。也可以输入「查一下办公纸库存和在途数量」。有权限的用户可将商品带入补货表单，提交和审批继续走原有流程。

快捷查询由后端直接执行。自然语言模式需要在启动应用前设置 `QINGZHOU_AI_API_KEY`。可用 `QINGZHOU_AI_MODEL` 和 `QINGZHOU_AI_ENDPOINT` 指定模型和 HTTPS 接口。模型负责选择工具，Spring Boot 校验计划并按当前用户权限查询业务数据。模型超时或返回无效计划时，页面会提示，可继续使用快捷查询。

### 运行真实模型评测

使用之前的 DeepSeek 配置，可在项目根目录直接运行 `powershell -NoProfile -ExecutionPolicy Bypass -File ./evaluate-agent.ps1`，按提示隐藏输入 API Key。脚本使用隔离内存数据库，结束后恢复当前进程的环境变量。

在一个新的 PowerShell 窗口执行以下命令。评测默认使用独立的内存 H2 和合成商品，向模型发送固定测试问句。密钥通过隐藏输入读取，仅在当前终端的进程环境中使用。请确认当前终端没有设置 `TEST_DB_URL`，以免接入自定义测试数据库。

```powershell
$env:QINGZHOU_AI_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host '模型 API Key' -AsSecureString)).Password
$env:QINGZHOU_AI_LIVE_EVAL = '1'
try {
    mvn.cmd -f backend/pom.xml -s backend/settings.xml -gs backend/settings.xml "-Dmaven.repo.local=$PWD/.cache/m2" "-Dtest=UsabilityPolishTest#liveInventoryAgentEvaluation" test
} finally {
    Remove-Item Env:QINGZHOU_AI_API_KEY,Env:QINGZHOU_AI_LIVE_EVAL
}
```

评测包含 32 条真实模型用例（单商品、库存预警、待办、重名、使用指南和带上文追问）以及常规构建中的 8 类模拟模型故障、权限与预算校验。真实模型用例逐条输出工具选择、业务结果、状态和耗时，汇总工具选择正确率、业务结果准确率、模型成功率、降级比例、平均耗时与 P95。使用合成数据，不需要访问生产数据库。真实模型评测需要显式开启，普通构建跳过。

管理员进入「运行与备份」查看智能体运行监控。最近 500 次请求保存在当前进程内，重启清零；不记录用户问题、账号或模型回答。模型成功率以返回有效计划的请求数除以模型路径请求数（包含未配置、限流等失败），降级比例以自动降级且成功返回查询结果的次数除以模型路径请求数；直接查询单列统计。平均与 P95 为全部智能体请求的端到端服务端耗时。工具选择正确率及业务结果准确率需有标准答案，只在评测报告中计算。当前不包含生产跨进程历史或告警。

DeepSeek Flash 固定用例实测（v22）：工具选择与业务准确率均为 31/32（96.875%），模型有效响应 32/32，降级 0/32，平均 831.9 ms，P95 1553 ms。失败用例「查询评测文件夹」返回空计划；后续版本明确简短商品查询的工具规则，并添加精确名称/SKU 的空计划降级查询及同名商品回归测试。

v23 复测：工具选择与业务准确率均为 32/32（100%），模型有效响应 32/32，降级 0/32，平均 874.3 ms，P95 1418 ms。原失败用例由模型正确选择 inspect 并返回两个候选商品。以上为固定合成数据单轮本地评测结果；工具选择准确率不会因降级而计为成功。

## 已实现

- 密码哈希、会话 Cookie 登录、CSRF 防护、退出与会话过期处理。
- 服务端角色权限、员工个人范围、主管部门范围、自我审批拦截。
- 采购申请、价格快照、审批/驳回、从已审批申请创建订单。
- 多商品明细、供应商拆单、分批收货、采购退货与补收、原子库存扣减、库存预警和流水。
- 关联原领用记录的归还、库存版本校验、盘盈盘亏、盘点记录。
- 个人资料、自助修改密码、旧登录失效；站内通知、未读筛选、已读处理和未读数轮询。
- 构建后的页面稳定运行、守护重启、登录 Windows 后启动、自动在线备份、校验和离线恢复。
- 创建申请和领用操作的持久化幂等标识；重复下单与收货保护。
- 商品和供应商创建、成员创建、业务操作审计。
- 商品和供应商资料编辑，价格变更保留历史申请快照，业务发生后锁定计量单位。
- 申请人修改待审批申请、修改并重新提交被驳回申请；审批与编辑均检查记录版本。
- 编辑成员姓名、部门和角色、启用/停用账号；变更后旧会话失效，并保护管理员账号。
- 工作台统计、筛选搜索、申请列表客户端分页、CSV 导出。
- 响应式布局、表单校验、弹窗键盘焦点管理、减少动画设置。
- SQL 版本迁移、自动化集成测试、构建脚本、CI、容器配置。

## 工程结构

```text
backend/
  src/main/java/com/qingzhou/procurement/
    SecurityConfig.java       登录、会话和请求保护
    Account.java              当前账号与角色检查
    ApiController.java        API 边界、输入校验
    ProcurementService.java   申请、审批、拆单、权限与幂等
    LineItems.java            商品快照与明细读取
    FulfillmentService.java   分批收货、采购退货和数量守恒
    InventoryOperations.java  盘点与领用归还
    PeopleService.java        个人资料与密码
    Notifications.java        站内通知
    BackupService.java        在线备份与自动调度
    SeedData.java             开发数据与首次管理员初始化
  src/main/resources/db/migration/  数据库迁移
  src/test/                   业务与接口集成测试
frontend/
  src/App.vue                 工作台、业务页面、交互表单
  src/components/             多商品、收退货、盘点、个人中心、通知与备份页面
  src/api.ts                  类型、统一请求与 CSRF 管理
  src/style.css               样式、响应式与动效
docs/
  architecture.md             状态、事务与数据库设计
  api.md                      接口与权限说明
start.ps1 / stop.ps1           稳定模式启动与停止
supervise.ps1                 异常退出后重启
restore.ps1                   备份校验与离线恢复
compose.yml                   PostgreSQL + Java + Nginx
```

页面与业务服务已按采购明细、收退货、盘点归还、个人中心、通知和备份拆分。数据库访问采用参数化 JDBC，使库存条件更新和行锁的行为清晰可见。业务说明见 [五项功能](docs/five-features.md)，启动和恢复见 [运维说明](docs/operations.md)。

## 验证

```powershell
cd backend
mvn -B -s settings.xml -gs settings.xml "-Dmaven.repo.local=../.cache/m2" verify
```

```powershell
cd frontend
npm.cmd run build
```

后端测试覆盖权限、登录、申请与库存规则，多商品拆单、分批收退货、并发收货、盘点、归还、个人资料、密码、通知、备份恢复和云部署校验。密码最低长度为 8 字符；服务器密码恢复步骤见 [密码恢复说明](docs/password-recovery.md)。业务测试使用独立数据库，不改变本地业务数据。

CI 已配置 H2 测试和 PostgreSQL 测试任务。要在独立 PostgreSQL 测试库运行相同测试，设置 `TEST_DB_URL`、`DB_USER`、`DB_PASSWORD`；测试库必须为空且可被写入，不能指向业务数据库。

## PostgreSQL 与 Docker

线上业务应用采用阿里云 Ubuntu 服务器，由 Nginx 提供 HTTPS，Spring Boot 和 PostgreSQL 在服务器本机运行。站点配置、证书和更新步骤见 [阿里云上线流程](docs/public-launch.md)。

服务器上的模型配置写在 `/etc/qingzhou/server.env`。编辑后执行 `sudo systemctl restart qingzhou`，再从智能体入口测试真实问句。遇到上游错误可用 `sudo journalctl -u qingzhou --since "10 minutes ago" --no-pager` 查看 `Inventory AI` 日志。

仓库也保留 [Render 与 Neon 免费云部署方案](docs/cloud-free-deployment.md)。

安装 Docker 后，复制 `.env.example` 为 `.env`，填写数据库密码与至少 8 位的管理员初始密码，再运行：

```powershell
docker compose up --build -d
```

页面为 http://127.0.0.1:8088，账号为 `admin`，密码使用自己配置的 `BOOTSTRAP_ADMIN_PASSWORD`。此模式不初始化演示账号和业务数据，先创建供应商、商品和团队成员，再进行业务操作。数据库通过命名卷持久化。示例默认只监听本机。

不用 Docker 时，设置 `SPRING_PROFILES_ACTIVE=postgres`、`DB_URL=jdbc:postgresql://...`、`DB_USER`、`DB_PASSWORD`、`BOOTSTRAP_ADMIN_PASSWORD` 后启动 JAR。密码只在数据库无用户时初始化，不用于后续重置密码。对外服务时需要 HTTPS，并设置 `COOKIE_SECURE=true`。

## 当前边界

- 当前仍为单组织、单仓库和单级审批。
- 未实现草稿、撤销、采购取消、退款、发票、多仓库、多租户、复杂审批流和支付；采购退货按补货处理。
- 商品、供应商和成员支持创建、查询与编辑，成员支持启用/停用，个人中心支持改密；尚无忘记密码找回。
- 请求列表在客户端筛选与分页；库存流水、审计最多读取最近 500 笔。大数据量前应增加服务端分页与索引验证。
- 会话保存在单个应用实例中；横向扩容前需引入共享会话等部署设计。
- PostgreSQL 集成与容器构建已通过 GitHub Actions；阿里云 HTTPS 部署已完成并通过服务健康检查。长期生产负载、模型持续可用率与告警仍需验证。本机备份需另行保留异盘副本以应对磁盘故障。

建议下一步按业务需要增加采购取消/退款、预算与对账、正式部门实体和服务端分页，再考虑多租户或消息队列。
