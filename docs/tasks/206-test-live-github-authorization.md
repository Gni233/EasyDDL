# 任务书 206 · 用 0.5.33 联调正式 GitHub 同步

## 联调范围

使用已发布的 Windows 0.5.33 中的同步代码和两份隔离空事项库。先核对 GitHub 返回的个人账号，再连接 `Gni233/qingsonghui-sync`。初始化只使用空的加密状态。仓库已有密文时，记录等待恢复密钥的状态。

## 当前证据

- GitHub 的公开接口确认正式 App 归属为 Gni233。注册权限包含仓库创建、内容读写和元数据读取。另一个 GitHub 连接对目标私库返回 404，该结果也可能来自访问权限。
- 0.5.33 已从官方设备授权接口取得验证码。联调程序正在独立资料目录轮询。内置浏览器访问授权页时连接被关闭，已提供在常用浏览器中完成确认的官方入口。
- 账号核对、首次加密写入、错误恢复密钥和第二份资料的恢复已接入联调程序。需等官方授权返回后逐项取得结果。联调程序使用 Windows 的本机加密凭据存储。

GitHub 随后通过了本轮设备授权，联调确认返回账号为 Gni233。仓库阶段返回访问权限不足。持同一授权进行只读核对，GitHub 返回的 App 安装数为 0，目标仓库接口返回 404。这个结果无法确认仓库是否存在。联调未绑定仓库，未创建恢复密钥，未完成加密写入。 [GitHub 设备授权说明](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app#using-the-device-flow-to-generate-a-user-access-token) · [GitHub App 安装说明](https://docs.github.com/en/apps/using-github-apps/installing-your-own-github-app)
