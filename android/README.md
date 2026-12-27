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
│       ├── assets/inject.js   注入页面的桥接脚本（导出下载 + 原生定位接管）
│       ├── java/io/github/ctfrookie/trackmap/
│       │   ├── MainActivity.java      WebView 宿主、权限、注入
│       │   ├── SaveBridge.java        JS ↔ 原生的分片落盘桥
│       │   ├── LocationBus.java       服务 → 界面的定位事件总线
│       │   └── LocationService.java   前台服务，锁屏也能连续采点
│       └── res/                       图标（自适应 + 通知栏小图标）、strings
└── README.md
```

站点文件（`index.html` / `style.css` / `app.js` / `app.part1~4.js`）**不在这个分支里另存一份“自己另外维护”的副本**：`app/build.gradle` 里的 `syncWebAssets` 任务在构建时从仓库根目录复制进 `assets`，而根目录那份由 CI 先从 `main` 检出（见下方「更新站点内容」）。所以 `android/` 目录不能单独拷走构建，必须在完整仓库里。

## 定位是怎么通的（关键实现）

| 问题 | 做法 |
|---|---|
| `file://` 打开页面拿不到定位（不是安全上下文） | 用 `WebViewAssetLoader` 把 assets 以 `https://appassets.androidplatform.net/assets/index.html` 暴露，天然是 https 安全上下文 |
| WebView 的定位弹窗没人应答 | `WebChromeClient.onGeolocationPermissionsShowPrompt` 里先查系统权限，没有就 `requestPermissions`，回来后用 `callback.invoke(origin, true, true)` 回填。**被拒绝时不 retain**：记下 `wantTracking`，等用户去系统设置打开定位、App 回到前台时 `onResume` 重新走授权 → 起服务 → `__trackmapRetry()`，不用杀掉重进 |
| 轨迹关掉 App 就没了 | `setDomStorageEnabled(true)`，站点用 localStorage 存轨迹 |
| 站点里有 `target="_blank"` 的外链（GitHub 入口） | 页面加载完摘掉 `target`，点击时 `shouldOverrideUrlLoading` 交给系统浏览器 |
| 返回键直接退出 | `canGoBack()` 优先 `goBack()` |
| 锁屏 / 切后台后 JS 定时器被节流，轨迹断掉 | `LocationService` 前台服务（`foregroundServiceType="location"`）+ 原生 `LocationManager`，同时订阅 GPS 与 NETWORK，1 s / 0 m；采到的点经 `LocationBus` 回到界面，用 `evaluateJavascript` 调 `window.__trackmapPos(...)` 喂给页面。服务每 5 s 巡检一次 provider，中途关掉定位再打开不会静默失效 |
| `navigator.geolocation` 还是走 WebView 自己的实现 | `inject.js` 覆写 `watchPosition` / `clearWatch` / `getCurrentPosition`：第一个 watcher 出现时调 `AndroidBridge.startTracking()` 起服务，watcher 全清后 `stopTracking()` 停服务；原生不可用时自动退回浏览器实现 |
| WebView 里点「导出」没反应（`blob:` 下载被吞） | `inject.js` 同时拦 `HTMLAnchorElement.prototype.click`（页面是程序化 `a.click()`）和 `document` 捕获阶段点击；`blob:` 用 XHR 取回、`data:` 自行解码，按 192 KB 切片转 base64 → `AndroidBridge.beginSave/writeChunk/finishSave` 跨桥落盘 |

清单里声明了 `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_LOCATION`、`POST_NOTIFICATIONS`，并 `usesCleartextTraffic="false"`（底图与 CDN 全是 https）。

### 导出文件落在哪

- Android 10（API 29）及以上：写入公共「下载」目录（`MediaStore.Downloads`，`RELATIVE_PATH=DIRECTORY_DOWNLOADS`，`IS_PENDING` 两步提交），**不需要存储权限**，文件管理器 / 相册里直接能看到，保存完有 Toast 提示路径
- 失败或 Android 9 及以下：退回 App 私有目录 `Android/data/io.github.ctfrookie.trackmap/files/Download/`

## 定位权限与前台服务

