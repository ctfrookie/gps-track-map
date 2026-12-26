# syntax=docker/dockerfile:1
#
# 轨迹地图 · GPS Track Map —— 纯静态镜像
# 页面本身不含后端，镜像只负责用 nginx 把静态文件发出去。
# 构建：docker build -t gps-track-map .
# 运行：docker run -d -p 8080:80 --name gps-track-map gps-track-map
#
# 若 nginx:1.27-alpine 已从 Docker Hub 下架，改成 nginx:alpine 即可。

FROM nginx:1.27-alpine

LABEL org.opencontainers.image.title="gps-track-map" \
      org.opencontainers.image.description="浏览器端 GPS 轨迹记录与卫星区域图导出工具（纯静态）" \
      org.opencontainers.image.source="https://github.com/ctfrookie/gps-track-map" \
      org.opencontainers.image.licenses="MIT"

# 官方镜像自带的欢迎页没用，清掉
RUN rm -rf /usr/share/nginx/html/*

COPY docker/nginx.conf /etc/nginx/conf.d/default.conf

# 站点文件位于仓库根目录，逐个显式列出（避免把 .git / 调试图 / 文档一起打进镜像）
COPY index.html style.css app.js \
     app.part1.js app.part2.js app.part3.js \
     /usr/share/nginx/html/

# 静态资源不需要写权限；配合 compose 里的 read_only 也不会报错
# 顺便做两道构建期检查：入口页与最后一段分片必须存在，配置必须通过 nginx -t
RUN chown -R nginx:nginx /usr/share/nginx/html \
 && test -f /usr/share/nginx/html/index.html \
 && test -f /usr/share/nginx/html/app.part3.js \
 && nginx -t

EXPOSE 80
STOPSIGNAL SIGQUIT

# 容器内只有 busybox wget 可用
HEALTHCHECK --interval=30s --timeout=3s --start-period=3s --retries=3 \
  CMD wget -qO- http://127.0.0.1/healthz >/dev/null 2>&1 || exit 1

CMD ["nginx", "-g", "daemon off;"]
