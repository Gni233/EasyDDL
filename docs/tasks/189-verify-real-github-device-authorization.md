# 任务书 189 · 联调正式 GitHub App 的设备授权

## 已核对的外部状态

- GitHub 连接器当前登录 Gni233。GitHub 公共资料确认 Qingsonghui Sync 由该账号登记，公开的权限包括创建仓库、读写仓库内容和读取元数据。连接器对预定名称的查询返回 404，实际绑定需由该 App 的授权结果核对。 [正式 GitHub App](https://github.com/apps/qingsonghui-sync) · [GitHub App 权限说明](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app)
- 使用 0.5.28 签名包内的授权代码生成正式设备码，联调进程轮询 GitHub。官方页面上的同意动作由用户完成。联调使用两份本机隔离事项库。授权后先核对账号。如果专用仓库已有密文，停在恢复密钥步骤。得到空仓库时，验收首份空状态写入、连接重开和第二份库的恢复。 [GitHub 设备授权说明](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app#using-the-device-flow-to-generate-a-user-access-token)

## 本步改动与验收

- 未带启动参数的独立联调进程直连超时。Windows 正式启动器已有系统代理选项。此次让 GitHub 授权、续期和仓库交换复用 Windows 网页汇入的连接方式，按同样的显式 HTTPS 代理和绕过名单执行。
- 用配置的代理读回正式 App 的 HTTP 200 公开资料。共享测试复验了私有仓库绑定、密文交换、条件写入及具名查询同步。

浏览器控制工具超时，本轮通过官方设备授权链接交由用户确认。真实仓库绑定与写入等待本次设备授权。Windows 安装版仍为 0.5.28。
