# GMS Free —— 通用「去 Google 依赖」LSPosed 模块

包名 `com.kxxy.gmsfree`。给任意勾选了作用域的 App 在运行时提供「无 GMS 设备」的行为，不改 APK、不改系统分区。

## 功能

1. **GMS 可用性降级**（`GoogleApiAvailability` / `GoogleApiAvailabilityLight` / `GooglePlayServicesUtil` / `GooglePlayServicesUtilLight` / `PlayServicesUtilLight`）
   - `isGooglePlayServicesAvailable(Context [...]` 返回 `1`（`ConnectionResult.SERVICE_MISSING`）
   - `isUserResolvableError(int)` 返回 `false`
   - 对 `ConnectionResult.isSuccess()` / `hasResolution()` 返回 `false`
2. **Firebase Messaging 打桩**（仅当 App 打包了 `com.google.firebase.messaging.FirebaseMessaging` 和 `com.google.android.gms.tasks.Tasks`）
   - `getToken()` / `deleteToken()` 返回失败的 `Task`
   - `subscribeToTopic()` / `unsubscribeFromTopic()` / `send()` 返回成功的空 `Task`
   - `isAutoInitEnabled()` 返回 `false`，`setAutoInitEnabled()` 空操作
3. **Google 遥测/控制域名拦截**（Java 层 `InetAddress.getByName` / `getAllByName`）
   - 命中 `googleapis.com`、`google.com`、`gstatic.com`、`firebaseio.com`、`app-measurement.com`、`crashlytics.com`、`doubleclick.net` 等后缀时抛 `UnknownHostException`
4. **Google Play License / Pairip 校验跳过**（仅当 App 打包了 `com.pairip.licensecheck.LicenseClient`）
   - `initializeLicenseCheck()` 直接返回，不再连接 Play 许可服务
   - `startErrorDialogActivity()` 被拦截，不弹「Check that Google Play is enabled…」错误页
   - 适用于用 Google Play 自动完整性保护（Pairip）加固、在本机 Play 不可用时拒绝启动的 App

每个 hook 都包在 try/catch 里；类不存在（App 没打包对应 SDK）就跳过。日志 TAG：`GMSFree:`，看 `/data/adb/lspd/log/verbose_*.log` 或 `logcat | grep GMSFree`。

## 安装

```sh
adb install -r dist/GMSFree.apk          # 或 su -c 'pm install -r .../GMSFree.apk'
```

装完后在 **LSPosed 模块页**启用 GMS Free，点「作用域」→ 勾选要批量处理的 App（可多选）→ 强制停止并重启这些 App。模块默认 scope 为空，不预勾选任何应用。

> 用 root 直接改 LSPosed 数据库加 scope 时，务必重启系统或通过 LSPosed Manager 修改；只重启 lspd 不会刷新 system_server 里缓存的 scope，模块不会注入。

## 构建

需要 JDK 8+、Android SDK 的 `android.jar` 和 build-tools（`d8` `aapt2` `zipalign` `apksigner`），以及 Xposed API 82 jar（`de.robv.android.xposed:api:82`，LSPosed 用）。`build.sh` 顶部的路径可用环境变量覆盖：

```sh
ENGINE=/path/to/engine \
XPOSED_API=/path/to/api-82.jar \
ANDROID_JAR=/path/to/android.jar \
sh build.sh
# 产物 build/GMSFree.apk（v2+v3 签名）
```

本机（PJZ110 / Android 16）的默认路径写在 `build.sh` 里，无需额外参数。

## 验证记录

- 2026-12-30，Roam `com.roam.app.android`（versionName 1.5.17h，versionCode 1938，Pairip 保护），Android 16 / LSPosed。
  - 原状：Play 被禁用时启动即弹 `Check that Google Play is enabled on your device...` 并退出。
  - 装上本模块（v2 版本，无 Pairip hook）：`GMSFree: active in com.roam.app.android` 有日志，但仍弹 LicenseActivity。
  - 加 Pairip hook 后：日志出现 `GMSFree: pairip: skip initializeLicenseCheck`，无 LicenseActivity、无崩溃，`MainActivity` 正常显示并稳定停留（约 30 秒后因任务被手动移除而退出，exit-info 记录 `REMOVE TASK`）。
  - 说明：后续封网环境下不再对该 App 做在线功能验证。

## 限制

- 这是**运行时打桩**，不是从 APK 里删除 Google SDK 字节码。若要做离线去依赖，需走 apktool 改 AndroidManifest/依赖的路线。
- 覆盖不到：原生层 DNS（Cronet/HTTP/3 自带解析）、直接 IP 连接、Binder 级 GMS 通信、硬编码要求 GMS 且没有降级分支的 App（这类 App 在真无 GMS 设备上本来也会崩，只能按 App 单独补 hook）。
- 拦截 `google.com` 等后缀会影响 App 内真正依赖 Google 的功能（Google 登录、地图、推送）；这正是「去依赖」的预期代价。
- 跳过 Pairip 只让许可校验不阻塞；如果 App 后续自行请求 Play 服务或校验服务器签名，仍可能失败，需要按 App 追加 hook。
