/* 轨迹地图 · 应用入口
 *
 * app 逻辑体积较大，按代码顺序切成 app.part1~3.js 三段提交（便于 diff 与增量更新）。
 * 这里按顺序取回三段文本、原样拼接后执行；拼接结果与单文件构建产物完全一致。
 * 离线/本地 file:// 打开时 fetch 不可用，请用 http 静态服务或直接访问 GitHub Pages。
 */
(async () => {
  const PARTS = ['app.part1.js', 'app.part2.js', 'app.part3.js'];
  try {
    const texts = await Promise.all(PARTS.map(p => fetch(p, { cache: 'force-cache' }).then(r => {
      if (!r.ok) throw new Error(p + ' ' + r.status);
      return r.text();
    })));
    new Function(texts.join(''))();
  } catch (err) {
    console.error('app 加载失败', err);
    const box = document.querySelector('#toast');
    if (box) {
      box.textContent = '应用脚本加载失败：' + err.message + '（请用 http 服务或 Pages 打开）';
      box.classList.add('show');
    }
  }
})();
