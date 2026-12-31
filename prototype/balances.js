// 本人余额不接入演示助手，不写入浏览器存储，日志只保留固定操作和请求编号。
(() => {
  const el = id => document.getElementById(id);
  if (location.protocol !== 'https:') {
    el('message').textContent = '请从本机 HTTPS 服务登录后查看本人余额。';
    el('refresh').disabled = el('month').disabled = true;
    return;
  }
  const kinds = {BANK:'银行卡',SECURITIES:'证券账户',ALIPAY:'支付宝',WECHAT:'微信',FUND:'独立基金',CASH:'现金',LOAN:'贷款',CREDIT:'信用卡'};
  const banks = ['中国工商银行','中国农业银行','中国银行','中国建设银行','交通银行','中国邮政储蓄银行','招商银行',
    '平安银行','浦发银行','兴业银行','中信银行','中国光大银行','中国民生银行','广发银行'];
  const labels = {amount:'账户总额',cash:'现金余额',holding:'非基金持仓市值',fund:'所属基金市值',principal:'未还本金',interest:'未还利息'};
  const states = {CONFIRMED:'已确认',PENDING:'待确认',MISSING:'未记录'};
  const modes = {DETAIL:'明细汇总',TOTAL:'账户总额',DEBT:'本金与利息'};
  const debt = kind => ['LOAN','CREDIT'].includes(kind);
  const today = new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date());
  // 仅格式化整数段，避免大额或高精度小数转为浮点数。
  function money(value) {
    if (value == null) return '未记录';
    const [whole,fraction] = value.split('.');
    return '¥' + whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (fraction ? '.' + fraction : '');
  }
  // 仅广播失效通知，其他页面按自身会话重新读取。
  const updates = new BroadcastChannel('invest-balances');
  const base = '/api/finance/balances';
  let editing, selected, busy = false, customBanks = [];
  el('month').max = el('start').max = el('month').value = today.slice(0,7);
  for (const [key,title] of Object.entries(kinds)) el('kind').add(new Option(title,key));

  // 禁止并行提交及读取时切换月份。失败后保留表单，允许核对后重试。
  function lock(value) {
    busy = value;
    el('month').disabled = el('refresh').disabled = value;
    document.querySelectorAll('dialog button').forEach(button => button.disabled = value);
  }
  for (const dialog of document.querySelectorAll('dialog')) {
    dialog.oncancel = event => { if (busy) event.preventDefault(); };
    dialog.querySelector('[data-close]').onclick = () => dialog.close();
  }

  // 响应内容不进入日志，401 由共享会话模块清空整个工作台。
  async function request(path, body) {
    const response = await window.investFetch(base + path, {credentials:'same-origin',cache:'no-store',
      signal:AbortSignal.timeout(15000), ...(body && {method:'PUT',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})});
    if (!response.ok) {
      console.warn('Balance request failed',response.status,response.headers.get('X-Request-Id'));
      const error = new Error();
      error.status = response.status;
      throw error;
    }
    return body ? null : response.json();
  }

  // 余额全部由后端按十进制汇总，浏览器只展示文本。
  function node(tag, text, css) {
    const n = document.createElement(tag);
    n.textContent = text;
    if (css) n.className = css;
    return n;
  }
  function button(text, fn, css) {
    const b = node('button',text,css);
    b.onclick = fn;
    return b;
  }
  function breakdown(snapshot) {
    return Object.entries(snapshot.values).map(([key,value]) => labels[key] + ' ' + money(value)).join(' · ');
  }

  // 将上月值和本月已确认值分开标示，未保存时不参与任何合计。
  function renderRow(row) {
    const {account:a, current:c, previous:p, status} = row;
    const card = document.createElement('article');
    card.append(node('h3',a.name + (a.bank ? ' · ' + a.bank : '')));
    card.append(node('p',a.start + ' 至 ' + (a.end || '长期') + ' · 人民币'));
    const line = node('div','','bar');
    line.append(node('b',c ? money(c.total) : p ? '上月 ' + money(p.total) : '未记录'),
      node('span',states[status],c ? 'state done' : 'state'));
    card.append(line);
    if (c || p) card.append(node('p',breakdown(c || p)));
    if (c) {
      const time = new Date(c.confirmedSeconds * 1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'});
      card.append(node('p',c.date + ' · ' + c.source),node('p','确认时间 ' + time + ' · 第 ' + c.revision + ' 版'));
    }
    const actions = node('div','','bar');
    actions.append(button('编辑账户', () => editAccount(a)),button(c ? '修订余额' : p ? '核对上月值' : '录入余额',
      () => editBalance(row),'primary'));
    card.append(actions);
    return card;
  }

  // 先分资产和负债，再按类别列出具体账户。仅复用本人已登记的补充银行。
  function render(view) {
    customBanks = view.rows.map(r => r.account.bank).filter(Boolean);
    for (const key of ['assets','liabilities','net']) el(key).textContent = money(view[key]);
    if (view.net == null) el('net').textContent = '暂不计算';
    el('progress').textContent = view.rows.length ?
      '共 ' + view.rows.length + ' 户 · 待确认 ' + view.pending + ' 户 · 未记录 ' + view.missing + ' 户' +
      (view.mixedDates ? ' · 余额日期不一致，请核对。' : '') : '该月暂无账户，请先新增账户。';
    for (const list of ['assetList','debtList']) {
      const host = el(list);
      host.replaceChildren();
      for (const kind of Object.keys(kinds)) {
        if (debt(kind) !== (list === 'debtList')) continue;
        const rows = view.rows.filter(r => r.account.kind === kind);
        if (rows.length) host.append(node('h3',kinds[kind],'groupTitle'), ...rows.map(renderRow));
      }
      if (!host.childElementCount) host.append(node('p','暂无登记'));
    }
    el('report').hidden = false;
  }

  // 每次保存后从数据库重读，禁止把本地输入当成确认成功的结果。
  async function load(saved = false) {
    el('report').hidden = true;
    el('newAccount').disabled = true;
    if (!el('month').reportValidity()) return;
    lock(true);
    el('message').textContent = '正在读取…';
    try {
      render(await request('?month=' + encodeURIComponent(el('month').value)));
      el('newAccount').disabled = false;
      el('message').textContent = saved ? '已保存。' : '';
    } catch {
      console.warn('Balance view unavailable');
      el('message').textContent = (saved ? '已保存。' : '') + '无法读取账本，请刷新。';
    } finally { lock(false); }
  }

  // 更新账户与确认快照均带版本号，冲突时要求重新查看数据库中的当前状态。
  async function save(dialog, path, body, month) {
    if (busy) return;
    lock(true);
    const message = dialog.querySelector('[role=status]');
    message.textContent = '正在保存…';
    try {
      await request('/accounts/' + path,body);
      updates.postMessage('changed');
      dialog.close();
      el('month').value = month;
    } catch (error) {
      console.warn('Balance save incomplete');
      message.textContent = error.status === 409 ? '账户重名、版本冲突或结束月会截断已确认余额，请关闭并刷新核对。' :
        error.status === 400 ? '请检查名称、月份、日期和各项非负金额。' : '保存结果未确认，请刷新核对。';
      return;
    } finally { lock(false); }
    await load(true);
  }

  // 银行仅保存机构名称，其他账户绝不提交银行字段值。
  function bankFields() {
    const bank = el('kind').value === 'BANK';
    el('bankLabel').hidden = !bank;
    el('customLabel').hidden = !bank || el('bank').value !== 'OTHER';
    el('custom').required = !el('customLabel').hidden;
  }
  el('kind').onchange = el('bank').onchange = bankFields;

  // 已建账户不可跨类别或改变生效起点，结束月后不再带出。
  function editAccount(account) {
    editing = account || {id:crypto.randomUUID(),revision:0};
    el('accountTitle').textContent = account ? '编辑账户' : '新增账户';
    el('kind').value = editing.kind || 'BANK';
    el('kind').disabled = el('start').disabled = !!account;
    el('start').value = editing.start || el('month').value;
    el('end').value = editing.end || '';
    el('name').value = editing.name || '';
    el('bank').replaceChildren(...[...new Set([...banks,...customBanks])].map(b => new Option(b,b)),new Option('其他银行','OTHER'));
    el('bank').value = editing.bank || banks[0];
    el('custom').value = '';
    bankFields();
    el('accountDialog').querySelector('[role=status]').textContent = '';
    el('accountDialog').showModal();
  }
  el('accountForm').onsubmit = event => {
    event.preventDefault();
    const kind = el('kind').value;
    const bank = kind === 'BANK' ? (el('bank').value === 'OTHER' ? el('custom').value : el('bank').value) : '';
    const start = el('start').value, end = el('end').value;
    const month = el('month').value;
    save(el('accountDialog'),editing.id,{kind,bank,start,end,name:el('name').value,currency:'CNY',revision:editing.revision},
      month < start ? start : end && month > end ? end : month);
  };

  // 重建互斥表单。切换口径不复制旧金额，未持有的明细也需要本人显式填零。
  function components() {
    const kind = selected.account.kind, mode = el('mode').value;
    const source = selected.current || selected.previous;
    const values = source?.mode === mode ? source.values : {};
    const fields = mode === 'DEBT' ? ['principal','interest'] : mode === 'TOTAL' ? ['amount'] :
      kind === 'SECURITIES' ? ['cash','holding','fund'] : ['cash','fund'];
    el('hint').textContent = mode === 'DEBT' ? '按未还本金加未还利息计入。请勿把已含利息的欠款总额填入本金。' :
      mode === 'DETAIL' ? '基金与其他持仓分别录入，没有的项目请填 0。' : '仅录入本账户合计，已包含的基金和持仓请勿另行建账。';
    el('components').replaceChildren();
    for (const field of fields) {
      const label = node('label',labels[field] + '（元）');
      const input = document.createElement('input');
      input.name = field;
      input.inputMode = 'decimal';
      input.pattern = '[0-9]{1,20}([.][0-9]{1,8})?';
      input.required = true;
      input.value = values[field] ?? '';
      label.append(input);
      el('components').append(label);
    }
  }
  el('mode').onchange = components;

  // 带出金额但不沿用上月日期或来源。日期默认本月今日或历史月末。
  function editBalance(row) {
    selected = row;
    const {account:a,current:c,previous:p} = row;
    const month = el('month').value;
    el('balanceTitle').textContent = month + ' · ' + a.name;
    el('previous').textContent = p ? '上月 ' + p.date + ' · ' + breakdown(p) : '上月未记录，请逐项核对。';
    const choices = debt(a.kind) ? ['DEBT'] : ['SECURITIES','ALIPAY','WECHAT','BANK'].includes(a.kind) ?
      (a.kind === 'SECURITIES' ? ['DETAIL','TOTAL'] : ['TOTAL','DETAIL']) : ['TOTAL'];
    el('mode').replaceChildren(...choices.map(key => new Option(modes[key],key)));
    el('mode').value = c?.mode || p?.mode || choices[0];
    components();
    const [year,number] = month.split('-').map(Number);
    el('date').min = month + '-01';
    el('date').max = month === today.slice(0,7) ? today : new Date(Date.UTC(year,number,0)).toISOString().slice(0,10);
    el('date').value = c?.date || el('date').max;
    el('source').value = c?.source || '本人核对';
    el('balanceDialog').querySelector('[role=status]').textContent = '';
    el('balanceDialog').showModal();
  }
  el('balanceForm').onsubmit = event => {
    event.preventDefault();
    const month = el('month').value;
    const values = Object.fromEntries([...el('components').querySelectorAll('input')].map(input => [input.name,input.value]));
    save(el('balanceDialog'),selected.account.id + '/' + month,{
      accountRevision:selected.account.revision, revision:selected.current?.revision || 0,
      previousRevision:selected.previous?.revision || 0, mode:el('mode').value,
      date:el('date').value,source:el('source').value,values
    },month);
  };
  el('newAccount').onclick = () => editAccount();
  el('month').onchange = el('refresh').onclick = () => load();
  load();
})();
