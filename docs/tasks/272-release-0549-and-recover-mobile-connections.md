# 任务书 272 · 交付 0.5.49，接续移动端连接

## 本版处理

- 国科大在线的校园中转如果一直留在「正在跳转」提示，课程窗口会指出这一步未完成，并提供「重新打开」。主页面遇到 DNS、网络、证书或 HTTP 错误时也会显示对应提示。重试从原入口开始，同一次打开继续使用已有登录会话。证书异常会中止连接。 [Android WebView 回调](https://developer.android.com/reference/android/webkit/WebViewClient)
- Android 的「授权采集」优先打开轻松汇的通知使用权页。系统没有该入口时尝试通知使用权列表，必要时打开系统设置并给出搜索词。返回应用后沿用实际授权和监听状态。 [Android 通知使用权设置](https://developer.android.com/reference/android/provider/Settings#ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
- 模型连接区分 Tailscale 域名找不到、私网端口不可达、HTTPS 证书异常与服务鉴权失败。0.5.49 也包含按原 Git 版本读取私库密文的修复。 [Tailscale Serve](https://tailscale.com/docs/reference/tailscale-cli/serve)

## 验收

- Android 15 模拟器从 0.5.48 覆盖安装并重启，原事项、校正日期、提交回执、模型用量及通知授权仍可读取。课程页面通过受控 SEP 中转、同窗跳转、503、失败后重新打开及正式详情回执测试。点实际系统通知设置中的授权开关后，回到应用读到监听已接入。模型测试拒绝了本地自签名证书，测试服务未收到 HTTP 请求。模拟器没有解析到私网域名，应用给出了 Tailscale 网络提示。本机从私网 HTTPS 接口收到预期的 401。
- Windows 0.5.49 在隔离环境中重开 0.5.48 保存的事项、日期、微信原文和课程回执。31 组共用回归及 Windows 微信专项通过。签名包中的程序从正式 GitHub 私库读取密文，进入恢复密钥步骤并拒绝错误密钥。真实仓库验证仅使用 GET，完整恢复需原恢复密钥。
- 平板仍未接入调试。鸿蒙 4.2.0 的实际安装、校园账户登录、私网模型及锁屏后通知需在平板上复验。电脑的个人安装仍为 0.5.45。

## 安装包

APK 和通知版 MSIX 沿用 0.5.48 的签名与安装标识。三份文件复制后均核对 SHA-256。

- [Android APK](/C:/Users/20226/Downloads/qingsonghui-android-0.5.49.apk)
- [Windows 通知版 MSIX](/C:/Users/20226/Downloads/qingsonghui-win-notifications-x64-0.5.49.msix)
- [Windows 便携版 ZIP](/C:/Users/20226/Downloads/qingsonghui-win-x64-0.5.49.zip)
