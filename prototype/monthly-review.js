// 只在登录后的 HTTPS 概览展示本人数据，复盘与演示助手完全隔离。
(() => {
  if (location.protocol !== 'https:') return;
  const el = id => document.getElementById(id);
  const grid = document.querySelector('main .grid');
  grid.insertAdjacentHTML('afterbegin', `
    <style>
      .summaryValues{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px}
      .summaryValues b{display:block;font-size:21px;color:#175841}
      #expenseRing{width:132px;height:132px;border-radius:50%;margin:6px auto 16px;
        mask:radial-gradient(circle,transparent 46%,black 47%)}
      .hidden #expenseRing,.hidden #categoryChart,.hidden #reviewFields{display:none}
      #reviewFields textarea{width:100%;min-height:72px;font:inherit;border-radius:9px;padding:10px;resize:vertical;
        border:1px solid #c4d1ca;margin:5px 0 12px;color:inherit}
      #reviewFields{border:none;min-width:0;margin:0;padding:0}
      #reviewStatus{margin:8px 0;color:#79521c}
      @media(max-width:680px){.summaryValues{grid-template-columns:1fr}.summaryValues b{font-size:18px}}
    </style>
    <section class="card full">
      <h2>本月收支 · 人民币</h2>
      <div class="summaryValues">
        <div>收入<b id="monthIncome" class="amount"></b></div>
        <div>支出<b id="monthExpense" class="amount"></b></div>
        <div>结余<b id="monthSurplus" class="amount"></b></div>
      </div>
      <p class="muted" id="summaryStatus" role="status"></p>
      <p class="muted">固定计划月初计入，单次收支按截止日统计。缺少收入或支出记录时不计算结余。已关联定投按成交月含费净支出计入，自动行情及外币折算尚未接入。</p>
    </section>`);
  grid.insertAdjacentHTML('beforeend', `
    <section class="card half"><h2>全部支出分类 · 金额与占比</h2>
      <p class="muted" id="categoryState"></p><div id="expenseRing" aria-hidden="true"></div><div id="categoryChart"></div>
    </section>
    <section class="card half"><h2 id="reviewTitle">月度复盘</h2>
      <p class="muted">切换截止日期所在月份可回看。文字按月保存，概览数字随账本更新。</p>
      <div class="muted" role="status" id="reviewStatus"></div>
      <form id="reviewForm" autocomplete="off"><fieldset id="reviewFields" disabled>
        <label>事实与变化<textarea id="facts" maxlength="2000" placeholder="本月收支、资产和负债有哪些变化？"></textarea></label>
        <label>判断与原因<textarea id="judgment" maxlength="2000" placeholder="哪些变化值得关注？判断依据是什么？"></textarea></label>
        <label>下一步计划<textarea id="plan" maxlength="2000" placeholder="下月准备做什么？"></textarea></label>
        <div class="actions"><button id="saveReview">保存复盘</button><button id="reloadReview" type="button">重新读取</button></div>
      </fieldset></form>
    </section>
    <section class="card full"><h2>已登记账户 · 人民币</h2>
      <div class="summaryValues"><div>已确认资产<b id="assetSum" class="amount"></b></div>
        <div>已确认负债<b id="debtSum" class="amount"></b></div>
        <div>净资产<b id="netSum" class="amount"></b></div></div>
      <p id="balanceState" class="muted"></p>
      <p class="muted">仅统计截止日及以前的本月确认余额。未确认、缺失或余额日期不同均暂不计算净资产。手工录入的持仓市值以确认金额为准。</p>
    </section>`);
  const fields = ['facts','judgment','plan'];
  const base = '/api/finance/cashflow/';
  let sequence = 0, revision = 0, loadedDate = '', dirty = false, saving = false;
  // 金额保留服务端文本精度；只有绘图比例转换为数值。
  function money(value) {
    if (value == null) return '未记录';
    const [whole,fraction] = value.split('.');
    return '¥ ' + whole.replace(/\B(?=(\d{3})+(?!\d))/g,',') + (fraction ? '.' + fraction : '');
  }

  // 图例按文本构造，避免分类名被解析为 HTML。零支出保留记录但不绘制比例。
  function chart(items) {
    const colors = ['#216b55','#bb8430','#5979a4','#a05269','#709447','#7364a5'];
    const host = el('categoryChart'), ring = el('expenseRing');
    host.replaceChildren();
    const slices = [];
    let start = 0;
    items.forEach((item,index) => {
      const color = colors[index % colors.length];
      const percent = Number(item.percent || 0);
      const line = document.createElement('div');
      line.className = 'row';
      const name = document.createElement('span');
      name.textContent = item.name;
      name.style.borderLeft = '6px solid ' + color;
      name.style.paddingLeft = '8px';
      const amount = document.createElement('b');
      amount.textContent = money(item.amount) + (item.percent == null ? '' : ' · ' + item.percent + '%');
      line.append(name,amount);
      const bar = document.createElement('div'), fill = document.createElement('i');
      bar.className = 'bar';
      fill.style.background = color;
      fill.style.width = percent + '%';
      bar.append(fill);
      host.append(line,bar);
      if (percent > 0) slices.push(color + ' ' + start + '% ' + (start + percent) + '%');
      start += percent;
    });
    ring.hidden = !slices.length;
    ring.style.background = slices.length === 1 ? slices[0].split(' ')[0] : slices.length ? 'conic-gradient(' + slices.join(',') + ')' : '';
    el('categoryState').textContent = !items.length ? '暂无支出记录。' : !slices.length ?
      '已记录支出为零，无法计算占比。' : '按本月截至所选日期的全部支出统计，不随同期分类筛选变化。';
  }

  // 同月收支变更只更新数字，不能覆盖用户正在输入的复盘。
  function render(data, keepDraft) {
    for (const [id,value] of Object.entries({monthIncome:data.income,monthExpense:data.expense,
      monthSurplus:data.surplus,assetSum:data.assets,debtSum:data.liabilities,netSum:data.net})) {
      el(id).textContent = money(value);
    }
    if (data.net == null) el('netSum').textContent = '暂不计算';
    if (data.surplus == null) el('monthSurplus').textContent = '暂不计算';
    el('summaryStatus').textContent = '统计范围 ' + data.asOf.slice(0,7) + '-01 至 ' + data.asOf;
    el('balanceState').textContent = (data.firstDate ? '余额日期 ' + data.firstDate +
      (data.mixedDates ? ' 至 ' + data.lastDate + '，日期不一致' : '') : '本月暂无有效确认余额') +
      ' · 待确认 ' + data.pending + ' 户 · 未记录 ' + data.missing + ' 户';
    chart(data.categories);
    el('reviewTitle').textContent = data.asOf.slice(0,7) + ' 月度复盘';
    if (!keepDraft) {
      revision = data.review?.revision || 0;
      for (const key of fields) el(key).value = data.review?.[key] || '';
      el('reviewStatus').textContent = revision ? '第 ' + revision + ' 版 · ' +
        new Date(data.review.savedSeconds*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'}) : '本月尚未保存复盘。';
      dirty = false;
    }
    loadedDate = data.asOf;
    el('reviewFields').disabled = saving;
  }

  // 请求序号阻止迟到结果覆盖新月份，失败时清空旧数字并阻止错月写入。
  async function load(force = false) {
    const id = ++sequence, date = el('asOf').value;
    const keepDraft = !force && dirty && date.slice(0,7) === loadedDate.slice(0,7);
    for (const key of ['monthIncome','monthExpense','monthSurplus','assetSum','debtSum','netSum','balanceState','categoryState'])
      el(key).textContent = '';
    el('categoryChart').replaceChildren();
    el('expenseRing').hidden = true;
    el('summaryStatus').textContent = '正在读取…';
    el('reviewFields').disabled = true;
    if (!keepDraft) {
      for (const key of fields) el(key).value = '';
      el('reviewStatus').textContent = '';
      el('reviewTitle').textContent = '月度复盘';
    }
    try {
      if (!date || !el('asOf').checkValidity()) throw new Error();
      const r = await window.investFetch(base + 'overview/' + date,{cache:'no-store',signal:AbortSignal.timeout(15000)});
      if (!r.ok) throw new Error();
      const data = await r.json();
      if (id === sequence) render(data, keepDraft && dirty);
    } catch {
      if (id !== sequence) return;
      console.warn('Monthly overview unavailable');
      el('summaryStatus').textContent = '概览暂不可用，请检查日期后重试。';
      el('reloadReview').disabled = false;
      el('reviewFields').disabled = false;
      for (const key of [...fields,'saveReview']) el(key).disabled = true;
    }
  }
  // 跨月与主动重读前保护未保存文字；不向浏览器存储写入个人内容。
  function refresh(force = false) {
    if (saving) return;
    if (dirty && (force || loadedDate.slice(0,7) !== el('asOf').value.slice(0,7))) {
      if (!confirm('放弃未保存的复盘内容并重新读取？')) {
        el('asOf').value = loadedDate;
        return;
      }
      dirty = false;
    }
    for (const key of [...fields,'saveReview']) el(key).disabled = false;
    load(force);
  }
  el('reviewForm').oninput = () => { dirty = true; el('reviewStatus').textContent = '有未保存的修改。'; };
  el('reloadReview').onclick = () => refresh(true);
  el('asOf').addEventListener('change', () => refresh(), true);
  for (const name of ['invest-cashflow','invest-balances']) {
    const channel = new BroadcastChannel(name);
    channel.onmessage = () => refresh();
  }
  // 版本冲突时保留原输入，用户核对后再重新读取，不自动覆盖他人修改。
  el('reviewForm').onsubmit = async event => {
    event.preventDefault();
    if (saving || loadedDate !== el('asOf').value) return;
    const body = {revision};
    for (const key of fields) body[key] = el(key).value.trim();
    if (!fields.some(key => body[key])) {
      el('reviewStatus').textContent = '请至少填写一项。';
      return;
    }
    saving = el('asOf').disabled = el('reviewFields').disabled = true;
    try {
      const r = await window.investFetch(base + 'reviews/' + loadedDate.slice(0,7),{
        method:'PUT',cache:'no-store',headers:{'Content-Type':'application/json'},body:JSON.stringify(body),
        signal:AbortSignal.timeout(15000)});
      if (r.status === 409) {
        el('reviewStatus').textContent = '复盘版本已更新，请先保留修改内容，再重新读取。';
        return;
      }
      if (r.status !== 204) throw new Error();
      dirty = false;
      revision++;
      el('reviewStatus').textContent = '已保存 · 第 ' + revision + ' 版';
    } catch {
      console.warn('Monthly review save incomplete');
      el('reviewStatus').textContent = '结果未确认，请核对后重试。';
    } finally { saving = el('asOf').disabled = el('reviewFields').disabled = false; }
  };
  refresh();
})();
