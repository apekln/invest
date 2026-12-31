/* 本人同期支出查询。其他工作台页面仍为标注的本地演示。 */
(() => {
  const main = document.querySelector('main');
  main.replaceChildren();
  main.innerHTML = `<div class="top"><div><h1>财务概览</h1><div class="muted">已登记人民币支出，包含月初计入的固定计划</div></div>
    <div class="controls"><label>截止日期 <input id="asOf" type="date" aria-label="截止日期"></label><button id="toggle" aria-pressed="false">隐藏金额</button></div></div>
    <div class="note">仅统计已登记的人民币收支；关联定投按实际成交月净支出计入，不能代表全部实际支出。</div>
    <div class="grid"><section class="card half"><div class="row"><h2>本月支出与上月同期</h2><select id="category" aria-label="选择支出分类"><option value="">全部分类</option></select></div>
      <p id="state" class="muted" role="status" aria-live="polite">正在加载…</p>
      <div id="results" hidden><div class="headline amount" id="currentAmount"></div><p class="muted" id="range"></p>
      <p class="muted amount" id="difference"></p><div class="row"><span>本期</span><strong class="amount" id="currentBarAmount"></strong></div><div class="bar"><i id="currentBar"></i></div>
      <div class="row"><span>上月同期</span><strong class="amount" id="previousBarAmount"></strong></div><div class="bar"><i id="previousBar" style="background:#9fc6b3"></i></div></div>
      <p class="muted">无记录表示尚无支出证据，不代表支出为零；固定项目标记未发生时可形成零值。</p></section>
      <section class="card half"><h2>财务助手 · 本人只读查询</h2><p class="muted">以下权限仅用于本人已登记人民币支出查询，不向外部模型发送数据。</p>
      <fieldset id="assistantSettings" disabled><label><input type="checkbox" id="assistantEnabled"> 启用财务助手</label><br><label><input type="checkbox" id="toolEnabled"> 允许同期支出工具</label><br><label><input type="checkbox" id="scopeEnabled"> 允许读取本人人民币支出</label><div class="actions"><button id="savePermission" type="button">保存权限</button><button id="assistantQuery" type="button">助手查询当前日期和分类</button></div></fieldset>
      <p id="assistantState" class="muted" role="status">正在读取授权状态…</p><p id="assistantOutput" class="muted amount" aria-live="polite"></p>
      <p class="muted">助手权限仅涵盖支出同期查询，余额和复盘内容不会传给助手。</p></section></div>`;
  // 原草图的隐藏规则不应影响动态生成的区域。
  for (const child of main.children) child.style.display = child.classList.contains('grid') ? 'grid' : child.classList.contains('top') ? 'flex' : 'block';
  const $ = id => document.getElementById(id);
  const today = new Intl.DateTimeFormat('en-CA', {timeZone:'Asia/Shanghai', year:'numeric', month:'2-digit', day:'2-digit'}).formatToParts(new Date());
  const parts = Object.fromEntries(today.map(p => [p.type, p.value]));
  $('asOf').value = $('asOf').max = `${parts.year}-${parts.month}-${parts.day}`;
  let sequence = 0, pending;
  const money = value => {
    if (value == null) return '未记录';
    const [whole, fraction = ''] = value.split('.');
    const tail = fraction.replace(/0+$/, '');
    return '¥ ' + whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (tail ? '.' + tail : '');
  };
  function clearResults(message) {
    $('results').hidden = true;
    $('state').textContent = message;
    for (const id of ['currentAmount','range','difference','currentBarAmount','previousBarAmount']) $(id).textContent = '';
    $('currentBar').style.width = $('previousBar').style.width = '0';
  }
  async function load() {
    const seq = ++sequence;
    if (pending) pending.abort();
    pending = new AbortController();
    clearResults('正在加载…');
    if (location.protocol !== 'https:') { clearResults('请通过已配置的 HTTPS 服务访问并登录，当前页面未连接真实数据。'); return; }
    if (!$('asOf').value) { clearResults('请选择截止日期。'); return; }
    const query = new URLSearchParams({asOf:$('asOf').value});
    if ($('category').value) query.set('categoryId', $('category').value);
    try {
      const response = await (globalThis.investFetch || fetch)('/api/finance/expense-comparison?' + query, {credentials:'same-origin', cache:'no-store', signal:pending.signal});
      if (seq !== sequence) return;
      if (!response.ok) {
        $('category').replaceChildren(new Option('全部分类',''));
        clearResults(response.status === 401 ? '登录已失效，请重新登录。' : response.status === 400 ? '日期或分类无效，请重新选择。' : response.status === 404 ? '分类不可用，请重新选择。' : '查询暂时不可用，请稍后重试。');
        return;
      }
      const data = await response.json();
      if (seq !== sequence) return;
      const selected = $('category').value;
      $('category').replaceChildren(new Option('全部分类',''));
      for (const category of data.categories) $('category').add(new Option(category.name + (category.active ? '' : '（已停用）'), category.id));
      $('category').value = selected;
      $('state').textContent = data.current.status === 'NO_RECORDS' ? '本期暂无支出记录。' : '本期包含固定计划，具体发生情况请核对。';
      $('results').hidden = false;
      $('currentAmount').textContent = money(data.current.amount);
      $('range').textContent = `本期 ${data.current.start} 至 ${data.current.end}；上期 ${data.previous.start} 至 ${data.previous.end}`;
      $('currentBarAmount').textContent = money(data.current.amount);
      $('previousBarAmount').textContent = money(data.previous.amount);
      $('difference').textContent = data.percentStatus === 'MISSING_PERIOD' ? '至少一期未记录，无法比较。' : data.percentStatus === 'ZERO_BASE' ? `较上月同期 ${money(data.deltaAmount)}；上期为零，无法计算比例。` : `较上月同期 ${money(data.deltaAmount)}（${data.deltaPercent}%）`;
      const a = Number(data.current.amount || 0), b = Number(data.previous.amount || 0), max = Math.max(a,b);
      $('currentBar').style.width = max ? `${a/max*100}%` : '0';
      $('previousBar').style.width = max ? `${b/max*100}%` : '0';
    } catch (error) {
      if (seq !== sequence || error.name === 'AbortError') return;
      $('category').replaceChildren(new Option('全部分类',''));
      clearResults('连接失败，请稍后重试。');
    }
  }
  const permissionIds = ['assistantEnabled','toolEnabled','scopeEnabled'];
  async function readPermission() {
    if (location.protocol !== 'https:') { $('assistantState').textContent = '请通过 HTTPS 登录后管理授权。'; return; }
    try {
      const r = await (globalThis.investFetch || fetch)('/api/assistant/finance/permission', {credentials:'same-origin',cache:'no-store'});
      if (!r.ok) throw new Error(r.status === 401 ? '登录已失效，请重新登录。' : '授权状态暂不可用。');
      const data = await r.json();
      for (const key of permissionIds) $(key).checked = data[key];
      $('assistantSettings').disabled = false;
      $('assistantState').textContent = '授权已加载；三项均开启后才可执行助手查询。';
      return true;
    } catch (error) { $('assistantState').textContent = error.message || '授权状态暂不可用。'; return false; }
  }
  $('savePermission').addEventListener('click', async () => {
    $('assistantSettings').disabled = true; $('assistantOutput').textContent = '';
    try {
      const body=Object.fromEntries(permissionIds.map(key=>[key,$(key).checked]));
      const r=await (globalThis.investFetch || fetch)('/api/assistant/finance/permission',{method:'PUT',credentials:'same-origin',cache:'no-store',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
      if (!r.ok) throw new Error(r.status===401?'登录已失效，请重新登录。':'保存失败，请重新读取授权。');
      if (await readPermission()) $('assistantState').textContent = '授权已保存。';
    } catch (error) { if (await readPermission()) $('assistantState').textContent=error.message || '保存失败，请重新读取授权。'; }
  });
  $('assistantQuery').addEventListener('click', async () => {
    $('assistantOutput').textContent=''; $('assistantState').textContent='正在查询…';
    const query=new URLSearchParams({asOf:$('asOf').value});
    if ($('category').value) query.set('categoryId',$('category').value);
    try {
      const r=await (globalThis.investFetch || fetch)('/api/assistant/finance/expense-comparison?'+query,{credentials:'same-origin',cache:'no-store'});
      if (!r.ok) throw new Error(r.status===403?'助手已停用或权限不足，请检查三项授权。':r.status===401?'登录已失效，请重新登录。':'查询暂时不可用，请检查日期和分类。');
      const d=await r.json();
      $('assistantState').textContent='查询完成 · 仅限已登记人民币支出，含固定计划。';
      $('assistantOutput').textContent=`本期 ${money(d.current.amount)}；上月同期 ${money(d.previous.amount)}。`+
        (d.percentStatus==='AVAILABLE'?`变化 ${money(d.deltaAmount)}（${d.deltaPercent}%）。`:d.percentStatus==='ZERO_BASE'?'上期为零，无法计算比例。':'至少一期未记录，无法比较。');
    } catch (error) { $('assistantState').textContent=error.message || '查询失败。'; }
  });
  for (const key of ['asOf','category']) $(key).addEventListener('change',()=>{ $('assistantOutput').textContent=''; });
  readPermission();
  $('toggle').addEventListener('click', function () {
    const hide = document.body.classList.toggle('hidden');
    this.textContent = hide ? '显示金额' : '隐藏金额';
    this.setAttribute('aria-pressed', String(hide));
  });
  $('asOf').addEventListener('change', load);
  $('category').addEventListener('change', load);
  if (location.protocol === 'https:') {
    const updates = new BroadcastChannel('invest-cashflow');
    updates.onmessage = () => { $('assistantOutput').textContent = ''; load(); };
  }
  load();
})();
