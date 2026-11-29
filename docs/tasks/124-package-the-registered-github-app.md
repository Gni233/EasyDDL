# 任务书 124 · 接入正式 GitHub App

## 要解决的问题

两端的同步功能需要使用可由普通用户授权的正式 GitHub App，并可从默认安装包进入设备登录。

## 本步交付

- 按用户授权在 `Gni233` 下注册 Qingsonghui Sync，开放其他用户安装，启用设备流程和短期用户令牌。配置仓库创建与内容读写权限，应用主页暂用发布者的 GitHub 个人主页。[Qingsonghui Sync](https://github.com/apps/qingsonghui-sync)
- Windows 和 Android 的 0.5.6 默认构建共用正式 App 的公开 Client ID 与短名。测试时可用成对的构建参数覆盖。

## 验收结果

- 公开安装页可访问，正式 Client ID 已从 GitHub 获取真实的设备验证码。Windows 和 Android 测试包版本均为 0.5.6，打包后核对了正式 App 配置，并将 Windows 便携包、已签名通知版和 Android 测试 APK 放到本机 Downloads。
- 正式账号的私有建仓和跨设备交换单独验收。
