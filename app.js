/* 轨迹地图 · 应用入口
 *
 * app 逻辑体积较大，按代码顺序切成 app.part1~4.js 四段提交（便于 diff 与增量更新）。
 * 这里按顺序取回四段文本、原样拼接后执行；拼接结果与单文件构建产物完全一致。
 * 离线/本地 file:// 打开时 fetch 不可用，请用 http 静态服务或直接访问 GitHub Pages。
 *
 * PATCH：轨迹一键隐藏。补丁必须插在应用闭包体内（四段拼起来是一个 IIFE），
 * 这样才能直接读轨迹数组与渲染函数；插在闭包外拿不到。
 * 当前 part1~4 已内联该补丁，所以正常情况下这里不会再插入。
 */
(async () => {
  const PARTS = ['app.part1.js', 'app.part2.js', 'app.part3.js', 'app.part4.js'];

  const PATCH = String.raw`

/* ===== 轨迹一键隐藏（补丁：轨迹列表卡片右上角的「全部隐藏 / 全部显示」） ===== */
(function(){
  if(window.__trackmapHidePatch) return;
  window.__trackmapHidePatch = true;

  var css = '.hideall{display:inline-flex;align-items:center;height:22px;padding:0 9px;border-radius:7px;' +
    'border:1px solid rgba(148,163,184,.35);background:rgba(148,163,184,.10);color:#c9d6ea;' +
    'font:600 11px/1 -apple-system,"PingFang SC",sans-serif;letter-spacing:0;cursor:pointer;transition:.16s}' +
    '.hideall:hover{background:rgba(148,163,184,.22);color:#fff;border-color:rgba(148,163,184,.6)}' +
    '.hideall.off{background:rgba(56,189,248,.18);border-color:rgba(56,189,248,.55);color:#a8dcff}' +
    '.hideall[disabled]{opacity:.38;cursor:default}';
  var st = document.createElement('style');
  st.textContent = css;
  document.head.appendChild(st);

  function trackArr(){ return y; }
  function repaint(){ ot(); O(); oe(); }
  function clearSel(){ var p = x; x = null; return p; }
  function restoreSel(p){ if(p !== null && p !== undefined) x = p; }
  function hidden(){ var a = trackArr(); return a.length > 0 && a.every(function(t){ return !t.visible; }); }

  function sync(){
    var btn = document.getElementById('btnHideAll');
    if(!btn) return;
    var a = trackArr();
    btn.disabled = a.length === 0;
    var h = hidden();
    btn.textContent = h ? '全部显示' : '全部隐藏';
    btn.classList.toggle('off', h);
    btn.title = h ? '恢复隐藏前的显示状态' : '一键隐藏所有轨迹（只影响地图显示，不删数据）';
  }

  window.__trackmapHidden = hidden;
  window.__trackmapToggleAll = function(){
    var a = trackArr();
    if(!a.length) return null;
    if(hidden()){
      var bak = window.__trackmapVisBackup || [];
      a.forEach(function(t, i){ t.visible = bak[i] === undefined ? true : bak[i]; });
      window.__trackmapVisBackup = null;
      restoreSel(window.__trackmapSelBackup);
      window.__trackmapSelBackup = null;
    } else {
      window.__trackmapVisBackup = a.map(function(t){ return t.visible; });
      a.forEach(function(t){ t.visible = false; });
      // 选中轨迹的起点/终点/公里标不随 visible 走，取消选中才不会留在图上
      window.__trackmapSelBackup = clearSel();
    }
    repaint();
    sync();
    return hidden();
  };

  var cnt = document.getElementById('trackCount');
  if(cnt){
    var group = document.createElement('span');
    group.style.cssText = 'display:inline-flex;align-items:center;gap:8px';
    cnt.parentNode.insertBefore(group, cnt);
    group.appendChild(cnt);
    var btn = document.createElement('button');
    btn.id = 'btnHideAll';
    btn.type = 'button';
    btn.className = 'hideall';
    group.appendChild(btn);
    btn.addEventListener('click', function(){ window.__trackmapToggleAll(); });
    if(window.MutationObserver) new MutationObserver(sync).observe(cnt, {childList:true, characterData:true, subtree:true});
  }
  sync();
})();
`;

  try {
    const texts = await Promise.all(PARTS.map(p => fetch(p, { cache: 'force-cache' }).then(r => {
      if (!r.ok) throw new Error(p + ' ' + r.status);
      return r.text();
    })));
    let src = texts.join('');
    if (src.indexOf('__trackmapHidePatch') === -1) {
      const cut = src.lastIndexOf('}();');
      if (cut > 0) src = src.slice(0, cut) + PATCH + src.slice(cut);
    }
    new Function(src)();
  } catch (err) {
    console.error('app 加载失败', err);
    const box = document.querySelector('#toast');
    if (box) {
      box.textContent = '应用脚本加载失败：' + err.message + '（请用 http 服务或 Pages 打开）';
      box.classList.add('show');
    }
  }
})();
