# 任务书 292 · 安卓系统折叠后仍可核对独立审批通知

## 修正

- 安卓系统把若干独立通知自动折叠时，继续核对底下的独立通知原文。应用主动设置分组、排序键、群聊格式或代发的消息继续按原来的范围汇入。分组摘要不会充当审批回执。
- 区分系统自动分组的覆盖值和原通知自身的分组字段，沿用已经验证的应用身份、原文、正式详情地址和完成时间。 [Android 通知分组](https://developer.android.com/develop/ui/views/notifications/group) · [AOSP 分组实现](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-15.0.0_r1/core/java/android/service/notification/StatusBarNotification.java)

## 验收

- 独立发布器通过 Android 系统真正送达审批通知，轻松汇通过已授权的通知监听接收。0.5.63 读到被系统自动折叠的正文后没有处理。覆盖升级到签名 0.5.64 后，同样的独立回执能关闭对应原事项。应用主动分组、聊天消息和摘要对照均按预期处理。应用进程重启后再次读取系统留存的回执，手动恢复的事项依然保持待办。
- Windows 0.5.63 的受控补查中，两条原文同时读取会按系统发出时间排序并正确归并。分次读取且通过回执先进入时，后到的旧原文无法补写处理状态。留待下一份设计书修正。安卓测试用隔离通知源，真实飞书通知和鸿蒙待验，模型请求为零。
