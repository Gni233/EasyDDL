# 罗汇

罗汇是个人信息收件箱，提供 Android 和 Windows 体验版。作业、活动报名和资料可以从不同来源归到同一个事项，保留来源原文。

## Windows 体验

解压 Windows x64 体验包，打开 `Luohui/Luohui.exe`，保留同目录的 `app` 和 `runtime`。运行时已随包提供。

- 点「体验示例」，选中高数作业后点「模拟收到延期」，查看归并后的原文、截止时间和提醒。
- 复制一段消息或链接，点「粘贴导入」或按 Ctrl+V。可选择 QQ、微信、学习通等来源标签。
- 「管理网页订阅」接入 HTTPS RSS 或 Atom。应用运行期间每 15 分钟更新一次，也可手动更新。
- 「配置订阅模型」支持兼容 Chat Completions 的服务。配置后可在「生成订阅」中使用模型，也可用本地规则。请求只包含用户写的订阅要求和当前规则。规则经确认后应用于自动采集。
- 提醒通过应用状态和 Windows 托盘显示，应用退出时暂停。

### Windows 系统通知

Windows 11 的通知版 MSIX 声明了 `UserNotificationListener` 能力。用测试证书签名的包在安装前需要管理员将随包的公钥证书导入本机「受信任的人」，然后用 `Add-AppxPackage -Path <MSIX路径>` 安装。从开始菜单打开罗汇，点「开启系统通知」完成系统授权。授权后采集 QQ、微信、学习通实际发出的 Windows 通知，按用户订阅的来源、类型和关键词筛选。应用内弹窗和未含正文的通知可用粘贴导入补充。

首次启用可读取仍在 Windows 通知中心里的通知。微信群的历史消息可从微信复制，选中罗汇左侧「微信」，点「粘贴导入」并填写群名。自动收录以 Windows 通知可见的标题和正文为准。

### Windows 学习通网页

点「连接课程平台」，选择学习通或国科大在线，在内嵌的官方页面完成登录。罗汇会尝试打开课程列表，逐门读取可识别的作业页，并收录可提交的作业。平台允许时使用扫码，校内账号可以通过官方 SEP 页面登录。窗口显示课程覆盖，遇到没有识别到的课程或作业页可用「同步当前作业页」补充。连接的课程作业直接入箱，通知和网页订阅继续按订阅规则筛选。登录会话保存在本机 WebView2 浏览器配置里，需安装 Microsoft Edge WebView2 运行时。

国科大在线的课程列表默认显示「全部」时，罗汇选择学校列出的最新学期。已选择学期时，罗汇按当前选项同步，并显示学期和实际检查的课程数。

作业扫描与覆盖提示参考 [国科大课程网站作业状态查询](https://github.com/weixiaonan1/ucas_course_check) 和 [国科大校园工作台](https://github.com/JiangLing-js/UCAS-Campus-Assistant) 的做法，由 [UCAS-on-Github](https://github.com/Littlefish12138/UCAS-on-Github) 索引发现。

Windows 收件箱、规则和模型设置保存在 `%LOCALAPPDATA%\Luohui`。模型密钥使用当前用户的 Windows DPAPI 加密保存，并绑定到所配置的模型接口地址。

### Windows 构建

在 Windows x64 安装 Windows SDK 和 JDK 21 或更新版本后，用 PowerShell 运行 `./windows/build.ps1 -Jdk <JDK目录>`。脚本会输出便携 ZIP 和 Windows 11 通知 MSIX。构建通知测试包时，可传入 `-SigningThumbprint <证书指纹>`，使用当前用户持有的 `CN=Luohui Development` 代码签名证书，并导出对应的公钥证书供测试安装。

## Android 体验

1. 首次打开罗汇，点「体验示例」查看学习通与 QQ 合并的作业。进入详情点「模拟收到延期」，查看截止时间和提醒是否一起更新。
2. 点「说一句，生成订阅」，输入「只收微信的报名通知，截止前两天提醒我」，核对并启用草案。也可以在设置里手动选来源和内容类型。
3. 点「开启采集」，在 Android 授权罗汇读取系统通知。QQ、微信和学习通发布匹配的新通知后，罗汇会收录通知里提供的文字。也可以从其他应用使用系统分享，或直接粘贴文字与链接。
4. 设置中的「允许罗汇发送提醒」用于授权截止和改期提醒。它与通知采集权限分开。

## Android 实现方式

| 节点 | 首版做法 |
| --- | --- |
| 采集 | 使用 Android `NotificationListenerService`，按已订阅的应用、类型和关键词筛选。静音群、隐藏正文、聊天历史和网页历史可通过分享或粘贴补充。 |
| 订阅 | 支持本地识别常见中文要求，也可以配置兼容 Chat Completions 的 HTTPS 服务。模型只收到用户输入的订阅要求和当前规则。程序校验草案，用户确认后生效。 |
| 归并 | SQLite 在一笔事务里保存事项和原文，用明确的课程及作业编号、相同链接或一致标题归并。能够匹配到已有事项且能提取新时间的改期消息才会自动更新截止。时间冲突显示待确认。 |
| 跳转 | 将真实 HTTPS 链接交给 Android 处理。目标应用注册了对应的 App Link 且系统允许时打开应用，否则由浏览器打开。示例使用学习通首页地址，具体作业页链接可从已采集通知或手动导入获得。 |
| 提醒 | 截止前用 Android 非精确闹钟安排本地通知，系统省电策略可能造成延迟。新截止时间会重新安排提醒。 |
| 配色 | 使用 AnuPpuccin 的 Claude 暖纸配色，包括纸色、主色和 H1–H6 色值。 |

聊天内容保存在本机。模型服务的 API Key 使用 Android Keystore 加密，应用备份关闭。

## Android 构建

使用 JDK 17 或兼容版本、Android SDK 35 和 Android SDK Build Tools。设备最低 Android 8.0。

```powershell
.\gradlew.bat assembleDebug
```

输出位于 `app/build/outputs/apk/debug/app-debug.apk`。已启用 USB 调试的设备也可用 ADB 安装。
