# 轨迹地图 · GPS Track Map

浏览器端运行的 GPS 轨迹记录 + 卫星区域图导出工具。纯静态单页应用，不需要后端、不需要构建，可用官方 nginx 镜像或本仓库的 Dockerfile 一键部署。

开源地址：<https://github.com/ctfrookie/gps-track-map> —— 页面右上角的 GitHub 图标、设置页「关于 / 开源」卡片都会跳到这个仓库。

> **安卓 App**：切到 `android` 分支，里面是一个 WebView 壳（定位权限接管 + 安全上下文 + 前台服务），推送即由 GitHub Actions 自动出 APK，构建与限制见 `android/README.md`。
> 两个分支的站点脚本（`app.js` 与 `app.part1~4.js`）保持同一份内容；`android` 分支的 Actions 会先从 `main` 检出这些文件再打包，避免副本脱节导致 APK 里跑旧页面。本地在 `android` 分支直接构建时，先执行：
>
> ```bash
> git fetch --depth=1 origin main
> git checkout origin/main -- index.html style.css app.js app.part1*.js
> cd android && gradle assembleRelease
> ```

> 部署默认只监听 `127.0.0.1`：**要给别人访问必须套一层 HTTPS 反向代理**，否则浏览器不给定位权限（详见「反向代理与 HTTPS」）。

## 功能

**轨迹记录**
- 手机/笔记本浏览器直接调用 `watchPosition` 实时记录，边跑边看轨迹
- 自动过滤低精度点（>80 m）、静止漂移（移动阈值随精度自适应）、异常跳点（>90 km/h）
- 轨迹本地保存（localStorage），支持重命名 / 隐藏 / 删除
- 统计面板：距离、时长、配速、最高速、爬升、点数、每公里配速条
- 速度着色（6 档）、公里刻度标记、起点/终点标注
- 可一键「全部隐藏 / 全部显示」所有轨迹（只影响显示，不删数据）
- 轨迹图导出 1600×1200 PNG（底图 + 光晕主线 + 公里刻度 + 信息卡 + 比例尺）

**区域地图（框选导出高分辨率卫星图）**
- 选区两种形状：**矩形**（按钮调大小，可手动输入中心经纬度与宽高）与**多边形**（拖动顶点、逐点绘制、粘贴经纬度批量导入）
- 细节级别：标准 / 高清 / 超清，按目标像素宽自动选缩放级别并限制瓦片数量
- 可叠加轨迹、边框图例、比例尺、指北针、经纬度网格、影像优化（饱和度 / 对比度）
- 多边形外背景可选透明 / 白色 / 深色；瓦片缺失自动重试与降级
- 画质：小范围选区不再压缩字号与线宽（下限 1.15×），到顶的级别用 2× 数字放大并补对比度；导出信息卡标题 / 经纬度 / 时间字号随图幅缩放，手机上放大看也清楚
- 空白瓦片判定按亮度标准差（32×32 缩样），浅色矢量图不会被误判成空白而降级掉分辨率
- **图名可自定义**，直接印在导出的信息卡上

**地图标点**
- 在地图上点一下即可添加标记并命名（楼栋、机柜、井盖……）
- 标记可改名、删除、点击列表定位
- 导出的区域图会带上标记针与名称标签，标签位置与地图上一致（针尖下方）
- 标记列表默认收起：超过 3 个时显示前 4 行 + 渐变遮罩，右上角「展开全部 N / 收起」切换，展开后最高 320 px 内部滚动，标点再多也不会把设置页撑长

**配置导出 / 导入**
- 一键把底图、显示开关、区域图名、选区参数（矩形尺寸 / 多边形顶点 / 中心点）和全部标记存成一个 JSON
- 换设备、换浏览器、或是清掉 localStorage 之后，导入这个文件就能还原，不用重新点一遍
- 导入前先列出文件里有什么；标记可选「保留现有并追加」或「覆盖现有」
- 坐标统一按 WGS-84 存，高德底图下导出→导入不会偏移；轨迹不进配置（体积大，用 GPX / GeoJSON 单独导出）

**部署与提示**
- Docker 镜像默认只监听 `127.0.0.1`，不直接对外暴露，外部访问统一走 HTTPS 反向代理
- 用 http 打开时，页面顶部会出现黄色提示条；点「开始记录 / 定位」也会先说明原因，而不是让浏览器抛「权限被拒绝」
- 界面内带开源地址入口（顶栏图标 + 设置页「关于 / 开源」卡片），并实时显示当前访问方式（`https · 可定位` / `http · 不可定位`）

**坐标与底图**
- 五种底图：高德矢量 / 高德影像 / **Esri 影像（更清晰，最高 z19）** / OpenStreetMap / 纯轨迹
- 高德底图为 GCJ-02，轨迹与标记按 WGS-84 存储，显示时自动纠偏（`wgs2gcj` 正解 + 迭代反解），导出与分享不会出现偏移
- 轨迹格式：导入 / 导出 GPX / GeoJSON / CSV

## 目录

```
index.html          页面结构（引入 Leaflet CDN、style.css、app.js）
style.css           样式
app.js              加载器：fetch 四段分片后拼成一个 IIFE 执行
app.part1~4.js      应用逻辑分片（压缩构建产物，合计约 62 KB）
Dockerfile          静态镜像构建（nginx:alpine + 本仓库静态文件）
docker/nginx.conf   站点配置（gzip、缓存策略、安全头、/healthz）
docker-compose.yml  一键编排（端口、健康检查、只读根文件系统）
.dockerignore       构建上下文裁剪
```

