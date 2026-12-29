# EasyDDL

**把散落在微信、QQ、课程平台和网页里的作业 DDL，汇总到桌面卡片和系统通知里。**

EasyDDL 是一款面向学生的作业截止日期（DDL）工具。平时在 **Windows 桌面卡片或 Android 桌面小组件** 上看最近要交什么，截止前收到系统提醒。需要看题、核对原文或处理作业时，再打开对应事项。

| Windows 桌面卡片 | Android 桌面小组件 |
| :---: | :---: |
| <img src="docs/images/easyddl-windows-widget.png" width="360" alt="Windows 最近DDL卡片，显示三项作业及各自的截止时间"> | <img src="docs/images/easyddl-android-widgets.png" width="230" alt="Android 桌面小组件的倒计时、最近一项和截止列表三种样式"> |

*截图使用演示数据。*

## 应用主要在卡片与通知里运行

- **Windows 桌面卡片**显示最近三项 DDL。点标题看摘要，支持在线作答的作业可点右侧箭头进入作答。在「设置 → 最近 DDL 桌面卡片」开启卡片，拖动卡片标题调整位置。
- **Android 小组件**可选「倒计时」「最近一项」和「截止列表」。拉高列表能看到更多作业，也能上下滑动。
- **系统通知**在截止前提醒你。查看卡片或通知不会自动把作业标成已处理。
- **Windows 托盘**在关闭主窗口后继续管理卡片、提醒和定时检查。再次打开快捷方式会回到原窗口。要停止后台运行，请从托盘菜单退出。

<details>
<summary>查看 Windows 主窗口</summary>

![EasyDDL Windows 主窗口，时间轴、作业正文和作答区同时可见](docs/images/easyddl-windows.png)

*主窗口用于设置来源和查看详情；日常主要在桌面卡片与系统通知里运行。*

</details>

## 下载

**当前版本：0.6.2。** 本次为可靠性修复，详细变更见 [版本记录](CHANGELOG.md)。

