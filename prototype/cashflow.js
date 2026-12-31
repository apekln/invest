// HTTPS 使用本人接口，离线文件保留独立草图。动态内容统一按文本写入。
(() => {
  if (location.protocol !== 'https:') return;
  document.title = '本人收支 · Invest';
  document.querySelector('header nav a').textContent = '财务概览';
  const main = document.querySelector('main');
  main.innerHTML = `
    <style>
      #cashArea{border:0;margin:0;padding:0;min-width:0}
      #cashArea .row{flex-wrap:wrap;overflow-wrap:anywhere}
      #cashArea .row>span{flex:1;min-width:100px;white-space:pre-line}
      #cashArea form .actions{margin-top:14px}
      #cashArea .field-grid>*{min-width:0}
      #cashArea label>*{display:block;width:100%;margin-top:5px}
      #cashArea button:disabled{opacity:.5}
      #cashArea .entry{font-size:14px}
      #cashMessage{min-height:24px;color:#895022}
    </style>
    <h1>收支录入</h1>
    <div class="muted">本人账本 · 人民币 · 月汇总含已登记的固定计划，下方分别列出固定项目与单次明细</div>
    <p id="cashMessage" role="status"></p>
    <fieldset id="cashArea">
      <div class="row"><div class="actions"><input type="month" id="cashMonth" aria-label="账本月份" min="1000-01" max="9999-12" required>
      <button id="refreshCash">刷新</button></div><b id="cashTotals"></b></div>
      <div class="grid" style="margin-top:16px">
        <section class="card"><h2 id="entryTitle">新增收支</h2>
          <form id="singleForm" autocomplete="off"><div class="field-grid">
            <label>类型<select id="entryCategory" required></select></label>
            <label>具体名称<input id="entryName" maxlength="100" required></label>
            <label>金额（元）<input id="entryAmount" inputmode="decimal" pattern="[0-9]{1,20}([.][0-9]{1,8})?" required></label>
            <label>发生日期<input id="entryDate" type="date" min="1000-01-01" max="9999-12-31" required></label>
            <label class="full">备注（选填）<input id="entryNote" maxlength="300"></label>
          </div><div class="actions"><button class="primary" id="saveEntry">保存收支</button>
            <button type="button" id="cancelEntry">清空</button></div></form>
        </section>
        <section class="card"><h2>分类管理</h2>
          <form id="typeForm" autocomplete="off"><div class="field-grid">
            <label>方向<select id="typeDirection"><option value="EXPENSE">支出</option><option value="INCOME">收入</option></select></label>
            <label>类型名称<input id="typeName" placeholder="例如餐饮、工资" maxlength="80" required></label>
          </div><div class="actions"><button class="primary" id="saveType">新增分类</button>
            <button type="button" id="cancelType" hidden>取消</button></div></form>
          <div id="typeList"></div>
        </section>
        <section class="card full" id="fixedSection">
          <div class="row"><h2>本月固定收支</h2><button id="newFixed">新增固定项目</button></div>
          <p class="muted">月初计入，预计日过后由系统认定，未经银行核实。短月取月末。定投按关联买入的实际成交月计入。请勿重复录入单次流水。</p>
          <div id="fixedList"></div>
          <form id="fixedForm" hidden autocomplete="off">
            <h3 id="fixedTitle"></h3>
            <div class="field-grid">
              <label>类型<select id="fixedCategory" required></select></label>
              <label>具体名称<input id="fixedName" maxlength="100" required></label>
              <label>每月金额（元）<input id="fixedAmount" inputmode="decimal" pattern="[0-9]{1,20}([.][0-9]{1,8})?" required></label>
              <label>预计日（1–31）<input id="fixedDay" type="number" min="1" max="31" required></label>
              <label>生效月<input id="fixedStart" type="month" required min="1000-01" max="9999-12"></label>
              <label>结束月（含，可留空）<input id="fixedEnd" type="month" min="1000-01" max="9999-12"></label>
              <label>用途<select id="fixedKind"><option value="normal">普通收支</option><option value="investment">定投安排（仅支出）</option></select></label>
            </div>
            <p class="muted" id="versionHint"></p>
            <div class="actions"><button class="primary" id="saveFixed">保存规则</button><button type="button" id="cancelFixed">取消</button></div>
          </form>
          <form id="adjustForm" hidden autocomplete="off">
            <h3 id="adjustTitle"></h3>
            <div class="field-grid">
              <label>仅本月<select id="adjustAction"><option value="ADJUST">调整金额</option><option value="SKIP"></option></select></label>
              <label>本月金额（元）<input id="adjustAmount" inputmode="decimal" pattern="[0-9]{1,20}([.][0-9]{1,8})?" required></label>
              <label class="full">原因<input id="adjustReason" required maxlength="300"></label>
            </div>
            <div class="actions"><button class="primary" id="saveAdjust">保存本月例外</button><button type="button" id="cancelAdjust">取消</button></div>
          </form>
        </section>
        <section class="card full"><h2>本月单次明细</h2><div id="entryList"></div></section>
      </div>
    </fieldset>`;
  const el = id => document.getElementById(id);
  const today = new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date());
  const channel = new BroadcastChannel('invest-cashflow');
  const label = c => (c.direction === 'INCOME' ? '收入' : '支出') + ' · ' + c.name + (c.active ? '' : '（已停用）');
  let categories = [], entry, type;
  el('cashMonth').value = today.slice(0,7);
  function message(text) { el('cashMessage').textContent = text; }
  function action(text, fn) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = text;
    button.onclick = fn;
    return button;
  }
  function row(list, text, ...buttons) {
    const line = document.createElement('div');
    line.className = 'entry row';
    const description = document.createElement('span');
    description.textContent = text;
    line.append(description, ...buttons);
    el(list).append(line);
  }
  function options(selected) {
    const select = el('entryCategory');
    select.replaceChildren(new Option('请选择收支类型',''));
    for (const c of categories) {
      if (c.active || c.id === entry?.categoryId) select.add(new Option(label(c), c.id));
    }
    select.value = selected || '';
  }
  function editEntry(item) {
    entry = item || {id:crypto.randomUUID(), revision:0};
    el('entryTitle').textContent = item ? '修订单次收支' : '新增收支';
    el('cancelEntry').textContent = item ? '取消修订' : '清空';
    options(entry.categoryId);
    el('entryName').value = entry.name || '';
    el('entryAmount').value = entry.amount || '';
    const month = el('cashMonth').value;
    el('entryDate').value = entry.occurredOn || (today.startsWith(month) ? today : month + '-01');
    el('entryNote').value = entry.note || '';
    if (item) el('entryName').focus();
  }
  function editType(item) {
    type = item || {id:crypto.randomUUID(), revision:0, active:true};
    el('typeName').value = type.name || '';
    el('typeDirection').disabled = !!item;
    el('typeDirection').value = type.direction || 'EXPENSE';
    el('saveType').textContent = item ? '保存改名' : '新增分类';
    el('cancelType').hidden = !item;
    if (item) el('typeName').focus();
  }
  let fixed;
  function closeFixed() {
    el('fixedForm').hidden = el('adjustForm').hidden = true;
  }
  function editFixed(item, ending = false) {
    closeFixed();
    fixed = item || {id:crypto.randomUUID(), revision:0};
    el('fixedTitle').textContent = !item ? '新增固定项目' : ending ? '设置结束月' : '从指定月份调整计划';
    const select = el('fixedCategory');
    select.replaceChildren(new Option('请选择收支类型',''));
    for (const c of categories) {
      if (c.active || c.id === fixed.categoryId) select.add(new Option(label(c), c.id));
    }
    select.value = fixed.categoryId || '';
    el('fixedName').value = fixed.name || '';
    el('fixedKind').value = fixed.investment ? 'investment' : 'normal';
    select.disabled = el('fixedName').disabled = el('fixedKind').disabled = !!item;
    el('fixedDay').value = fixed.expectedDay || 1;
    el('fixedAmount').value = fixed.planned || '';
    const month = el('cashMonth').value;
    const start = el('fixedStart');
    start.value = ending ? fixed.start : month;
    start.min = fixed.start || '1000-01';
    if (item && !ending) {
      start.value = fixed.start;
      start.stepUp();
      start.min = start.value;
      if (month > start.value) start.value = month;
    }
    start.disabled = el('fixedDay').disabled = el('fixedAmount').disabled = ending;
    el('fixedEnd').value = ending ? month : fixed.end || '';
    el('versionHint').textContent = ending ? '结束月后停止计入。不能截断已有例外。' :
      item ? '新金额和预计日从生效月起执行，之前月份不变。单月调整请用本月例外。' : '';
    el('fixedForm').hidden = false;
    (ending ? el('fixedEnd') : item ? el('fixedAmount') : select).focus();
  }
  function adjust(item, skipLabel) {
    closeFixed();
    fixed = item;
    el('adjustTitle').textContent = el('cashMonth').value + ' · ' + item.name;
    el('adjustAction').options[1].textContent = skipLabel;
    el('adjustAction').value = item.status === 'SKIPPED' ? 'SKIP' : 'ADJUST';
    el('adjustAction').onchange();
    el('adjustAmount').value = item.status === 'SKIPPED' ? item.planned : item.effective;
    el('adjustReason').value = item.reason || '';
    el('adjustForm').hidden = false;
    el('adjustAction').focus();
  }
  function renderFixed(items) {
    closeFixed();
    el('fixedList').replaceChildren();
    if (!items.length) row('fixedList','本月暂无有效固定项目。');
    for (const item of items) {
      const category = categories.find(c => c.id === item.categoryId);
      const skip = category.direction === 'INCOME' ? '未到账' : '未发生';
      const status = {AUTO:'系统认定', EXPECTED:'预计', PENDING:'定投待成交', LINKED:'已关联定投', ADJUSTED:'手动调整', SKIPPED:skip};
      const buttons = [];
      if (!item.investment) buttons.push(action('本月例外', () => adjust(item, skip)));
      if (item.reason) buttons.push(action('恢复计划', () => save('fixed',item,{action:'RESTORE'})));
      if (item.latest) {
        if (item.start !== item.end && item.start !== '9999-12') buttons.push(action('变更计划', () => editFixed(item)));
        buttons.push(action('设置结束月', () => editFixed(item, true)));
      }
      const effective = item.effective === null ? '暂不计入' : (item.investment ? '关联净支出（按成交月计）¥' : '计入 ¥') + item.effective;
      row('fixedList', [label(category),item.name,status[item.status],effective,
        '计划 ¥' + item.planned + ' · 预计 ' + item.due,
        item.start + ' 至 ' + (item.end || '长期'),item.reason].filter(Boolean).join('　'), ...buttons);
    }
  }
  el('newFixed').onclick = () => editFixed();
  el('cancelFixed').onclick = el('cancelAdjust').onclick = closeFixed;
  el('adjustAction').onchange = () => { el('adjustAmount').disabled = el('adjustAction').value === 'SKIP'; };
  el('fixedForm').onsubmit = event => {
    event.preventDefault();
    const values = {amount:el('fixedAmount').value, expectedDay:Number(el('fixedDay').value),
      start:el('fixedStart').value, end:el('fixedEnd').value};
    if (!fixed.revision) Object.assign(values,{name:el('fixedName').value,categoryId:el('fixedCategory').value,
      investment:el('fixedKind').value === 'investment'});
    if (values.end && values.end < values.start) return message('结束月不能早于生效月。');
    save('fixed', fixed, values);
  };
  el('adjustForm').onsubmit = event => {
    event.preventDefault();
    const values = {action:el('adjustAction').value,reason:el('adjustReason').value};
    if (values.action === 'ADJUST') values.amount = el('adjustAmount').value;
    save('fixed', fixed, values);
  };
  function render(data) {
    categories = data.categories;
    renderFixed(data.fixed);
    el('cashTotals').textContent = '收入 ¥' + data.income + '　支出 ¥' + data.expense;
    el('typeList').replaceChildren();
    if (!categories.length) row('typeList','请先创建收入或支出分类。');
    for (const c of categories) {
      row('typeList', label(c), action('改名', () => editType(c)),
        action(c.active ? '停用' : '启用', () => save('categories', c, {
          direction:c.direction, name:c.name, active:!c.active
        })));
    }
    el('entryList').replaceChildren();
    if (!data.entries.length) row('entryList','本月暂无单次记录。');
    const names = new Map(categories.map(c => [c.id,label(c)]));
    for (const e of data.entries) {
      row('entryList', [e.occurredOn, names.get(e.categoryId), e.name, '¥' + e.amount, e.note].filter(Boolean).join('　'),
        action('修订', () => editEntry(e)));
    }
  }
  // 投资成交可能改变计划进度。只更新展示，保留正在填写的单次收支和分类表单。
  channel.onmessage = async event => {
    if (event.data !== 'investment') return;
    const month = el('cashMonth').value;
    const editing = () => el('cashArea').disabled || !el('fixedForm').hidden || !el('adjustForm').hidden;
    if (editing()) return message('投资记录已更新，请在编辑完成后刷新。');
    try {
      const response = await request('?month=' + encodeURIComponent(month));
      if (!response.ok) throw new Error();
      const data = await response.json();
      if (month !== el('cashMonth').value || editing()) return;
      el('cashTotals').textContent = '收入 ¥' + data.income + '　支出 ¥' + data.expense;
      renderFixed(data.fixed);
    } catch {
      console.warn('Investment expense refresh failed');
      message('投资记录已更新，请刷新核对支出。');
    }
  };
  const base = '/api/finance/cashflow';
  async function request(path, body) {
    return window.investFetch(base + path, {cache:'no-store',credentials:'same-origin',signal:AbortSignal.timeout(15000),
      ...(body && {method:'PUT',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})});
  }
  async function load(saved = '') {
    const month = el('cashMonth').value;
    el('cashArea').disabled = true;
    el('cashTotals').textContent = '';
    el('fixedSection').hidden = true;
    el('entryList').replaceChildren();
    el('typeList').replaceChildren();
    message('正在读取…');
    try {
      if (!el('cashMonth').checkValidity() || !month) throw new Error();
      const response = await request('?month=' + encodeURIComponent(month));
      if (!response.ok) throw new Error();
      render(await response.json());
      el('fixedSection').hidden = false;
      if (saved === 'categories') options(el('entryCategory').value);
      else editEntry();
      if (saved !== 'entries') editType();
      message(saved ? '已保存。' : '');
      el('singleForm').hidden = el('typeForm').hidden = false;
    } catch {
      el('singleForm').hidden = el('typeForm').hidden = true;
      message((saved ? '已保存。' : '') + '无法读取账本，请选择有效月份并刷新。');
    } finally { el('cashArea').disabled = false; }
  }
  async function save(kind, item, values) {
    if (el('cashArea').disabled) return;
    el('cashArea').disabled = true;
    message('正在保存…');
    try {
      const suffix = values.action ? '/overrides/' + el('cashMonth').value : '';
      const response = await request('/' + kind + '/' + item.id + suffix, {...values, revision:item.revision});
      if (response.status === 409) return message('请刷新核对重名、重复提交或版本冲突。结束月不能截断后续例外。');
      if (response.status === 400) return message('请检查分类状态、名称、正数金额和日期。');
      if (response.status !== 204) throw new Error();
      if (kind === 'fixed' && values.start) {
        el('cashMonth').value = item.start === values.start ? (values.end || el('cashMonth').value) : values.start;
      }
      if (kind === 'entries') el('cashMonth').value = values.occurredOn.slice(0,7);
      channel.postMessage('changed');
      await load(kind);
    } catch { message('保存结果未确认，请刷新核对后再操作。'); }
    finally { el('cashArea').disabled = false; }
  }
  el('typeForm').onsubmit = event => {
    event.preventDefault();
    save('categories', type, {direction:el('typeDirection').value,name:el('typeName').value,active:type.active});
  };
  el('singleForm').onsubmit = event => {
    event.preventDefault();
    save('entries', entry, {categoryId:el('entryCategory').value,name:el('entryName').value,
      amount:el('entryAmount').value,occurredOn:el('entryDate').value,note:el('entryNote').value});
  };
  el('cancelEntry').onclick = () => editEntry();
  el('cancelType').onclick = () => editType();
  el('cashMonth').onchange = el('refreshCash').onclick = () => load();
  load();
})();
