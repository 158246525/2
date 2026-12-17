# 在 GitHub Actions 上构建 Android APK

此项目不需要在个人电脑或 ChatGPT 执行环境预装 Android SDK。仓库工作流会在 GitHub-hosted Ubuntu runner 上安装 JDK 17、Android SDK Platform 35 / Build Tools 35.0.0 和 Gradle 8.9，然后运行单元测试与 `assembleDebug`。

## 使用

1. 将整个 `WordRecallAndroid` 目录（包括隐藏目录 `.github`）推送到你有 Actions 权限的 GitHub 仓库默认分支 `main` 或 `master`。
2. 打开仓库的 **Actions → Android APK build**。
3. 选择 **Run workflow**；也可以在修改 `app/` 或 Gradle 文件后自动触发。
4. 工作流成功后，在该次运行页面的 **Artifacts** 下载 `WordRecall-debug-apk`，其中包含 `app-debug.apk`。

## 重要限制

- 当前工作流构建的是可用于安装测试的 **debug APK**，不是正式发布签名包。
- 工作流会执行 `testDebugUnitTest` 和 `assembleDebug`；若 Kotlin / Android API 有编译问题，会在 Actions 日志中明确失败，不会假报成功。
- 本工作流只解决 Android 构建环境，不会凭空生成语音资源。当前音频资源清单仍有 7,028 个引用路径，实际音频文件为 0；因此即使 APK 编译成功，也不能视为已经具备完整离线真人语音。
- 该项目尚未完成真机息屏、锁屏、耳机和电话打断验收。
