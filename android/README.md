# 轨迹地图 · Android 客户端（android 分支）

把仓库里的静态站点装进一个原生 Android 壳：一个全屏 `WebView` + 定位权限接管。没有后端、没有原生地图 SDK，站点改完重新打包 APK 即可。

## 为什么用 WebView 壳而不是重写原生

- 站点本来就是纯前端单页，Android 里重写一遍等于维护两套逻辑
- 轨迹、标点、区域图导出、配置导入导出全部复用同一份代码，导出图片和手机端看到的一致
- 唯一必须原生做的事只有两件：**申请定位权限**、**给页面一个安全上下文**

## 目录

```
android/
├── settings.gradle
├── build.gradle               AGP 8.5.2（需 Gradle 8.7+ / JDK 17）
├── gradle.properties
├── app/
│   ├── build.gradle           构建前自动把仓库根目录的站点文件复制进 assets
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/io/github/ctfrookie/trackmap/MainActivity.java
│       └── res/values/strings.xml
└── README.md
```

站点文件（`index.html` / `style.css` / `app.js` / `app.part*.js`）**不在这个分支里另存一份**：`app/build.gradle` 里的 `syncWebAssets` 任务在构建时从仓库根目录复制进 `assets`。所以 `android/` 目录不能单独拷走构建，必须在完整仓库里。

## 定位是怎么通的（关键实现）

| 问题 | 做法 |
|---|---|
| `file://` 打开页面拿不到定位（不是安全上下文） | 用 `WebViewAssetLoader` 把 assets 以 `https://appassets.androidplatform.net/assets/index.html` 暴露，天然是 https 安全上下文 |
| WebView 的定位弹窗没人应答 | `WebChromeClient.onGeolocationPermissionsShowPrompt` 里先查系统权限，没有就 `requestPermissions`，回来后用 `callback.invoke(origin, true, true)` 回填（`retain=true` 记住决定） |
| 轨迹关掉 App 就没了 | `setDomStorageEnabled(true)`，站点用 localStorage 存轨迹 |
| 站点里有 `target="_blank"` 的外链（GitHub 入口） | 页面加载完摘掉 `target`，点击时 `shouldOverrideUrlLoading` 交给系统浏览器 |
| 返回键直接退出 | `canGoBack()` 优先 `goBack()` |

清单里声明了 `INTERNET`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`，并 `usesCleartextTraffic="false"`（底图与 CDN 全是 https）。

## 构建

### 方式一：Android Studio

1. `git switch android`
2. Android Studio → Open → 选仓库里的 `android/` 目录（不是仓库根目录）
3. 等 Gradle sync 完成 → Run ▶，或 Build → Build APK(s)

### 方式二：命令行（无 Android Studio）

需要 JDK 17 + Android SDK（platform 34、build-tools 34.0.0）+ Gradle 8.7+：

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=$HOME/android-sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH

# 只装这一次
sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"

git switch android
cd android
gradle assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
gradle assembleRelease      # 产物：app/build/outputs/apk/release/app-release.apk
```

仓库没有提交 `gradlew`（wrapper 的 jar 是二进制），所以命令行用系统 `gradle`；想用 wrapper 就在 `android/` 下自己跑一次 `gradle wrapper --gradle-version 8.7`。

### 方式三：GitHub Actions 自动出 APK

`android` 分支上已带 `.github/workflows/android.yml`：推送到 `android` 分支（或手动 `workflow_dispatch`）就自动构建，产物在 Actions 页面的 **Artifacts → gps-track-map-apk**，同时包含 debug 与 release 两个 APK。

## 安装与签名

- `release` 用的是 **debug 签名**（`signingConfig signingConfigs.debug`），只为了侧载方便，不能上架应用商店
- 要正式发布：生成自己的 keystore，把 `signingConfigs.release` 填上，或改用 `apksigner` 二次签名
- 侧载：手机开「允许安装未知来源应用」→ 直接装 APK；`debug` 包的 applicationId 带 `.debug` 后缀，可以和 `release` 版共存

## 更新站点内容

站点改动永远发生在 `main` 分支（单文件版、`gh/` 里的分片）。同步到 App：

```bash
git switch android
git merge main            # 或 git rebase main
cd android && gradle assembleDebug
```

不需要改任何 Java 代码，`syncWebAssets` 会把新的站点文件带进 APK。

## 已知限制

- **锁屏 / 切到后台后轨迹会断**：WebView 的 JS 定时器被系统节流，`watchPosition` 不再稳定回调。真要后台连续记录，得加前台服务（`FOREGROUND_SERVICE_LOCATION`）+ 原生 `LocationManager`/`FusedLocationProvider` 采点再喂给页面，这一版没做
- 定位精度取决于系统定位源（Wi-Fi/基站/GPS），室内第一次定位可能较慢
- 页面右上角的 GitHub 图标会跳系统浏览器；其余交互都在 App 内
- 没有做深色状态栏沉浸、应用图标等视觉打磨，默认用系统图标
