# 设计书 60 · 设备授权与本机事项同步

覆盖第 119 步「两端事项库接入同步」和第 120 步「Windows 同步入口与 GitHub 授权」。

## 连接和恢复

同步入口放在「设置」，由用户主动连接。Windows 显示 GitHub 给出的设备验证码，通过系统浏览器完成授权。应用包只需要公开的 GitHub App Client ID 和应用短名。首次连接自动查找或创建个人账号下的 `qingsonghui-sync` 私有仓库；识别到已有密文时，请用户输入已连接设备上的恢复密钥。新增设备先验证密钥能解密同一工作区，验证后才交换事项。若两台空白设备同时启用，条件写入只接受一台设备的初始密文，另一台设备可重新输入先完成同步的设备上的密钥。[GitHub App 设备授权](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)

## 授权和保管

发布用 GitHub App 启用设备授权和短期用户令牌，申请 Repository creation 与 Contents 的写权限。GitHub 会给应用授予它创建的仓库的访问权。用户可从连接页打开 GitHub 管理仓库安装与授权。后续交换前会核对个人账号、仓库和工作区标识。Windows 用当前用户的 DPAPI 保管身份、GitHub 授权与恢复密钥；令牌续期后先保存新凭据，再尝试同步。断开本机时清除本机授权，保留已经绑定的账号、恢复密钥和本机事项，以便续接。[GitHub App 仓库权限](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app) · [设备授权续期](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)

## 现有事项和离线使用

两端用本机数据库记录同步标识和字段版本。完成状态、截止时间和提醒可独立合并，等待网络时发生的本机操作也参与合并。两个设备已各自汇入同一正式作业时，可根据作业平台标识对齐。已有的原文、账号登录状态和提交入口继续由当地来源提供。Windows 正常运行时约每五分钟检查，检查失败显示在设置里，事项可继续在本机使用。Android 的界面、系统凭据保管与后台联网调度待接入。

## 发布接入

Windows 构建从 `EASYDDL_GITHUB_APP_CLIENT_ID` 与 `EASYDDL_GITHUB_APP_SLUG` 读取公开配置，也可用构建脚本的同名参数传入。缺少这两项的构建不显示同步入口。发布前用两个独立设备验证首次安装授权、选择授权范围、自动建仓、密钥恢复、授权撤回及离线修改。新设备目前按默认名称查找仓库，外部改名后的首次接入还需要支持按 ID 找回。
