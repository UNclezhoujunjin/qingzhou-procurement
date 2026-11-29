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

发布时从 Actions 中选择 main 对应的绿色运行记录，下载其 artifact。上传三个文件到服务器 /home/admin，使用现有命令部署：

```bash
sudo bash /home/admin/update-server.sh
sudo systemctl is-active qingzhou
curl --fail --silent http://127.0.0.1:8080/actuator/health
```

更新脚本核对 SHA-256、先创建数据库备份、保留旧 JAR，再更新应用和检查健康状态。若启动失败会恢复旧 JAR；数据库迁移可能已生效，需要根据迁移内容处理。当前保留人工部署确认，GitHub Actions 不持有服务器 SSH 凭据，不会自动更改线上应用。

## 配置隔离

真实 API Key、数据库密码和服务器配置位于服务器 /etc/qingzhou/server.env。域名、IP、证书路径应在安装时针对真实服务器设置；Git 中的 Nginx 配置是示例。不要提交 .env.local、备份、数据库文件、构建目录、打包文件、SSH 私钥或证书私钥。