> `app.js` 之所以拆成四段，是因为应用逻辑是单行 62 KB 的压缩产物，分片便于在网页端按序加载与逐文件校验；改版时**四段必须同批提交**，只更新 `app.js` 而漏段会让页面加载失败。
> 因为用了 `fetch`，**必须通过 http(s) 打开**（Docker / nginx / 本机静态服务都行），直接双击 `file://` 会因跳域限制失败；仓库未开启 GitHub Pages（`ctfrookie.github.io/gps-track-map` 返回 404），线上请走 Docker + 反向代理。
> 开源入口与「非 HTTPS 提示」这层 UI 直接内联在 `index.html` 里（一小段 `<style>` + `<script>`），不额外增加文件，也不动 `style.css` / `app.part*.js`。

## Docker 部署

镜像只做一件事：用 nginx 把仓库根目录的静态文件（`index.html` / `style.css` / `app.js` / `app.part1~4.js`）发出去，没有后端、没有构建产物拷贝。

### 方式一：docker compose（推荐）

```bash
git clone https://github.com/ctfrookie/gps-track-map.git
cd gps-track-map
docker compose up -d --build
```

容器只把端口绑在 `127.0.0.1` 上，所以本机直接访问 `http://127.0.0.1:8080/`（`localhost` 属于安全上下文，定位可用）；**其它设备请走反向代理**，见下方「反向代理与 HTTPS」。改端口用环境变量：

```bash
TRACKMAP_PORT=9080 docker compose up -d --build
```

常用运维命令：

```bash
docker compose ps               # 含 healthy 状态
docker compose logs -f          # 访问日志
docker compose down             # 停止并移除容器
docker compose up -d --build    # 更新代码后重建
```

> 构建报 `failed to compute cache key: "/gh": not found`（或日志里出现 `COPY gh/ …`）说明本地是旧代码：早期版本把站点文件放在 `gh/` 目录，现在已移到仓库根目录。`git pull` 后重新 `docker compose up -d --build` 即可，不用改 Dockerfile。

### 方式二：docker 单命令

```bash
docker build -t gps-track-map .
docker run -d --name gps-track-map -p 127.0.0.1:8080:80 --restart unless-stopped gps-track-map
curl -s http://127.0.0.1:8080/healthz   # 探活，返回 ok
```

### 方式三：不构建镜像，直接挂单文件版

单文件版（`轨迹地图.html`，Leaflet 已内联、无需 fetch）可以直接覆盖进官方 nginx 镜像的入口页：

```bash
docker run -d --name track-map -p 127.0.0.1:8080:80 --restart unless-stopped \
  -v "$PWD/轨迹地图.html:/usr/share/nginx/html/index.html:ro" \
  nginx:1.27-alpine
```

适合内网离线环境：只需要一个 HTML 文件，不必克隆仓库。（这个单文件不在仓库里，需要从本地或发布页拿到。）

### 反向代理与 HTTPS（重要）

浏览器只在**安全上下文**（HTTPS，或 `localhost` / `127.0.0.1`）下才授予定位权限。这也是 compose 默认只绑定 `127.0.0.1` 的原因：容器本身不对外，外面套一层带证书的反代，就同时拿到「安全上下文」和「可远程访问」。

用 `http://内网IP:8080` 打开时，地图浏览、区域图导出、标点都正常，但「定位 / 记录轨迹」会被浏览器拒绝——此时页面顶部会出现黄色提示条，点「开始记录」也会弹出说明，设置页会显示 `http · 不可定位`。

**Caddy（自动签证书，最省事）**

```caddyfile
map.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

**Nginx + 已有证书**

```nginx
server {
    listen 443 ssl http2;
    server_name map.example.com;

    ssl_certificate     /etc/nginx/certs/map.example.com.pem;
    ssl_certificate_key /etc/nginx/certs/map.example.com.key;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

也可以直接用 Nginx Proxy Manager / Traefik 面板加一条反代规则。手机要记录轨迹时，用 `https://map.example.com` 打开，定位就能正常授权。

### 镜像特性

- 基础镜像 `nginx:1.27-alpine`，镜像约 20 MB，首屏传输约 22 KB
- 整站 gzip：四段分片 JS 从 62 KB 压到约 26 KB
- 缓存策略：入口页 `no-cache`（升级后刷新即生效），`*.js` / `*.css` `max-age=600`
- `server_tokens off`，并带 `X-Content-Type-Options` / `X-Frame-Options` / `Referrer-Policy`
- 默认只监听 `127.0.0.1`（compose 里写死 `127.0.0.1:${TRACKMAP_PORT:-8080}:80`），对外暴露交给反代
- 内置 `HEALTHCHECK` 打 `/healthz`；compose 默认 `read_only: true` + tmpfs，容器不写盘（排障时可注释掉那三行）

## 说明

`app.part*.js` 为压缩后的构建产物，逻辑是一个 IIFE，包含坐标纠偏、瓦片拼接、Canvas 合成导出与多边形裁剪等实现。
卫星瓦片来自高德与 Esri，仅用于个人查看，请遵守对应服务的使用条款。
