# 任务书 256 · GitHub 授权后接续换机

## 正式 GitHub 授权

- 用 Gni233 已授权的 Windows 隔离资料向 GitHub 续期，成功取得有效授权。账号接口确认 Gni233，安装列表返回零。目标仓库接口返回 404，当前授权无法确认该私库是否已存在。本次正式联调停在 App 安装授权，未执行正式仓库写入。 [GitHub 授权续期](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens) · [GitHub App 安装](https://docs.github.com/en/apps/using-github-apps/installing-your-own-github-app)
- 两端从轻松汇打开 GitHub 仓库授权页后，回到 Windows 窗口或 Android 应用时，自动用已有登录再检查一次。权限通过后接续建仓和首次同步，或进入另一台设备的恢复密钥输入。用户可以用原有按钮手动重试，应用重启后也保留这个入口。

## Windows 与 Android 双向验收

- 两端运行本轮源码构建，连接同一隔离模拟仓库。Windows 验证设置页显示待安装。普通窗口焦点切换不会继续建仓。模拟授权后的窗口返回自动接续，首次写入一份密文，账号只完成一次设备授权。Windows 使用原生本机加密存储。
- Android 在独立模拟器用户以空白资料接入。模拟授权后重新进入前台，自动识别已有仓库。错误密钥未写入任何数据，正确密钥可恢复源规则、截止时间、已提交状态和完成时间。模拟 503 后手动重试成功。
- Android 通过本机课程读取入口复核同一条样例作业，在原事项补齐原文和提交入口，保持原编号与完成时间。手机新增一条报名事项，首次写回遇到 503，重试后传到 Windows。两端最后核对仓库一共只有两次有效写入，原账号规则和 Windows 上已有平台回执保留。
- 30 组共用回归通过，包含远端版本冲突后重新读取和合并。正式私库写入、真人 Android 设备登录和真实学习平台换机仍待验收。本轮改动尚未发布。
