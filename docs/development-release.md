# 轻舟开发和发布流程

统一源码仓库为 GitHub 的 qingzhou-procurement。develop 用于集成开发，main 用于已验证的发布版本。公开源码仅包含示例配置。日常开发时从最新 develop 或 main 拉出功能分支，提交后发起 PR，检查通过再合并。

## 开发

```powershell
git switch develop
git pull --ff-only
git switch -c feature/my-change
# 修改代码，检查 git diff，再执行现有本地构建
powershell -NoProfile -ExecutionPolicy Bypass -File ./build-server.ps1 -Offline
git add <本次修改的源码文件>
git commit -m "Describe the change"
git push -u origin feature/my-change
```

在 GitHub 创建指向 develop 的 PR；集成完成后，创建 develop 到 main 的 PR。合并前检查 verify 工作流的四项任务（H2、前端、PostgreSQL、容器构建）。真实模型评测不在默认 CI 中使用外部 API，可单独在本地运行 evaluate-agent.ps1。

## 构建发布包

main 分支收到提交时，verify 完成四项验证后才执行 release-package。该任务将 Vue 静态文件嵌入 Spring Boot JAR，生成包含 qingzhou.jar、qingzhou.jar.sha256 和 update-server.sh 的 GitHub Actions artifact。名称为 qingzhou-server-<提交 SHA>，保留 30 天。

上线前在 GitHub 仓库 Settings → Secrets and variables → Actions → Variables 添加 VITE_SITE_ICP_NUMBER，值使用实际网站备案号；本地使用被 Git 忽略的 frontend/.env.local。此值是公开显示在页面底部的备案号，禁止把任何 API Key 或密码放进 VITE_ 前缀变量。

完成一次性配置后，main 推送会自动触发 deploy-production，下载同一次运行的发布包，核验 SHA-256，通过固定的 SSH 部署账号上传并调用服务器根用户安装的受限更新入口。GitHub Actions 的 production 环境只允许 main 部署；全流程不使用数据库密码或模型 API Key。

## 一次性配置全自动部署

1. 在本机创建只用于 CI 的独立 Ed25519 密钥：

```powershell
ssh-keygen -t ed25519 -f "$env:USERPROFILE\.ssh\qingzhou_ci" -C "qingzhou-ci"
```

按提示设置为空的 passphrase（GitHub Actions 无交互）。私钥留在本机，仅作为 GitHub Secret 填入；不要上传到服务器或 Git。公钥 `qingzhou_ci.pub` 上传至服务器 `/home/admin`。

2. 通过阿里云控制台把 `deploy/aliyun/setup-ci-deploy.sh`、`deploy/aliyun/ci-deploy-server.sh`、`deploy/aliyun/update-server.sh` 上传至同一目录 `/home/admin`，执行：

```bash
sudo bash /home/admin/setup-ci-deploy.sh /home/admin/qingzhou_ci.pub
```

脚本创建仅用于部署的账号 `qingzhou-deploy`，安装 root 所有的更新脚本与限定无参数的 sudo 规则，并输出服务器 Ed25519 主机公钥。将实际服务器地址（默认 SSH 端口 22）与主机公钥拼成一行，例如 `203.0.113.10 ssh-ed25519 AAAA...`，作为固定 known_hosts。不要从未验证的网络连接直接接受主机密钥。

3. 在 GitHub Settings → Environments 创建 `production`，限定允许部署的分支为 main。在该环境的 Secrets 中填写：

| Secret | 值 |
| --- | --- |
| DEPLOY_HOST | 实际服务器公网 IP 或 SSH 主机名 |
| DEPLOY_SSH_KEY | 本机生成的 `qingzhou_ci` 私钥完整内容 |
| DEPLOY_KNOWN_HOSTS | 从阿里云可信终端取得的主机公钥，前面加实际服务器地址 |

在 Settings → Secrets and variables → Actions → Variables（仓库级）设置：

| Variable | 值 |
| --- | --- |
| VITE_SITE_ICP_NUMBER | 实际公开的网站备案号 |
| DEPLOY_PUBLIC_URL | 实际网站 HTTPS 地址 |
| DEPLOY_ENABLED | true（仅在配置完成后启用） |

4. 在 Actions → verify → Run workflow 选择 main，手动运行第一次。之后每次合并 main 自动执行，无需重新上传 JAR。GitHub 运行器需能连接服务器的 SSH 端口；保持现有防火墙策略，不开放数据库或应用内部端口。

服务器更新脚本以互斥锁避免并发更新，校验包后先备份数据库、保留旧 JAR，再替换应用并验证服务状态与健康接口。GitHub 比对安装后的 JAR SHA-256，再检查 HTTPS 首页。若服务启动失败会恢复旧 JAR；数据库迁移可能已经生效，需要根据迁移内容处理。部署任务只处理当前 main，旧提交被更新后会跳过。可以将 DEPLOY_ENABLED 改为 false 暂停自动部署。

## 人工部署备用方式

从 Actions 中选择 main 对应的成功运行记录，下载其 artifact，上传三个文件至 /home/admin：

```bash
sudo bash /home/admin/update-server.sh
sudo systemctl is-active qingzhou
curl --fail --silent http://127.0.0.1:8080/actuator/health
```

人工部署继续使用同一更新脚本。自动部署的服务器端脚本由管理员一次性安装，后续若修改部署脚本本身，应先人工审核并更新 root 所有的服务器脚本。

## 配置隔离

真实 API Key、数据库密码和服务器配置位于服务器 /etc/qingzhou/server.env。域名、IP、证书路径应在安装时针对真实服务器设置；Git 中的 Nginx 配置是示例。不要提交 .env.local、备份、数据库文件、构建目录、打包文件、SSH 私钥或证书私钥。
