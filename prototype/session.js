// 本地文件保留原型演示。HTTPS 本人数据由服务端逐次校验 Cookie。
(() => {
  if (location.protocol !== 'https:') return;
  const root = document.documentElement;
  const embedded = window !== top;
  let leaving = false, checking = false, signingOut = false;
  root.style.visibility = 'hidden';

  function leave(reason) {
    if (leaving) return;
    leaving = true;
    root.style.visibility = 'hidden';
    top.location.replace(new URL('login.html#' + reason, location.href).href);
  }
  // 业务请求的 403 表示授权不足，只有 401 需要退出整个工作台。
  window.investFetch = async (...args) => {
    const response = await fetch(...args);
    if (response.status === 401) leave('expired');
    return response;
  };
  if (embedded && parent.investFetch) {
    // 同源工作台统一负责会话检查，避免每个内嵌页都轮询。
    root.style.visibility = '';
    return;
  }
  const channel = new BroadcastChannel('invest-session');
  channel.onmessage = event => {
    if (event.data === 'logout') leave('logout');
    if (event.data === 'changed') {
      root.style.visibility = 'hidden';
      location.reload();
    }
  };
  async function check() {
    if (leaving || checking || signingOut) return;
    checking = true;
    try {
      const r = await fetch('/api/auth/session', {credentials:'same-origin', cache:'no-store', signal:AbortSignal.timeout(10000)});
      if (r.status !== 204) return leave(r.status === 401 ? 'expired' : 'unavailable');
      if (!leaving && !document.hidden) root.style.visibility = '';
    } catch {
      leave('unavailable');
    } finally { checking = false; }
  }
  document.addEventListener('DOMContentLoaded', () => {
    const button = document.createElement('button');
    button.textContent = '退出登录';
    button.style.cssText = 'white-space:nowrap;font-size:13px;padding:6px 10px;border:1px solid #ccdcd5;border-radius:8px;background:white;color:#155942;cursor:pointer';
    const bar = document.querySelector('.workspaceBar');
    if (bar) bar.append(button);
    else {
      button.style.float = 'right';
      button.style.margin = '4px 4%';
      document.body.prepend(button);
    }
    button.onclick = async () => {
      signingOut = button.disabled = true;
      try {
        const r = await fetch('/api/auth/logout', {method:'POST',credentials:'same-origin',cache:'no-store',signal:AbortSignal.timeout(10000)});
        if (r.status !== 204) throw new Error();
        channel.postMessage('logout');
        leave('logout');
      } catch {
        button.textContent = '退出失败，重试';
        signingOut = button.disabled = false;
        check();
      }
    };
    check();
  });
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) root.style.visibility = 'hidden';
    else check();
  });
  addEventListener('pagehide', () => { root.style.visibility = 'hidden'; });
  addEventListener('pageshow', event => { if (event.persisted) location.reload(); });
  setInterval(() => { if (!document.hidden) check(); }, 60000);
})();
