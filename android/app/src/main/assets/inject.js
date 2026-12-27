/* 轨迹地图 · Android 注入脚本（只在 App 的 WebView 里执行，网页版不受影响）
 *
 * 干两件事：
 *  1) 接管导出下载：WebView 不认 blob:/data: 的 <a download>，改成 base64 分片交给原生落盘，
 *     这样「生成轨迹图 / 区域地图 / GPX / GeoJSON / CSV / 导出配置」在 App 里都能存成文件。
 *  2) 接管 geolocation：改用前台服务的原生定位供点，锁屏、切后台也能连续记录。
 */
(function () {
  if (window.__trackmapAndroid) return;   // 重复注入直接跳过
  var B = window.AndroidBridge;
  if (!B) return;
  window.__trackmapAndroid = true;

  /* ==================== 1. 导出下载 ==================== */
  var CHUNK = 192 * 1024;   // 每片原始字节数，base64 后约 256 KB，避免一次跨桥传超大字符串

  function safeName(n) {
    return String(n || 'export.bin').replace(/[\\/:*?"<>|\r\n\t]/g, '_').slice(0, 80) || 'export.bin';
  }

  function bytesToBase64(bytes) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < bytes.length; i += CH) {
      s += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
    }
    return btoa(s);
  }

  function saveBlob(blob, name, mime) {
    var reader = new FileReader();
    reader.onload = function () {
      try {
        var bytes = new Uint8Array(reader.result);
        var total = Math.max(1, Math.ceil(bytes.length / CHUNK));
        B.beginSave(safeName(name), mime || blob.type || 'application/octet-stream', total);
        for (var i = 0; i < total; i++) {
          B.writeChunk(bytesToBase64(bytes.subarray(i * CHUNK, (i + 1) * CHUNK)));
        }
        B.finishSave();
      } catch (e) {
        B.toast('保存失败：' + (e && e.message ? e.message : e));
      }
    };
    reader.onerror = function () { B.toast('读取导出数据失败'); };
    reader.readAsArrayBuffer(blob);
  }

  function saveFromUrl(url, name) {
    if (/^blob:/i.test(url)) {
      var xhr = new XMLHttpRequest();
      xhr.open('GET', url, true);
      xhr.responseType = 'blob';
      xhr.onload = function () {
        if (xhr.response) saveBlob(xhr.response, name, xhr.response.type);
        else B.toast('读取导出数据失败');
      };
      xhr.onerror = function () { B.toast('读取导出数据失败'); };
      try { xhr.send(); } catch (e) { B.toast('读取导出数据失败'); }
      return true;
    }
    if (/^data:/i.test(url)) {
      var m = /^data:([^;,]*)(;base64)?,([\s\S]*)$/i.exec(url);
      if (!m) return false;
      var body = m[3], bin;
      try {
        bin = m[2] ? atob(body) : decodeURIComponent(body);
      } catch (e) {
        B.toast('解析导出数据失败');
        return true;
      }
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      saveBlob(new Blob([bytes], { type: m[1] || 'application/octet-stream' }), name, m[1]);
      return true;
    }
    return false;
  }

  function handleAnchor(a) {
    var href = a.href || '';
    if (!/^(blob|data):/i.test(href)) return false;
    var name = a.getAttribute('download') || 'export';
    return saveFromUrl(href, name);
  }

  // 应用里的 download() 是「建 a → appendChild → a.click()」，这里拦程序化点击
  var origClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    try {
      if (this.hasAttribute('download') && handleAnchor(this)) return;
    } catch (e) { /* 拦截失败就走原生默认行为 */ }
    return origClick.apply(this, arguments);
  };

  // 用户手点 <a download>
  document.addEventListener('click', function (ev) {
    var a = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
    if (!a) return;
    if (handleAnchor(a)) {
      ev.preventDefault();
      ev.stopPropagation();
    }
  }, true);

  /* ==================== 2. 定位（原生前台服务供点） ==================== */
  var geo = navigator.geolocation;
  if (geo) {
    var origWatch = geo.watchPosition.bind(geo);
    var watchers = {}, seq = 1, nativeOn = false, lastFix = null;

    function toPosition(o) {
      return {
        coords: {
          latitude: o.lat,
          longitude: o.lng,
          accuracy: typeof o.acc === 'number' ? o.acc : 0,
          altitude: typeof o.alt === 'number' ? o.alt : null,
          altitudeAccuracy: null,
          heading: typeof o.heading === 'number' ? o.heading : null,
          speed: typeof o.speed === 'number' ? o.speed : null
        },
        timestamp: o.ts || Date.now()
      };
    }

    function dispatch(json) {
      var pos;
      try { pos = JSON.parse(json); } catch (e) { return; }
      if (!pos || typeof pos.lat !== 'number' || typeof pos.lng !== 'number') return;
      lastFix = pos;
      var p = toPosition(pos);
      for (var id in watchers) {
        if (watchers[id] && watchers[id].ok) {
          try { watchers[id].ok(p); } catch (e) {}
        }
      }
    }

    window.__trackmapPos = function (json) { dispatch(json); };

    window.__trackmapErr = function (code, msg) {
      for (var id in watchers) {
        if (watchers[id] && watchers[id].err) {
          try {
            watchers[id].err({ code: code, message: msg || 'native location error',
                               PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 });
          } catch (e) {}
        }
      }
    };

    var lastStartJson = null;

    // 权限 / 系统定位开关是后来才打开的：回到前台时由原生调这个，把订阅重新拉起来
    window.__trackmapRetry = function () {
      var n = Object.keys(watchers).length;
      try {
        B.startTracking(lastStartJson || '{}');
      } catch (e) {
        return false;
      }
      nativeOn = true;
      if (lastFix) dispatch(JSON.stringify(lastFix));   // 先补一帧，页面立刻有坐标
      return n > 0;
    };

    geo.watchPosition = function (ok, err, opt) {
      var started = false;
      lastStartJson = JSON.stringify({
        enableHighAccuracy: !!(opt && opt.enableHighAccuracy),
        timeout: (opt && opt.timeout) || 15000,
        maximumAge: (opt && opt.maximumAge) || 0
      });
      try {
        started = B.startTracking(lastStartJson);
      } catch (e) { started = false; }

      if (started === false) {
        // 原生不可用（旧系统 / 没装桥）→ 退回浏览器定位
        return origWatch(ok, err, opt);
      }
      nativeOn = true;
      var id = seq++;
      watchers[id] = { ok: ok, err: err };
      if (lastFix) dispatch(JSON.stringify(lastFix));   // 立刻补一个上次的点，避免开录后长时间空转
      return id;
    };

    geo.clearWatch = function (id) {
      delete watchers[id];
      if (nativeOn && !Object.keys(watchers).length) {
        nativeOn = false;
        try { B.stopTracking(); } catch (e) {}
      }
    };

    geo.getCurrentPosition = function (ok, err, opt) {
      if (lastFix && Date.now() - (lastFix.ts || 0) < 3000) {
        try { ok(toPosition(lastFix)); } catch (e) {}
        return;
      }
      var id = geo.watchPosition(function (p) {
        geo.clearWatch(id);
        try { ok(p); } catch (e) {}
      }, function (e) {
        geo.clearWatch(id);
        if (err) { try { err(e); } catch (x) {} }
      }, opt);
    };
  }
})();
