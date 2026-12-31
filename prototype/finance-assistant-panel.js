/* 当前仅提供基于会话的本人支出只读工具，不模拟后台任务。 */
(() => {
  'use strict';
  const targetNames = location.pathname.endsWith('/finance.html') ? [['main','页内助手',false]] :
    [['#tasks','任务入口',false],['#execution','执行入口',true],['#workflow','工作流入口',true]];
  const today = () => {
    const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date()).map(p=>[p.type,p.value]));
    return `${parts.year}-${parts.month}-${parts.day}`;
  };
  const money = value => value == null ? '未记录' : '¥ ' + value.replace(/(\.\d*?)0+$/,'$1').replace(/\.$/,'');
  const format = data => {
    const compare = data.percentStatus==='AVAILABLE' ? `差额 ${money(data.deltaAmount)}（${data.deltaPercent}%）` :
      data.percentStatus==='ZERO_BASE' ? '上期为零，无法计算比例' : '至少一期未记录，无法比较';
    return `本期 ${data.current.start} 至 ${data.current.end}：${money(data.current.amount)}\n上期 ${data.previous.start} 至 ${data.previous.end}：${money(data.previous.amount)}\n${compare}。\n已登记人民币支出，含固定计划；关联定投按实际成交月净支出计入。`;
  };
  async function query(date) {
    if (location.protocol !== 'https:') throw new Error('请通过 HTTPS 登录后使用本人支出查询。');
    let response;
    try {
      response = await (globalThis.investFetch || fetch)('/api/assistant/finance/expense-comparison?' + new URLSearchParams({asOf:date}),
        {credentials:'same-origin',cache:'no-store'});
    } catch (_) { throw new Error('连接失败，请稍后重试。'); }
    if (!response.ok) throw new Error(response.status===401?'登录已失效，请重新登录。':
      response.status===403?'财务助手已停用或权限不足，请在财务概览检查授权。':
      response.status===400?'截止日期无效，请重新选择。':'查询暂时不可用，请稍后重试。');
    return response.json();
  }
  const node=(tag,text,cls) => { const item=document.createElement(tag); if(text) item.textContent=text; if(cls) item.className=cls; return item; };
  function mount(selector,title,twoSteps) {
    const target=document.querySelector(selector);
    if (!target) return;
    const panel=node('section',null,'finance-live-panel');
    panel.append(node('h2',title+' · 本人支出只读查询'));
    panel.append(node('p',twoSteps?'先查询，再单独执行汇总；汇总会重新检查当前授权并读取最新数据。下方其他任务与工作流仍为虚构演示。':
      title==='任务入口'?'使用本人财务助手授权查询已登记支出；下方任务仍为虚构演示。本查询仅手动触发，不会后台定时执行。':'使用本人财务助手授权查询已登记支出；下方收支录入仍为虚构演示。'));
    const controls=node('div',null,'live-controls');
    const label=node('label','截止日期 '), date=node('input'); date.type='date'; date.value=date.max=today(); label.append(date); controls.append(label);
    const start=node('button',twoSteps?'执行支出步骤':'查询支出'); start.type='button'; controls.append(start);
    const summary=twoSteps?node('button','重新鉴权并汇总'):null;
    if(summary){summary.type='button';summary.disabled=true;controls.append(summary);}
    panel.append(controls);
    const status=node('p',location.protocol==='https:'?'等待查询。':'当前未连接 HTTPS 服务。'); status.setAttribute('role','status'); status.setAttribute('aria-live','polite');
    const result=node('p',null,'live-result'); panel.append(status,result);
    const firstHeading=target.querySelector('h1');
    if(firstHeading && firstHeading.parentElement!==target) firstHeading.parentElement.after(panel);
    else if(firstHeading) firstHeading.after(panel);
    else target.prepend(panel);
    let prepared=false, busy=false, serial=0;
    function reset(){ serial++; prepared=false; result.textContent=''; if(summary)summary.disabled=true; status.textContent='截止日期已变更，请重新查询。'; }
    date.addEventListener('change',reset);
    async function perform(isSummary){
      if(busy || (isSummary && !prepared)) return;
      const seq=++serial, requestedDate=date.value;
      if(!requestedDate){status.textContent='请选择截止日期。';return;}
      busy=true; start.disabled=true; if(summary)summary.disabled=true; result.textContent='';
      status.textContent=isSummary?'正在重新检查授权并汇总…':'正在查询…';
      try {
        const data=await query(requestedDate);
        if(seq!==serial) return;
        prepared=true;
        status.textContent=isSummary?'汇总完成：已重新检查授权，以下为重新读取的当前数据。':'查询完成。'+(twoSteps?'可继续重新鉴权并汇总。':'');
        result.textContent=format(data);
      } catch(error) {
        if(seq!==serial) return;
        // 不保留或复用受限时的财务内容；恢复权限后可重新查询。
        prepared=isSummary; result.textContent=''; status.textContent=(isSummary?'支出步骤已完成，汇总暂未生成。':'')+(error.message || '查询失败。');
      } finally {
        busy=false; start.disabled=false; if(summary)summary.disabled=!prepared;
      }
    }
    start.addEventListener('click',()=>perform(false));
    if(summary)summary.addEventListener('click',()=>perform(true));
  }
  function mountPermissionSettings(){
    const target=document.querySelector('#agents');
    if(!target) return;
    const panel=node('section',null,'finance-live-panel');
    panel.append(node('h2','财务助手 · 真实授权'));
    panel.append(node('p','此处修改服务端权限，影响本人支出查询、页内助手及各只读入口。下方角色与工具开关只用于演示。'));
    const fields=node('fieldset'); fields.disabled=true;
    const definitions=[['assistantEnabled','启用财务助手'],['toolEnabled','允许同期支出工具'],['scopeEnabled','允许读取本人已登记人民币支出']];
    const inputs={};
    for(const [key,title] of definitions){
      const label=node('label'); const input=node('input'); input.type='checkbox'; inputs[key]=input;
      label.append(input,node('span',title)); fields.append(label);
    }
    const actions=node('div',null,'live-controls'), save=node('button','保存真实授权'), refresh=node('button','重新读取');
    save.type=refresh.type='button'; save.disabled=true; actions.append(save,refresh); panel.append(fields,actions);
    const status=node('p','等待加载真实授权。'); status.setAttribute('role','status'); status.setAttribute('aria-live','polite'); panel.append(status);
    const top=target.querySelector('h1');
    if(top && top.parentElement!==target) top.parentElement.after(panel); else if(top) top.after(panel); else target.prepend(panel);
    let busy=false, serial=0;
    async function load(){
      if(busy) return;
      if(location.protocol!=='https:'){fields.disabled=true;status.textContent='请通过 HTTPS 登录后管理真实授权。';return;}
      const seq=++serial; busy=true;fields.disabled=true;save.disabled=true;refresh.disabled=true;status.textContent='正在读取真实授权…';
      try {
        const response=await (globalThis.investFetch || fetch)('/api/assistant/finance/permission',{credentials:'same-origin',cache:'no-store'});
        if(!response.ok) throw new Error(response.status===401?'登录已失效，请重新登录。':'读取真实授权失败，请重试。');
        const permission=await response.json();
        if(seq!==serial)return;
        for(const [key] of definitions) inputs[key].checked=permission[key]===true;
        fields.disabled=false; save.disabled=false; status.textContent='真实授权已加载。';
      } catch(error){if(seq===serial)status.textContent=error.message || '读取真实授权失败。';}
      finally{busy=false;refresh.disabled=false;}
    }
    refresh.addEventListener('click',load);
    save.addEventListener('click',async()=>{
      if(busy)return;
      const body=Object.fromEntries(definitions.map(([key])=>[key,inputs[key].checked]));
      busy=true;fields.disabled=true;save.disabled=true;refresh.disabled=true;status.textContent='正在保存真实授权…';
      try {
        const response=await (globalThis.investFetch || fetch)('/api/assistant/finance/permission',{method:'PUT',credentials:'same-origin',cache:'no-store',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
        if(!response.ok) throw new Error(response.status===401?'登录已失效，请重新登录。':'保存失败，请重新读取。');
        status.textContent='真实授权已保存。'; fields.disabled=false;save.disabled=false;
      } catch(error){status.textContent=error.message || '保存失败，请重新读取。';}
      finally{busy=false;refresh.disabled=false;}
    });
    window.addEventListener('hashchange',()=>{if(location.hash==='#agents')load();});
    if(location.hash==='#agents')load();
  }
  for (const [selector,title,twoSteps] of targetNames) mount(selector,title,twoSteps);
  mountPermissionSettings();
})();
