# 实验室定时拍照助手

Android 原生 Kotlin / CameraX 应用。安装后离线运行，无后端，无 INTERNET 权限。最低 Android 8.0（API 26）。

## 使用

1. 首次打开授予相机权限。Android 8–9 还需要存储权限。
2. 输入实验编号和时间节点。无后缀数字表示分钟，带 s 表示秒，例如 `0, 3.5, 10.5, 14, 20s`。支持中文或英文逗号。节点按时间排序并去重。
3. 可用快速验证预设 `5s, 10s, 15s`，或添加 0 分钟基准照。
4. 选择水印和提前 20 秒声音提醒，按开始。小于 20 秒的节点跳过声音提醒。提示音为设备生成的短音。
5. 可暂停、继续、重置或手动补拍。暂停期间不计入运行时间。可切换摄像头，或开启黑屏遮罩降低亮度。
6. 照片保存至 `Pictures/LabTimerCamera/`。点击导出 CSV，日志保存至 `Download/LabTimerCamera/`。日志保存在应用私有存储中，包含失败记录。

计时使用 elapsedRealtime 单调时钟。实际拍摄受设备负载、相机曝光和写入速度影响。日志中的实际耗时为向 CameraX 发出拍摄请求时的运行时间，时间戳为请求时的本地时间。相机繁忙时请求会排队。水印和方向校正可能重新编码 JPEG，质量设为 100；无须旋转且关闭水印时直接保存相机文件。

实验期间保持应用在前台，勿锁屏或切到后台。应用会保持屏幕常亮，进入后台会暂停计时。黑屏遮罩可点击退出。建议先用快速预设在目标手机上验证拍摄和保存。

## GitHub 云端构建

1. 将本目录内容上传到自己的 GitHub 仓库，务必包含隐藏的 `.github/workflows/build-apk.yml`。可以使用 Git 提交并推送。
2. 推送会自动构建。也可在仓库网页 Actions → Build Android APK → Run workflow 手动运行。
3. 手动运行时默认勾选发布预发布版本。构建成功后，Release 中会出现可直接下载的 APK。私有仓库需要登录并有访问权限。
4. 打开成功的 Actions 运行记录，在 Artifacts 下载 lab-timer-debug，解压后取出 app-debug.apk。产物保留 14 天，具体受仓库策略限制。

工作流使用 Ubuntu、JDK 17、Gradle 8.7、AGP 8.5.2 和 Android SDK 34。工程默认不带 Gradle Wrapper，工作流会自动安装 Gradle。若以后加入完整且版本匹配的 Wrapper，工作流会使用它。依赖下载和构建需要网络，手机运行无需网络。

## 手机安装

- 手机浏览器登录 GitHub，打开 Releases 中的预发布版本，点击 APK 下载。
- 或在 Actions 的 Artifacts 下载压缩包，解压取出 APK。
- 也可在电脑下载后通过微信或 QQ 文件传输、USB 数据线复制到手机。
- 在手机文件管理器中打开 APK。按系统提示为浏览器或文件管理器开启“允许安装未知来源应用”，完成安装后可关闭该授权。
- 首次打开时授予相机权限。Android 8–9 还需授予存储权限。

调试版 APK 使用构建环境生成的调试签名。不同构建的签名可能不同，无法覆盖安装时需先备份数据并卸载旧版，或使用固定签名的正式发布流程。卸载会删除应用私有日志。

## 本地构建（可选）

需要 JDK 17、Android SDK 34、Build Tools 34.0.0 和 Gradle 8.7。配置 Android SDK 路径后执行 `gradle assembleDebug --no-daemon`。APK 位于 `app/build/outputs/apk/debug/`。