- 首次进入页面请求定位时，`onGeolocationPermissionsShowPrompt` 触发系统权限弹窗；Android 13+ 同时申请通知权限（前台服务的常驻通知需要它）
- 权限授予后才启动前台服务，通知渠道 `tracking`（低重要性、静音）；拒绝则在页面 Toast 提示并回调定位错误
- 关键细节：**拒绝授权时不 `retain`**，而是记住 `wantTracking`；用户去系统设置打开定位、把 App 切回前台时，`onResume` 会重新申请授权并起服务，同时调 `__trackmapRetry()` 恢复记录——不用杀进程重进
- 服务侧每 5 s 巡检一次 provider 是否可用，记录途中手动关掉定位再打开，会自己接上
- 记录过程中通知栏常驻「正在记录轨迹」，方便随时确认服务在跑；App 被划掉或 `onDestroy` 时服务会停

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

`android` 分支上已带 `.github/workflows/android.yml`：推送到 `android` 分支（或手动 `workflow_dispatch`）就自动构建，产物在 Actions 页面的 **Artifacts → gps-track-map-apk**，同时包含 debug 与 release 两个 APK。工作流第一步会先从 `main` 检出站点文件（`index.html` / `style.css` / `app.js` / `app.part*.js`），所以分支里的旧副本不会影响出包结果。

## 安装与签名

- `release` 用的是 **debug 签名**（`signingConfig signingConfigs.debug`），只为了侧载方便，不能上架应用商店
- 要正式发布：生成自己的 keystore，把 `signingConfigs.release` 填上，或改用 `apksigner` 二次签名
- 侧载：手机开「允许安装未知来源应用」→ 直接装 APK；`debug` 包的 applicationId 带 `.debug` 后缀，可以和 `release` 版共存

## 更新站点内容

站点改动永远发生在 `main` 分支（`index.html` / `style.css` / `app.js` / `app.part1~4.js`）。同步到 App 只需要把 `main` 的站点文件检出到 `android` 分支的根目录，**不要 `git merge main`**（会把下载壳用不到的历史和冲突一起带进来）：

```bash
git switch android
git fetch --depth=1 origin main
git checkout origin/main -- index.html style.css app.js
git checkout origin/main -- 'app.part*.js'
cd android && gradle assembleDebug
```

`.github/workflows/android.yml` 里已经内置了这一步（「同步站点文件（以 main 为准）」），推送到 `android` 分支时 CI 会先检出 `main` 的站点文件再打包，所以这个分支不需要维护第二份副本。手动在本地构建时才需要自己执行上面几行。

不需要改任何 Java 代码，`syncWebAssets` 会把新的站点文件带进 APK。脚本是 `app.js` + `app.part1~4.js` 四段按序拼接执行，**四段必须同时同步**：只换 `app.js` 或漏一段，APK 里会显示「应用脚本加载失败」。

## 已知限制

- 前台服务保住了「采点不中断」，但点要回到页面里才写进 localStorage：**界面被系统杀掉时最后几秒的点可能丢**，重新打开 App 后继续记录（轨迹本身存在 localStorage 里，没丢）
- 部分国产 ROM（MIUI / EMUI / ColorOS）默认限制后台运行，需要手动给 App 开「自启动」「后台运行不受限」，否则锁屏久一点仍可能被冻结
- 定位精度取决于系统定位源（Wi-Fi/基站/GPS），室内第一次定位可能较慢
- 页面右上角的 GitHub 图标会跳系统浏览器；其余交互都在 App 内
- 导出画质：区域图到顶级别用 2× 数字放大（信息卡字号、轨迹线宽同步放大），手机上点开 PNG 放大看，标题与经纬度仍然清楚；想要更锐利的卫星图请选「Esri 影像（更清晰）」底图，它最高有真 z19 瓦片，高德影像只到 z18

## 应用图标

- 自适应图标：`res/drawable/ic_launcher_foreground.xml`（绿色轨迹折线 + 红起点 + 青终点）+ `values/colors.xml` 里的 `#0B0F18` 底色，`mipmap-anydpi-v26/` 下提供 `ic_launcher` / `ic_launcher_round`，并带 `monochrome`（Android 13+ 主题图标）
- Android 7.x（API 24–25）不支持自适应图标，回退到 `res/mipmap/ic_launcher.xml` 的深色圆形版本
- 通知栏小图标 `res/drawable/ic_stat_track.xml` 是纯白剪影（系统会强制染色，带颜色会显示成灰块）
