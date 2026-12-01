# 任务书 315 · 核对安卓常用路径的系统接口

## 验收

- 对照 0.5.68 安装包和 Android SDK 接口表检查汇入、通知、模型、课程登录及文件操作。运行系统版本较高才有的框架接口均已在相应分支核对版本。另查 0.5.69 新增的通知身份和时间轴调用。
- Android 8.1 原生消息样式会提供会话标题和正文，但缺少后续版本使用的明确群聊标记。缺少群聊证据的系统通知不会按某个指定群收录。鸿蒙 4.2.0 上实际 QQ 和微信通知字段需要真机核对。 [Android 通知接口](https://developer.android.com/reference/android/app/Notification#EXTRA_IS_GROUP_CONVERSATION) · [Android 8.1 消息样式实现](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-8.1.0_r1/core/java/android/app/Notification.java#L5574-L5584)
