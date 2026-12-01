# 任务书 267 · 给移动端接通私网模型 HTTPS

在现有已连接的 Tailscale 网络上，用独立的 8443 HTTPS 端口代理这台电脑的 `127.0.0.1:7864`。启用了 Tailscale Serve，访问范围为私有网络。电脑其余 Serve 路由继续使用原端口和路径。Android 0.5.47 在识别到 Tailscale HTTP 时指出可填写 Serve 提供的 HTTPS 地址。 [Tailscale Serve](https://tailscale.com/docs/reference/tailscale-cli/serve)

实际 HTTPS 验收通过。不带密钥的模型列表请求返回 401，使用原已保存的网关鉴权返回 200 和模型列表。TLS 验证保持启用。鸿蒙平板使用同一私网后，可填入已交付地址和原模型配置；平板到电脑的实际请求待真机验证。

## 0.5.47 验收文件

- [Android APK](/C:/Users/20226/Downloads/qingsonghui-android-0.5.47.apk)
- [Windows 通知版 MSIX](/C:/Users/20226/Downloads/qingsonghui-win-notifications-x64-0.5.47.msix)
- [Windows 便携版 ZIP](/C:/Users/20226/Downloads/qingsonghui-win-x64-0.5.47.zip)

三份交付文件复制后校验一致。Android 签名和应用标识沿用 0.5.46。Windows MSIX 签名与上一版本一致，便携与通知版共用相同的应用代码。本轮在隔离资料和设备环境验收。
