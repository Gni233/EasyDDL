# 设计书 473–474 · 把课程回执绑定到本次提交

事项状态由课程平台的证据更新。作答框的草稿按答题区保存，每次明确提交时先尝试记录涉及的草稿版本。网页获得本机记录结果后继续提交。若记录超时，页面仍执行用户点下的提交，本机保留草稿。页面切换期间继续编辑或在另一窗口写入的新版本，下次打开时可恢复。

Windows 与 Android 共用回执判定。同一份作业的详情页可以用明确的提交成功结果确认。课程列表需要提交前的近期开放记录和跳转后实际显示的已提交答卷。只看到其中一页时按精确答卷识别；合并兼容链接要求完整的列表证据。

加入新课程平台时，适配器应提供可信的课程、作业与答卷身份，以及开放和已提交状态的可见证据。把现有状态表达接入统一回执判定后，自动聚合、草稿清理和事项状态可以使用同一份证明。已确认的回执自动更新事项。

[Android WebView 页面事件](https://developer.android.com/reference/android/webkit/WebViewClient) · [WebView2 消息与页面事件的顺序](https://learn.microsoft.com/en-us/dotnet/api/microsoft.web.webview2.core.corewebview2.webmessagereceived?view=webview2-dotnet-1.0.3800.47#remarks)
