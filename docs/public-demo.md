# 独立真实功能演示

演示站使用完整的轻舟前后端，独立域名、独立 JVM 和 H2 内存数据库。正式 PostgreSQL、正式账号、私密环境文件和模型 API Key 均不共享。公开账号是模拟管理员 `demo`，密码 `Demo@2026`；访问演示首页自动登录。通过顶部「切换演示角色」可以体验员工、主管、采购、仓管和独立审批员。

公开环境禁止成员创建、删除、改密、个人资料修改和备份接口。支持实际采购、审批、入库、报价比较和预算配置；共享模拟数据在服务重启后恢复。独立实例不调用收费外部模型，智能体快捷查询及具备降级规则的自然语言查询仍读取真实演示数据库。

## 本地体验

运行 `./start-public-demo.ps1` 后访问 http://127.0.0.1:5180，停止该窗口即可清空演示数据。它不修改正常本地数据库。

如需同时体验统一首页，在另一个 PowerShell 窗口执行：

```powershell
$env:PUBLIC_DEMO_URL='http://127.0.0.1:5180/'
.\stop.ps1
.\start.ps1
```

打开 http://127.0.0.1:5173，首页「立即体验产品」跳转到自动登录的演示站；「登录工作空间」仍使用原本的本地成员账号。正式环境仅接受 HTTPS 演示入口。

## 阿里云上线

1. 域名 DNS 添加 `demo` 的 A 记录，指向现有服务器公网 IPv4。
2. 构建经过完整 CI 的新版发布包，并将 JAR、SHA256 校验文件及 `deploy/aliyun/install-public-demo.sh` 上传服务器。
3. 在服务器执行 `sudo bash /home/admin/install-public-demo.sh /home/admin/qingzhou.jar /home/admin/qingzhou.jar.sha256`。独立服务仅监听 127.0.0.1:8081，不需开放新公网端口。systemd 使用独立动态用户、文件系统隔离、仅本机网络及内存限额；每 30 分钟重启并重新初始化模拟数据。
4. 先配置 `nginx-public-demo-http.conf` 为独立站点，检查并重载 Nginx。用 Certbot 的 webroot 模式为 `demo.wszjj.me` 申请证书，webroot 为 `/var/www/qingzhou-acme`。
5. 证书签发成功后，以 `nginx-public-demo.conf` 替换该演示站点配置，执行 Nginx 语法检查及重载。HTTPS 虚拟主机具有独立 Cookie 和请求频率限制。
6. 验证演示站访问、默认登录、角色切换、真实采购流程、模拟数据重置及受限接口后，给正式服务私密环境配置添加 `PUBLIC_DEMO_URL=https://demo.wszjj.me/`，重启正式服务。首页即显示一键体验入口。

不要在正式服务中启用 public-demo profile，也不要将正式的环境文件复制到演示服务。正式发布和演示服务升级独立管理，避免一次发布影响两者。
