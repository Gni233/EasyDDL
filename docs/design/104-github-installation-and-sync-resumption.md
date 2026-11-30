# 设计书 104 · 接续 GitHub 同步与减少测试占用

覆盖第 207 步的磁盘清理和第 208 步的 GitHub App 接续。

## 登录、安装与仓库访问

从轻松汇设置进入 GitHub 设备授权。授权确认账号身份，App 安装授权 GitHub 上的资源访问。只有在仓库访问受限且完整安装列表确认当前账号缺少安装时，界面才提示「在 GitHub 安装」。安装页由 GitHub 提供，可通过「仅选定仓库」缩小授权范围。 [GitHub App 安装说明](https://docs.github.com/en/apps/using-github-apps/installing-your-own-github-app) [已授权用户的安装列表接口](https://docs.github.com/en/rest/apps/installations#list-app-installations-accessible-to-the-user-access-token)

「安装后继续」沿用本机加密授权。应用只在用户操作后重新核对仓库。仓库若已存在同步资料，恢复流程需要已有恢复密钥。只有核实仓库归属、私有状态及同步文件缺失后，才进入首次加密写入。创建采用 GitHub App 的仓库创建权限。 [GitHub 仓库创建权限说明](https://github.blog/changelog/2026-10-13-github-app-improvements-for-least-privilege-and-management/)

## 控制验证留下的磁盘占用

Windows 覆盖升级用当前与上一版安装产物验收。保留可验证的压缩包和校验值，旧版本运行时按需解包。Android 功能验证复用一份独立模拟器，以冷启动方式运行并在验收后关闭，不为每一步保存内存快照。涉及账号的正式联调使用一份隔离资料，保留已有加密授权以接续即可。
