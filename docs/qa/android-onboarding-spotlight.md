# Android：首启聚焦验证

仅在空的、专门用于 QA 的无账号 AVD 中运行。需要已有 Windows Android SDK/AVD、Python 3.9+，以及本轮 debug APK；不要运行在日常手机、常用模拟器或已安装 EasyDDL 的镜像。使用现有 `Invoke-AndroidEmulatorQa.ps1`，不要用 `-PersistData`。脚本只在本轮新装的 EasyDDL 上清数据/强停/卸载；不进入课程登录、不授权通知、不真的添加桌面组件。测试字体会从 100% 改到 200%，结束后恢复原值。

从仓库根目录执行，先把示例路径改成 QA 专用路径；结果目录末级不得已存在：

```powershell
$qa = (Resolve-Path tools/android-onboarding-qa.py).Path
$apk = (Resolve-Path app/build/outputs/apk/debug/app-debug.apk).Path
$out = 'D:\EasyDDL-QA\onboarding-run-01'
& ./tools/Invoke-AndroidEmulatorQa.ps1 -SdkDirectory D:\Android\Sdk -AvdHome D:\Android\qa-avds `
    -AvdName EasyDDL_QA -LogDirectory D:\EasyDDL-QA -Test {
    param($adb, $serial)
    python $qa --adb $adb --serial $serial --apk $apk --out $out --interactive-anchor
    if ($LASTEXITCODE -ne 0) { throw "Onboarding QA failed (exit $LASTEXITCODE)" }
}
```

验证：
- **100% 字号、首次安装状态**：有欢迎、示例、跳过；点击跳过并重启，欢迎不再出现。
- **200% 字号、清空本轮 QA 应用数据**：欢迎按钮在截图范围内、不互相覆盖，点示例后现有本地示例可见，不能仍停在欢迎页。
- **200% 字号、重新打开使用引导**：点下一步到带聚焦的桌面组件提示；记录截图、同分辨率 XML 和按钮矩形。正常字号不强求按钮全宽，大字不强求横排。检查按钮标签可读、窗口仍聚焦原按钮、其他区域仍被遮罩。
- TalkBack 的聚焦代理可能报告整个遮罩的矩形，此时绝不按代理中心猜。终端会要求打开本轮 PNG，输入原按钮被照亮区域的中心像素；确认不是卡片按钮，并用这一次实际触摸打开「添加桌面卡片」窗口。记录点击像素与随后真实窗口。无人模式遇到全窗代理应明确失败，而不是假报通过。
- 文件是 QA 证据，每个阶段保存原 PNG、UI XML 和矩形 JSON。200% 字体的实际排版、遮罩边缘和外部可见性仍以 PNG 检视为准，JSON 不能证明像素视觉效果。