打开 [最新正式版](https://github.com/Gni233/EasyDDL/releases/latest) 选择安装包。Windows 日常使用推荐 EXE 安装版，Android 下载 APK。

| 文件 | 适用场景 |
| --- | --- |
| `easyddl-win-setup-x64-版本号.exe` | Windows x64，双击为当前账号安装，可从开始菜单打开 |
| `easyddl-win-x64-版本号.zip` | Windows x64，解压后打开 EasyDDL |
| `easyddl-android-版本号.apk` | Android 8.0 及以上 |
| `easyddl-win-notifications-x64-版本号.msix` | Windows 11 x64，使用系统通知收集时选这个版本，并同时下载随附的公钥证书 |

**从 Windows 0.5.x 升级**

先从托盘退出旧版。便携版用户请直接运行新版 EXE 安装包，或把新版 ZIP 解压到新目录，旧版便携更新器无法识别新的目录结构。原有数据保留在本机。若旧版设置过开机启动，请在新版设置里重新确认启动路径。

## 为什么用它

- **不用打开应用**：日常看桌面卡片、收到系统通知即可。
- **一处汇总**：微信、QQ、课程平台、网页公告、日历和手动导入，统一进同一份 DDL。
- **有据可查**：每一条事项都保留来源原文，截止时间能说明依据。
- **自动归并**：同一条作业被转发到多个群，或平台与群消息同时出现时，合并为一个事项。
- **到点提醒**：支持默认提醒、按类别或来源自定义提醒，改期后自动重排。
- **本地优先**：数据默认留在本机，跨设备同步走加密的私有仓库。

## 支持的来源

| 来源 | Windows | Android |
| --- | --- | --- |
| 系统通知 | 支持（Windows 11 通知版） | 支持（通知读取权限） |
| QQ | 系统通知 + 群聊历史补收（UI 自动化） | 系统通知 |
| 微信 | 系统通知 + 群聊历史补收（前台窗口 + 屏幕 OCR + 剪贴板） | 系统通知 |
| 课程平台 | 应用内登录国科大在线，读取作业与提交状态 | 同左 |
| 公开网页 | HTTPS RSS / Atom / 带日期的公告列表 | 同左 |
| 日历 | HTTPS iCalendar | 同左 |
| 手动导入 | 粘贴文字或链接、系统分享 | 同左 |

## 工作方式与边界

Windows 11 通知版和 Android 可以从系统通知收录 QQ、微信消息。Android 只能补读系统仍保留的通知。Windows 各版本都支持手动补收聊天历史，首次作业补收最多回看四个月。普通 EXE 和 ZIP 也能发出截止提醒。

来源页显示最近检查、实际覆盖范围和待确认信息。课程平台在应用内登录后检查，公开来源使用网页、订阅源或日历。

> 微信补查依赖前台窗口、OCR 和剪贴板，可能漏读；QQ 补查使用 UI 自动化。补查会短暂把客户端切到前台，覆盖范围取决于可见的搜索结果。

## 快速开始

<details>
<summary>第一次打开 EasyDDL</summary>

| Windows 浅色 | Android 浅色 |
| :---: | :---: |
| <img src="docs/images/easyddl-guide-windows.png" width="540" alt="Windows 首次引导，中央可连接国科大在线或先看示例"> | <img src="docs/images/easyddl-guide-android.png" width="160" alt="安卓首次引导，也可以从右下角跳过"> |

不用登录就能试用。点「先看示例」，打开「多元函数微分」，看看两条群通知如何合成一份作业。Windows 可点「模拟截止时间变更」，Android 可点「模拟收到延期」，让这份作业移到新的截止日。示例不会发出系统提醒。你可以在设置里单独清除示例，也可以重新打开「使用引导」。

</details>

### Windows

1. 双击 Windows x64 EXE 安装包，可从开始菜单打开 EasyDDL。也可以完整解压便携 ZIP，再打开 `EasyDDL.exe`。课程登录和作答使用 Microsoft Edge WebView2 运行时。
2. 首次打开，点「连接国科大在线」登录。也可以点「先看示例」体验时间轴，或「跳过引导」稍后再连。
3. 想收集群聊作业，在「汇入」里设置 QQ / 微信范围，或到「来源」选中 QQ 或微信，确认范围后补收聊天历史。
4. 在「设置 → 最近 DDL 桌面卡片」打开卡片。系统托盘可用时，关闭主窗口后卡片和提醒继续运行。
5. 若要自动收集 QQ、微信的系统通知，使用 Windows 11 通知版 MSIX，从开始菜单打开 EasyDDL，再授权通知访问。想要开机启动，可以在普通版设置里开启「登录 Windows 时后台启动」。

> Windows 安装包使用开发证书，系统可能提示发布者不受信任。只有通知版 MSIX 需要管理员把随包公钥证书导入「受信任的人」。普通 EXE 和 ZIP 不需要安装证书。

### Android

1. 安装 APK，点「连接国科大在线」或「先看示例」。也可以在设置里重新打开使用引导。
2. 需要接收群消息时，按汇入提示授权通知访问。截止提醒使用独立的通知发送权限。
3. 在「汇入」里设置来源和范围，或连接课程平台。
4. 首次连接课程平台并回到应用后，浮窗会推荐添加桌面卡片。也可以长按桌面，从小组件中选择 EasyDDL。

最低支持 Android 8.0。

## 日常使用

### 汇入：用一句话设置范围

在「汇入」里直接说：

- 「汇入国科大在线、微信和 QQ 本学期所有作业通知」
- 「只收微信的报名通知，截止前两天提醒我」
- 「QQ 群『课程群』的作业和微信群『活动组』的报名，排除转发」
- 「所有作业标题采用『学科:章次/内容』，提前 24 小时和 2 小时提醒」

应用会先给出范围预览，确认后才持续汇入。规则也可以手动编辑。

### 查询与追问

- 「这周还有哪些 QQ 作业？」
- 「国科大在线还有什么过期作业？」
- 「刚才那条什么时候截止？」
- 「第二条从哪来的？它提交了吗？」

常见查询在本机完成；较复杂的说法可以由已配置的模型理解。追问会沿用上一件事项，24 小时内重开应用仍可继续。

### 截止、改期与提醒

- 平台给出的截止时间优先；群通知里的「周五前提交」「本周三晚上八点半」也会被识别。
- 已归并的作业收到明确延期时，会更新为新时间；旧的平台值不会把时间改回去。
- 只有日期没有时刻时，事项归到当天并标注「时刻待确认」，提醒以完整时刻为准。
- 可在详情里「校正截止时间」，或直接说「把刚才那条改到明晚十点」「恢复来源时间」。
- Windows 桌面卡片显示最近三项；点事项打开详情。卡片和通知不直接修改处理状态；需要标记已处理或恢复待办时，在主窗口里操作。

### 来源与覆盖

在「汇入」里发「看看汇入状态」，可以直接查看哪些来源正常、哪些还要登录或授权。「来源」页能进一步核对每个来源最近检查的时间、实际覆盖范围和待确认数量。

## 可选：接入大模型

EasyDDL 不需要模型也能使用：本地规则、手动导入、卡片、通知和同步都可以工作。

配置模型后，可以用更自然的说法设置范围、查询事项、修改截止和生成规则。支持兼容 Chat Completions 的 HTTPS 服务。Windows 另外支持本机回环 HTTP。

1. 打开「配置模型」，填写地址、模型名和密钥。
2. 点「测试连接」，确认能读到 JSON。
3. 保存后即可在「汇入」里使用。

主动使用模型时，应用会向你配置的服务发送指令和处理所需的上下文。常规汇入按本机规则运行，学习通知样式时只发送匿名样式。

在「汇入」启用 Agent 后，可以用自然语言提出页面布局和配色调整，预览后再应用。Windows 重新打开应用后生效，Android 确认后即时生效。

Windows Agent 还可以根据你的要求读取事项摘要和来源覆盖状态，并提出截止时间、处理状态或提醒的变更。变更和群聊补收沿用应用内的确认流程。

## 隐私与数据

- 聊天原文、事项和规则默认保存在本机。
- Windows 模型密钥使用当前用户的 DPAPI 加密，并绑定所配置的接口地址。
- Android 模型密钥使用 Keystore 加密，应用备份关闭。
- 跨设备同步通过 GitHub 私有仓库 `EasyDDL-sync` 加密传输，设备之间用恢复密钥配对。
- EasyDDL 不读取你的账号密码，不破解通信协议，也不解密聊天数据库。

Windows 数据目录：`%LOCALAPPDATA%\EasyDdl`。

## 常见问题

**需要一直开着主窗口吗？**
不需要。系统托盘可用时，关闭主窗口会转入托盘，桌面卡片、提醒和同步继续运行。要停止后台服务，从托盘菜单选择「退出 EasyDDL（停止卡片和提醒）」。

**为什么关窗后还有 EasyDDL 进程？**
Windows 0.6 起，`EasyDDL.exe` 负责主窗口、托盘、卡片和提醒。关窗后会释放主窗口绘图资源。读取课程网页、补查聊天历史或监听通知时，可能还会看到 `EasyDDLBridge.exe` 和 WebView2 进程。

**为什么微信补查要把窗口切到前台？**
因为个人微信没有给第三方读取普通群的官方接口。EasyDDL 选择在 UI 层模拟用户操作，而不是破解协议或解密本地数据库。

**为什么有时会漏消息？**
客户端没打开、没登录、窗口不可见、消息不在搜索结果里，或 OCR 识别失败，都会导致漏收。来源页会显示覆盖状态；已清除的消息可以手动粘贴导入。

**必须连接大模型吗？**
不需要。模型是可选的，用于更自然的指令和更复杂的规则；核心功能都有本地路径。

**数据会上传吗？**
默认保存在本机。主动使用模型时，相关指令和上下文会发送到所配置的服务。使用跨设备同步时，事项和规则加密后再写入私有仓库。

## 构建

### Windows

Windows 主程序和辅助程序均用 Rust 编写，课程网页交互使用 WebView2 与内置脚本。构建需要 Windows x64、Windows SDK、Visual Studio x64 C++ 生成工具和 Rust stable 的 x86_64-pc-windows-msvc 工具链。

```powershell
cargo test --workspace --locked --manifest-path windows/rust/Cargo.toml
./windows/build.ps1
```

脚本输出便携 ZIP 和 Windows 11 通知 MSIX。安装通知测试包前需导入随包公钥证书。

传入 `-InnoSetupCompiler <ISCC.exe 路径>` 可同时生成 `easyddl-win-setup-x64-版本号.exe`。如需随包提供简体中文安装界面，可传入 `-InnoSetupChineseMessages <ChineseSimplified.isl 路径>`。

正式版使用 `-Release` 构建。编译器可通过 `-InnoSetupCompiler`、`EASYDDL_INNO_SETUP_COMPILER` 或 PATH 提供，通过 `-SigningThumbprint` 指定签名证书。

```powershell
./windows/build.ps1 -Release -InnoSetupCompiler <ISCC.exe路径> -SigningThumbprint <证书指纹>
```

每次 Windows 正式发布都上传 EXE 安装版、便携 ZIP、通知版 MSIX 和证书，并将 EXE 一并写入发布页的 `SHA256SUMS.txt`。

### Android

需要 JDK 21、Android SDK 35：

```powershell
.\app\build.ps1
```

设置 `ANDROID_HOME`，或用 `-AndroidSdk` 指定 SDK。产物在 `out/android/packages`。

发布 APK 时可传入 `-SigningKeyStore` 与 `-SigningKeyAlias`，并通过环境变量 `EASYDDL_ANDROID_KEYSTORE_PASSWORD` 提供签名库密码。签名项使用独立密码时，还需设置 `EASYDDL_ANDROID_KEY_PASSWORD`。

### 测试

```powershell
cargo test --workspace --locked --manifest-path windows/rust/Cargo.toml
./tools/Test-WindowsPackaging.ps1
./tools/Test-Java.ps1 -Jdk <JDK目录>
```

Java 测试覆盖 Android 共用核心和 `tools/compat/windows-0.5` 中的旧版兼容性对照。Windows 安装包不包含 Java 运行时。

## 说明

EasyDDL 是非商业的学生工具。QQ、微信、学习通、国科大在线等名称归各自所有者所有，本项目与它们没有隶属关系。

作业扫描与覆盖提示参考了 [国科大课程网站作业状态查询](https://github.com/weixiaonan1/ucas_course_check)、[国科大校园工作台](https://github.com/JiangLing-js/UCAS-Campus-Assistant) 等公开项目的做法，由 [UCAS-on-Github](https://github.com/Littlefish12138/UCAS-on-Github) 索引发现。
