// 只返回随包的路由代号，不把教务菜单的地址、查询串或文本带出 WebView。
(function (origin, path) {
  if (window.top !== window || location.origin !== origin || location.pathname !== path) return 0;
  const desktop = /^\/(jwglxt\/)?kbcx\/xskbcx_cxXskbcxIndex\.html$/;
  const id = (value) => document.getElementById(value);
  const modern = id('app') && id('coursesTable') && id('tab1') && id('zcview') && id('xnm') && id('xqm');
  const legacy = id('table1') && id('xnm')?.tagName === 'DIV' && id('xqm')?.tagName === 'DIV' && id('zcview');
  const mobilePath = /^\/(?:jwglxt\/)?kbcx\/xskbcxMobile_[a-zA-Z]+\.html$/.test(path);
  const mobile = (mobilePath || desktop.test(path)) && (modern || legacy);
  // 同地址下若仍是已渲染的电脑版，保留当前网页及历史记录。
  if (desktop.test(path) && !mobile) return 0;
  for (const anchor of document.links.length <= 1500 ? document.links : []) {
    let url;
    try { url = new URL(anchor.href); } catch (_) { continue; }
    if (url.origin !== origin || url.username || url.password || !anchor.getClientRects().length) continue;
    const match = desktop.exec(url.pathname);
    if (!match || url.pathname === path || anchor.textContent.length > 80) continue;
    if (!/^(?:个人课表|学生课表|学生课表查询|个人课表查询|我的课表)$/.test(anchor.textContent.trim())) continue;
    const menu = url.searchParams.getAll('gnmkdm');
    const knownMenu = menu.length === 1 && menu[0] === 'N2151';
    return (match[1] ? 2 : 1) + (knownMenu ? 4 : 0);
  }
  // 候选只用于用户操作引起的导航。移动壳层本身不构成已适配的课表证据。
  if (!mobile) return 0;
  return desktop.test(path) ? 3 : path.startsWith('/jwglxt/') ? 2 : 1;
})
