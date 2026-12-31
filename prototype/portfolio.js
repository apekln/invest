// 手工账本与演示助手隔离，用文本节点渲染个人输入，不持久化浏览器副本。
(() => {
  const el = id => document.getElementById(id);
  if (location.protocol !== 'https:') {
    el('message').textContent = '请通过已配置的 HTTPS 服务登录。';
    return;
  }
  const markets = {SH:'沪市',SZ:'深市',BJ:'北交所',HK:'港股通',FUND:'人民币基金'};
  const kinds = {DECISION:'决策',HOLD:'持有复盘',EXIT:'清仓复盘',T:'做 T',DIVIDEND:'税后现金分红',VALUE:'人民币持仓市值'};
  const routes = {investment:['投资档案','history'],transaction:['买卖成交','transactions'],'trade-t':['做 T 管理','pairs']};
  const base = '/api/investment';
  const changes = new BroadcastChannel('invest-cashflow');
  const form = el('tradeForm'), record = el('recordForm');
  const f = form.elements, r = record.elements;
  let catalog, detail, editing, busy = false, sequence = 0;
  const today = new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date());
  const symbol = b => markets[b.market] + ' · ' + b.code + ' ' + b.name;
  const currency = () => detail.book.market === 'HK' ? '港币' : '人民币';
  const money = v => v == null ? '待估值' : '¥' + v;
  const month = n => n ? String(n).slice(0,4) + '-' + String(n).slice(4) : '长期';
  const label = t => t.time.replace('T',' ') + ' #' + t.order + ' ' + (t.side==='BUY'?'买入':'卖出') + ' ' + t.quantity;
  function node(tag,text,css) {
    const item = document.createElement(tag);
    item.textContent = text;
    if (css) item.className = css;
    return item;
  }
  function action(text,fn) {
    const button = node('button',text);
    button.onclick = fn;
    return button;
  }

  // 三个导航项使用同一页和同一个选中档案；仅处理同源父窗口传入的固定路由。
  function route(name) {
    if (!Object.hasOwn(routes,name)) return;
    const [heading,first] = routes[name];
    el('heading').textContent = heading;
    el('sections').prepend(el(first));
    window.scrollTo(0,0);
  }
  route(location.hash.slice(1) || 'investment');
  addEventListener('message',event => {
    if (event.source===parent && event.origin===location.origin) route(event.data?.portfolioPage);
  });

  // 只打印失败状态与服务端追踪编号，不输出 URL、持仓或表单内容。
  async function api(path,body) {
    const response = await window.investFetch(base+path,{cache:'no-store',signal:AbortSignal.timeout(20000),
      ...(body && {method:'PUT',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})});
    if (!response.ok) {
      console.warn('Investment request failed',response.status,response.headers.get('X-Request-Id'));
      throw Object.assign(new Error(),{status:response.status});
    }
    return body ? null : response.json();
  }
  async function refresh(account = el('account').value, book = el('symbol').value) {
    const seq = ++sequence;
    el('detail').hidden = el('picker').hidden = true;
    el('create').disabled = true;
    el('message').textContent = '正在读取…';
    try {
      const data = await api('');
      if (seq !== sequence) return;
      catalog = data;
      if (!data.accounts.length) {
        el('message').textContent = '请先在「账户与余额」新增证券账户，再建立标的档案。';
        return;
      }
      el('account').replaceChildren(...data.accounts.map(a => new Option(a.name + ' · ' + month(a.start) + ' 至 ' + month(a.end),a.id)));
      if (data.accounts.some(a => a.id === account)) el('account').value = account;
      el('picker').hidden = el('create').disabled = false;
      el('search').value = '';
      filter(book);
    } catch {
      if (seq===sequence) el('message').textContent = '档案读取失败，请刷新。';
    }
  }
  // 仅过滤本人已建档的市场、代码、名称，重名时必须明确选择。
  function filter(preferred) {
    const term = el('search').value.trim().toUpperCase();
    const books = catalog.books.filter(b => b.accountId===el('account').value && symbol(b).toUpperCase().includes(term));
    el('symbol').replaceChildren(new Option('请选择标的',''),...books.map(b => new Option(symbol(b),b.id)));
    if (books.some(b => b.id===preferred)) el('symbol').value = preferred;
    else if (!term && books.length===1) el('symbol').value = books[0].id;
    selectBook();
    if (!books.length) el('message').textContent = '没有匹配的本人档案，请核对账户或新建标的。';
  }
  async function selectBook() {
    const seq = ++sequence;
    const key = el('symbol').value;
    el('detail').hidden = true;
    el('message').textContent = key ? '正在计算…' : '请选择标的。';
    if (!key) return;
    try {
      const data = await api('/'+key);
      if (seq!==sequence) return;
      detail = data;
      window.loadResearch(detail.book.id);
      render();
      el('detail').hidden = false;
      el('message').textContent = '';
    } catch {
      if (seq===sequence) el('message').textContent = '持仓读取失败，请刷新核对。';
    }
  }

  // 仅显示服务端重放结果。做 T 的净差额不再加到已实现收益。
  function render() {
    const d = detail, b = d.book;
    el('title').textContent = symbol(b);
    el('opening').textContent = b.cutoff ? '从 ' + b.cutoff.replace('T',' ') + ' 后计算 · 期初数量 ' + b.quantity +
      ' · 期初总成本 ' + money(b.cost) + ' · 更早收益未纳入' : '按空仓起算，请核对已完整录入历史成交。';
    const stats = el('stats');
    stats.replaceChildren();
    for (const [title,value] of Object.entries({'持仓数量':d.quantity,'剩余成本':money(d.cost),'平均成本':d.average===null?'—':money(d.average),
      '已实现收益':money(d.realized),'手工市值':money(d.marketValue),'持有收益':money(d.holdingProfit),'已登记税后分红':money(d.dividends),'范围内总收益':money(d.totalProfit)})) {
      const box = node('div','');
      box.append(node('small',title),node('b',value));
      stats.append(box);
    }
    const valuation = d.records.find(x => x.note.kind==='VALUE');
    el('scope').textContent = '缺少有效持仓市值时不计算持有及总收益。' +
      (valuation ? '最近估值日 ' + valuation.note.date + '。' : '') + '分红仅统计本人已登记到账金额。持仓不自动叠加到账户月度余额。';
    for (const key of ['fills','notes','groups']) el(key).replaceChildren();
    for (const t of d.trades) {
      const item = node('article','');
      const head = node('div','','row');
      head.append(node('b',label(t)),action('修订成交',()=>editTrade(t)));
      const plan = catalog.plans.find(p => p.id===t.ruleId);
      item.append(head,node('p','成交价 ' + t.price + ' ' + currency() + ' · 佣金 ' + money(t.commission) +
        ' · 其他税费 ' + money(t.otherFee) + ' · 净额 ' + money(t.net) + ' · 做 T 占用 ' + (d.used[t.id]||'0') +
        (plan ? ' · 定投 ' + plan.name + ' ' + t.planMonth : '') + (t.memo ? '\n'+t.memo : '')));
      el('fills').append(item);
    }
    for (const {note:n,pairing:p} of d.records) {
      const item = node('article','');
      const head = node('div','','row');
      head.append(node('b',n.date + ' · ' + kinds[n.kind] + (n.amount!=null ? ' '+money(n.amount) : '')),
        action('修订记录',()=>editNote(n.kind,n)));
      item.append(head);
      if (n.kind==='T') {
        item.append(node('p',p ? '已配 ' + p.matched + ' · 未配 ' + p.unmatched + ' · 已配费用 ' + money(p.fees) +
          ' · 净差额 ' + (p.difference===null?'待配对':money(p.difference)) : '已解除关联'));
        for (const [key,qty] of Object.entries(n.legs)) item.append(node('p',label(d.trades.find(t=>t.id===key)) + ' · 关联 ' + qty));
        for (const match of p?.matches || []) {
          const buy = d.trades.find(t=>t.id===match.buyId), sell = d.trades.find(t=>t.id===match.sellId);
          item.append(node('p','买 ' + buy.time + ' / 卖 ' + sell.time + ' · 配对 ' + match.quantity + ' · 含费差额 ' + money(match.difference)));
        }
      }
      for (const [name,text] of [['事实',n.facts],['判断',n.judgment],['计划',n.plan]]) if (text) item.append(node('p',name+' · '+text));
      el(n.kind==='T'?'groups':'notes').append(item);
    }
    for (const key of ['fills','notes','groups']) if (!el(key).childElementCount) el(key).append(node('p','暂无记录。'));
  }

  // UUID 在表单生命周期内固定；提交冲突不自动重试或覆盖他人修改。
  function openDialog(dialog,item) {
    editing = item || {id:crypto.randomUUID()};
    dialog.querySelector('[role=status]').textContent = '';
    dialog.showModal();
  }
  async function save(dialog,path,body) {
    if (busy) return;
    busy = true;
    const status = dialog.querySelector('[role=status]');
    status.textContent = '正在核对并保存…';
    dialog.querySelectorAll('button').forEach(b=>b.disabled=true);
    try {
      await api(path,body);
      dialog.close();
      if (dialog===el('tradeDialog')) changes.postMessage('investment');
      await refresh(el('account').value,dialog===el('bookDialog') ? editing.id : detail.book.id);
    } catch (error) {
      status.textContent = error.status===409 ? '版本、关联数量或唯一键冲突，请刷新后核对。' :
        error.status===400 ? '请核对账户有效期、成交顺序、期初、可卖数量、费用和定投月份。' : '保存结果未确认，请刷新核对。';
    } finally {
      busy = false;
      dialog.querySelectorAll('button').forEach(b=>b.disabled=false);
    }
  }
  for (const dialog of document.querySelectorAll('dialog')) {
    dialog.oncancel = evt => { if (busy) evt.preventDefault(); };
    dialog.querySelector('[data-close]').onclick = () => dialog.close();
  }
  el('create').onclick = () => {
    el('bookForm').reset();
    el('accountName').textContent = el('account').selectedOptions[0].textContent;
    openDialog(el('bookDialog'));
  };
  el('bookForm').onsubmit = event => {
    event.preventDefault();
    const values = Object.fromEntries(new FormData(event.target));
    save(el('bookDialog'),'/'+editing.id,{...values,accountId:el('account').value});
  };

  // 使用整数乘积预览原币成交额，不用浮点值提交结算。费率只作提示，不填入实际费项。
  function preview() {
    const decimal = raw => /^[0-9]{1,20}([.][0-9]{1,8})?$/.test(raw);
    if (!decimal(f.quantity.value) || !decimal(f.price.value)) {
      el('preview').textContent = '填写数量和成交价后预览原币金额。';
      return;
    }
    const scaled = raw => BigInt(raw.split('.')[0] + (raw.split('.')[1]||'').padEnd(8,'0'));
    const product = scaled(f.quantity.value)*scaled(f.price.value);
    const gross = product.toString().padStart(17,'0');
    const market = detail.book.market;
    const rate = market==='HK' ? 30n : 12n;
    const cents = (product*rate+5000000000000000000n)/10000000000000000000n;
    const estimate = market==='FUND' ? '' : ' · 参考佣金约 ' + (cents/100n) + '.' + String(cents%100n).padStart(2,'0') + ' ' + currency() + '（未核对最低收费）';
    el('preview').textContent = '成交金额 ' + gross.slice(0,-16) + '.' + (gross.slice(-16).replace(/0+$/,'')||'00') + ' ' + currency() + estimate + '。请核对全部实际费用。';
  }
  function planFields() {
    f.ruleId.disabled = f.side.value!=='BUY';
    if (f.ruleId.disabled) f.ruleId.value='';
    f.planMonth.disabled = !f.ruleId.value;
    f.planMonth.required = !!f.ruleId.value;
    if (!f.ruleId.value) f.planMonth.value='';
  }
  f.side.onchange = f.ruleId.onchange = planFields;
  f.quantity.oninput = f.price.oninput = preview;
  function editTrade(t) {
    form.reset();
    el('tradeTitle').textContent = (t?'修订 · ':'录入 · ') + symbol(detail.book);
    f.ruleId.replaceChildren(new Option('非定投',''));
    const seen = new Set();
    for (const plan of catalog.plans) {
      if (!seen.has(plan.id)) f.ruleId.add(new Option(plan.name,plan.id));
      seen.add(plan.id);
    }
    for (const key of ['side','time','order','quantity','price','commission','otherFee','ruleId','planMonth','memo'])
      if (t) f[key].value = t[key] ?? '';
    const hk = detail.book.market==='HK';
    el('priceLabel').querySelector('span').textContent = '成交价（'+currency()+'）';
    el('netLabel').hidden = !hk;
    f.net.required = hk;
    f.net.value = hk && t ? t.net : '';
    el('reasonLabel').hidden = !t;
    f.reason.required = !!t;
    planFields();
    preview();
    openDialog(el('tradeDialog'),t);
  }
  form.onsubmit = event => {
    event.preventDefault();
    const values = Object.fromEntries(new FormData(form));
    save(el('tradeDialog'),'/'+detail.book.id+'/trades/'+editing.id,{
      ...values,order:Number(f.order.value),ruleId:f.ruleId.value,planMonth:f.planMonth.value,
      bookRevision:detail.book.revision,version:editing.version ?? -1
    });
  };

  // 做 T 由用户逐笔输入占用量，单边可留待后续追加，清空原有关联可解除。
  function editNote(kind,n) {
    record.reset();
    const numeric = ['VALUE','DIVIDEND'].includes(kind);
    el('recordTitle').textContent = symbol(detail.book) + ' · ' + kinds[kind];
    const choices = !n && kind==='DECISION' ? ['DECISION','HOLD','EXIT'] : [kind];
    r.kind.replaceChildren(...choices.map(k=>new Option(kinds[k],k)));
    r.date.value = n?.date || today;
    r.date.max = today;
    for (const key of ['facts','judgment','plan','amount']) r[key].value = n?.[key] || '';
    el('amountLabel').hidden = !numeric;
    r.amount.required = r.facts.required = numeric;
    el('amountLabel').querySelector('span').textContent = kinds[kind]+'（人民币）';
    el('legs').replaceChildren();
    if (kind==='T') {
      for (const trade of detail.trades) {
        const line = node('label',label(trade)+' · 各组共占用 '+(detail.used[trade.id]||'0'),'allocation');
        const input = document.createElement('input');
        input.dataset.trade = trade.id;
        input.inputMode = 'decimal';
        input.placeholder = '本组关联数量，留空不关联';
        input.value = n?.legs[trade.id] || '';
        line.append(input);
        el('legs').append(line);
      }
    }
    el('recordHint').textContent = kind==='T' ? '手选同一档案的成交与数量，可跨日、单边或部分配对。修订时清空全部数量可解除关联。请至少填写一项复盘。' :
      numeric ? '请核对实际到账金额或当日收盘后人民币总市值，填写来源。' : '至少填写一项，保留当时的事实与判断。';
    openDialog(el('recordDialog'),n);
  }
  record.onsubmit = event => {
    event.preventDefault();
    const legs = {};
    for (const input of el('legs').querySelectorAll('input')) if (input.value) legs[input.dataset.trade] = input.value;
    save(el('recordDialog'),'/'+detail.book.id+'/records/'+editing.id,{
      ...Object.fromEntries(new FormData(record)),legs,revision:editing.revision||0,bookRevision:detail.book.revision
    });
  };
  el('account').onchange = () => { el('search').value=''; filter(); };
  el('symbol').onchange = selectBook;
  el('search').oninput = () => filter();
  // 新建账户或定投计划后提示重新加载，避免静默清空用户草稿。
  for (const name of ['invest-balances','invest-cashflow']) {
    const channel = new BroadcastChannel(name);
    channel.onmessage = event => {
      if (event.data==='changed') el('message').textContent='财务账本已更新，请刷新获取最新证券账户和定投计划。';
    };
  }
  el('refresh').onclick = () => refresh();
  el('trade').onclick = () => editTrade();
  el('pair').onclick = () => editNote('T');
  el('review').onclick = () => editNote('DECISION');
  el('dividend').onclick = () => editNote('DIVIDEND');
  el('value').onclick = () => editNote('VALUE');
  refresh();
})();
