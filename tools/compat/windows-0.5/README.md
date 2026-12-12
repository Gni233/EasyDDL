# Windows 0.5 兼容性对照

这里保存迁移前的 Java 客户端、原生桥接代码和托盘进程，供核对旧格式、提醒和同步行为时使用。Windows 0.6 的入口在 [windows/rust](../../../windows/rust)，桌面程序和安装包均不引用本目录。

[Test-Java.ps1](../../Test-Java.ps1) 继续运行 Java 回归测试。新版的兼容性测试直接读取 [0.5.173 生成的脱敏数据](../../../windows/rust/compat/tests/java173)，可在没有 JDK 的 Windows 环境运行。
