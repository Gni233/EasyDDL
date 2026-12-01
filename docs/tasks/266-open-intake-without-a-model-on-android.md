# 任务书 266 · 修正 Android 无模型汇入入口

安卓在打开「汇入」时会计算可选的范围建议。原实现即使没有任何建议数据，也会调用从 Android 14 才加入的 `Stream.toList()`。这会在缺少该方法的兼容环境中阻断输入框。0.5.47 改用早期 Android 支持的集合操作，并避免在初始化空草稿时依赖 Android 13 才加入的 `String.isBlank()`。 [Android Stream API](https://developer.android.com/reference/java/util/stream/Stream#toList())

Android 15 模拟器上分别检查 0.5.46 基准和 0.5.47 覆盖安装。新版无模型时可打开「汇入」并显示「本地处理」。用户设备的鸿蒙 4.2.0 实际环境待用此包再次确认。 [Android 0.5.47 APK](/C:/Users/20226/Downloads/qingsonghui-android-0.5.47.apk)
