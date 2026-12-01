# 任务书 288 · 从安卓已填的模型服务选择模型

## 修正

- 在模型设置中从当前接口取可选列表。选中的值先写到输入框，测试并保存后才成为正式配置。有些兼容服务只提供对话接口，仍可手动填写模型标识。
- 定向使用原接口保存的密钥，切换地址时明确提示重新输入。列表请求只访问当前服务的同路径接口，不跟随跳转，取消设置后忽略旧响应。Tailscale 连接提示包含 Serve 的完整 HTTPS 地址、端口和分流检查。

## 验收

- 真实 Android 设置界面用隔离 TLS 服务验证取列表、选中、保存、密钥作用域、手动回退和取消。读取列表未发送对话正文，用量为零。测试连接的模拟响应返回 17 Token，应用按服务报告的值显示。
- 合并包运行 32 组共享回归并验证 APK 签名。鸿蒙 4.2.0 与用户实际私网地址待真机验证。 [Tailscale Serve](https://tailscale.com/docs/reference/tailscale-cli/serve) · [Android 分流](https://tailscale.com/docs/features/client/android-app-split-tunneling)
