# 任务书 23 · 在 Android 核对本学期 QQ 课程群通知

## 要解决的问题

Android 已能保存「汇入本学期 QQ 课程群作业」。它还需要从课程平台取得最新学期目录，并从系统通知取得足以辨认群聊的证据。课程平台和群聊接入顺序可以不同。

## 本步交付

- 在 Android 确认汇入后可在应用内连接国科大在线。仅为 QQ 认群需要课程数据时，同步在核对课程目录后结束。与 Windows 共用课程目录的格式和课程名规范。
- 对包含群标记、会话名称和会话标识的 QQ 或 TIM 通知，按已核对的课程目录匹配群聊。在本机记住匹配，两个不同会话竞争同一门课时，暂停该课程的后续自动收录。已经汇入的事项继续保留。[群聊通知](https://developer.android.com/reference/android/app/Notification.MessagingStyle) · [会话通知渠道](https://developer.android.com/reference/android/app/NotificationChannel#getConversationId())
- 目录准备好后先核对仍保留的通知所涉及的群，再补收符合范围的原文。匹配到的后续通知可继续自动汇入。沿用四个月的作业范围和既有去重。报名等其他事项继续按自己的规则处理。[系统保留的通知](https://developer.android.com/reference/android/service/notification/NotificationListenerService#getActiveNotifications())
- Android「汇入状态」显示等待目录、已核对的群和待确认的课程。课程目录更新时重新核对，软件重启后继续使用已保存的范围。

## 验收

在隔离的 Android 模拟器里先发送合格和不合格的通知，再让课程页核对目录。验证补收、新通知、四个月边界、同名群、私聊、缺少会话标识、重启和重复读取。确认 Android 原位更新保留已有原文，并回归 Windows 的当前学期群匹配。

## 已验证的范围

- 模拟器安装隔离通知发送器，经实际 Android 通知服务发布测试消息。连接器通过样例课程页读到两门课，没有打开作业列表。此前保留的 C 语言通知被补收，随后新发的 C 语言作业继续入箱。社团报名也按自己的汇入范围入箱。
- 已保留的往年群、私聊、无会话标识的通知和超过四个月的作业均未收录。两个同名数据结构群进入待核对。重复补收未增加事项，重启保留了学期目录、已核对群和待核对状态。
- Windows 从共用课程目录构建通过，原有的 C 语言群匹配、切换学期和登录等待样例通过。Android 0.4.13 原位更新保留已有的 9 条来源原文。
- 验收时，8 条测试通知曾进入模拟器的正式收件箱。按测试原文和记录编号核对后，移除对应的独立测试事项，并将 QQ 最近收录时间恢复到原有 QQ 原文的最新时间。已移除隔离发送器并恢复原通知授权。
- 真实安卓版 QQ 或 TIM 是否为用户的课程群提供这些通知字段，仍需登录实测。此入口的补收范围由 Android 当前可见的通知决定。[Android 通知监听](https://developer.android.com/reference/android/service/notification/NotificationListenerService#getActiveNotifications())
