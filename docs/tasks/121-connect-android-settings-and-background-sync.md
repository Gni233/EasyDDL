# 任务书 121 · Android 设置与后台同步

## 要解决的问题

让 Android 可以从设置登录 GitHub、连接同一私有仓库并恢复事项。用户关闭设置页或离开轻松汇后，由系统在合适的联网时机继续同步。

## 本步交付

- 「设置 → 跨设备同步」提供连接、取消授权、恢复密钥、立即同步和断开本机。系统浏览器负责 GitHub 登录，轻松汇在进程存活时可以继续等待授权。已有仓库先验证密钥，再恢复事项和规则。
- Android 使用 Keystore 生成设备密钥，授权信息和恢复密钥加密写入应用的非备份目录。恢复密钥只在用户主动查看时显示。断开本机后清除授权，保留已有事项和恢复密钥。
- 连接成功后登记持久化的 15 分钟周期联网任务，实际运行时间由 Android 安排。后台请求使用系统分配给该任务的网络。手动和后台检查串行交换同一事项库，断开后取消系统任务。[Android 后台任务](https://developer.android.com/reference/android/app/job/JobInfo.Builder) · [Android Keystore](https://developer.android.com/privacy-and-security/keystore)
- Android 构建从 `EASYDDL_GITHUB_APP_CLIENT_ID` 与 `EASYDDL_GITHUB_APP_SLUG` 读取与 Windows 相同的公开配置，也可传入 `easyddlGithubAppClientId`、`easyddlGithubAppSlug` Gradle 属性。未配置的构建隐藏同步入口。

## 验收结果

- 在独立 Android 模拟器中，用模拟 GitHub HTTPS 响应走过设置入口、取消授权、重新连接和恢复。错误密钥未触发后台工作。正确密钥恢复事项后，验证了正式事项数据库、Keystore 密文与持久化系统任务。
- 关闭活动页面并清除运行时连接状态后，由系统启动同步任务，确认能重读本机凭据并写回新事项。断开后系统任务消失，本机事项和恢复密钥保留。默认构建隐藏入口，手动汇入和事项查询回归通过。
- 正式 GitHub App 配置尚未接入。真实账号与 Android 真机待端到端验收。
