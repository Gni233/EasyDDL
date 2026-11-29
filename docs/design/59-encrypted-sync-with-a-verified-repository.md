# 设计书 59 · 加密状态与可验证的同步仓库

覆盖第 117 步「跨设备同步的加密数据与合并」和第 118 步「GitHub 私有同步仓库」。

## 事项仍由每台设备处理

同步状态保存事项标题、截止日期、处理状态、提醒和用户规则。多个字段独立合并，处理状态可与另一台设备修改的截止时间一起保留。同步标识与本机数据库编号分开。删除保留标记，使已经同步的删除在另一台设备离线期间仍然有效。原文、提交入口的登录参数和服务凭据按本机证据保留。

## 到达仓库之前验证账号与数据

浏览器处理 GitHub 授权。程序核对个人账号、私有仓库和工作区的身份后才开始交换，并记录不可随用户名或仓库名变化的数字 ID。仓库保存由设备加密的数据。第一次建仓遇到并发请求时回读已建成的仓库，重连沿用原绑定，仓库的实际权限或可见性变化时提示处理。[GitHub App 安全实践](https://docs.github.com/en/apps/creating-github-apps/about-creating-github-apps/best-practices-for-creating-a-github-app) · [GitHub 建仓接口](https://docs.github.com/en/rest/repos/repos#create-a-repository-for-the-authenticated-user)

## 版本冲突在后台收敛

读取文件后携带其 SHA 更新。冲突触发重新拉取和合并，状态相同时省去写入。工作区标识也用于密文验证。应用安装后第一次连接才建仓，账号改变时先重新确认身份。[仓库内容接口](https://docs.github.com/en/rest/repos/contents#create-or-update-file-contents)

## 事项库接入和正式授权验收

本机保存事项编号与同步标识的映射。应用来自另一设备的修改时，仅更新同步过的字段并保留当地的原文、原有提交入口和来源身份。应用在网络请求返回后再次核对本机版本，把期间的改动带入合并。用户授权前只在本机记录预览。正式验收覆盖 Windows 和 Android 的真实事项、断网编辑、重新连接及同一作业不同来源归并，使用专用测试账号验证 GitHub App 的建仓和访问权限。
