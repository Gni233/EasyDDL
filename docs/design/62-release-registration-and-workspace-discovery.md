# 设计书 62 · 正式注册与仓库找回

覆盖第 123 步「找回改名后的 GitHub 同步仓库」和第 124 步「接入正式 GitHub App」。

## 仓库名称可以改变

新设备登录后，从 GitHub 分页查找当前个人账号拥有且有权限查看的仓库。唯一候选须通过所有者、私密状态和工作区校验。已连接过的设备以原有仓库 ID 为准，重新连接成功时保存当前仓库名。仓库列表无法核对时保留本机状态，待用户再次连接。若扫描完整且没有旧仓库，第一次启用同步会建立专用私有仓库。[GitHub 仓库列表接口](https://docs.github.com/en/rest/repos/repos#list-repositories-for-the-authenticated-user)

## 发布构建只需要公开标识

Qingsonghui Sync 由 `Gni233` 注册，允许其他用户安装。开启设备流程与短期用户令牌，仅请求仓库创建和内容读写。GitHub 自动附带只读元数据。临时使用发布者的 GitHub 个人主页作为应用主页。两个平台从同一份文件读取公开 Client ID 与 App 短名，用户在 GitHub 完成安装和授权。[Qingsonghui Sync](https://github.com/apps/qingsonghui-sync) · [GitHub App 注册](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)

## 真机验收分两步

先用正式 Client ID 验证 GitHub 是否签发设备验证码。再由测试用户在官方页面授权应用，用隔离事项核对首次私有建仓、另一台设备恢复、修改写回及断开。GitHub App 的注册和用户安装是独立操作，各设备的恢复密钥通过应用交接。
