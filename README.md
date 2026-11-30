# Android 有线网络 IP 配置工具（支持 Shizuku 免 Root / 系统签名 / Root 三引擎切换）

专为 Android 工控屏、开发板（RK3568 / RK3588 / 全志等）及未 Root 标准安卓设备设计的有线以太网（Ethernet）IP 管理工具，支持 **动态获取 (DHCP)** 与 **自定义静态 IP (Static)** 一键切换，并内置 **GitHub Actions 云端自动编译配置**。

## 三引擎权限自动适配（免 Root 首选 Shizuku）
1. **引擎 1：系统签名模式（重启持久化）**
   - 若固件使用设备 `platform` 密钥签名（取消 `AndroidManifest.xml` 中 `android:sharedUserId="android.uid.system"` 注释），直接调用系统 `EthernetManager` 写入网络配置并永久保存。
2. **引擎 2：Shizuku 无线调试授权模式（免 Root、免刷机、免改固件）**
   - 无需 Root！只需在设备上安装官方 **Shizuku** App 并通过「无线调试」或电脑 ADB 启动服务，在本应用顶部点击 **「授权 Shizuku」**，即可直接通过 `ShizukuBinderWrapper` 调用系统底层 `IEthernetManager`（`updateConfiguration` / `setConfiguration`）或 `shell` 权限修改有线网卡 IP 与 DHCP 模式。
3. **引擎 3：Root (`su`) 回退模式**
   - 若未安装 Shizuku 且未系统签名，自动降级为 Root 执行 `ip addr` / `ip route` / `ndc resolver` 命令。

## GitHub 云端编译步骤（无需安装 Android Studio）
1. 在 GitHub 上新建一个仓库（例如 `AndroidEthernetIP`）。
2. 将本压缩包解压后的所有文件（**注意包含隐藏文件夹 `.github`**）推送到仓库的 `main` 分支：
   ```bash
   git init
   git add .
   git commit -m "feat: add shizuku support for ethernet ip configurator"
   git branch -M main
   git remote add origin https://github.com/<你的用户名>/<仓库名>.git
   git push -u origin main
   ```
3. 打开 GitHub 仓库顶部的 **Actions** 标签页，等待 `Build Android Ethernet IP APK` 构建完成（约 1~2 分钟）。
4. 点开构建记录，在底部 **Artifacts** 下载 `EthernetIPConfig-Shizuku-APK`，解压即可得到可直接安装的 `app-debug.apk`。
