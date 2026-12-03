# 设计书 481–482 · 草稿留在原事项

课程状态确认后，事项可退出待办并在过去的时间轴留下记录。重新核对、掉线或跨设备查看时，用户仍可能需要之前的文字和附件。只要当前设备还留有草稿，就从原事项的「本机草稿」展开，答案只读可复制。默认收起，无草稿时省略入口。

摘要和答题区在本机分别保存。两处完全一致时在界面上显示一次，各答题区仍可分别查看。Windows 沿用加密文件和原有路径。安卓沿用私有数据库和用户选过的文档引用，只有点「打开」时才把该文档的临时读取权限交给查看器。

课程回执、事项状态和本机答案分别沿用各自的记录。用户无论是否登录，都可以取回还在这台设备上的文字。换机同步能恢复事项，草稿入口由当前设备上的实际记录决定。

[Android 可选中文本](https://developer.android.com/reference/android/widget/TextView#setTextIsSelectable(boolean)) · [Android 文档查看与读取权限](https://developer.android.com/reference/android/content/Intent)
