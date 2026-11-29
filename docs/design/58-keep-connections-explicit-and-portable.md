# 设计书 58 · 明确来源范围与跨设备同步

覆盖第 115 步「明确课程平台后直接登录」和第 116 步「后台检查沿用选定的课程平台」。

## 用户选的来源决定后台做什么

明确选定平台后直接进入登录。需要选择平台、改变原有范围或确认复杂条件时才展示对应操作。登录记录、汇入范围和检查结果分别记载。一个平台登录成功或留下有效会话，不能代替对汇入范围的选择。旧设置第一次遇到明确选择时保存新的平台范围，以后追加平台时各自延续检查进度。

## GitHub 私有仓库同步方案

在「设置 → 跨设备同步」开启。用户在系统浏览器授权轻松汇的 GitHub App，轻松汇用用户授权在个人账号建立专用私有仓库。GitHub App 申请 Repository creation 和同步文件所需的 Contents 权限，用户可以把仓库访问限定在所需范围，应用创建的仓库会自动授予访问。绑定时保存账号与仓库的数字 ID，二次登录重用同一仓库，遇到同名的其他仓库先核对身份。[GitHub App 权限](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app) · [创建仓库接口](https://docs.github.com/en/rest/repos/repos#create-a-repository-for-the-authenticated-user)

浏览器授权采用 PKCE。用于交换或续期令牌的 GitHub App 密钥放在独立授权服务，设备令牌使用系统凭据存储。仓库数据在本机加密，首台设备提供配对或恢复密钥，其他设备用同一账号授权并解锁。首版同步事项、截止时间、处理状态和用户规则。聊天原文、模型密钥、课程和聊天登录会话默认留在本机。[GitHub App 授权](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app) · [GitHub App 安全实践](https://docs.github.com/en/apps/creating-github-apps/about-creating-github-apps/best-practices-for-creating-a-github-app)

Windows 和 Android 共用数据格式与合并逻辑。事项用跨设备稳定标识，各字段保留版本，删除保留标记。离线时继续处理本地事项，联网后合并变动。更新仓库文件时校验内容的 SHA，遇到同时修改就拉取、合并后再写。先验收两台设备同时编辑、断网重连、登录其他账号和恢复密钥失效，再接入真实仓库。[仓库内容接口](https://docs.github.com/en/rest/repos/contents#create-or-update-file-contents)
