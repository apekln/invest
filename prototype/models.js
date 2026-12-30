// Offline demo. Rates are integer cents per thousand tokens; all fixture sizes are whole thousands.
window.modelCenter=(()=>{
  const $=id=>document.getElementById(id);
  const text=(id,value)=>{$(id).textContent=value;};
  const money=cents=>'¥'+(cents/100).toFixed(2);
  const agents=window.taskAssistants;
  const providers=[
    {name:'本地 · 标准',input:2,output:4,enabled:true,key:true},
    {name:'云 A · 轻量',input:1,output:2,enabled:true,key:false},
    {name:'云 B · 推理',input:5,output:10,enabled:true,key:false}
  ];
  const policies=['成交与价差摘要','收支分类汇总','选定的财报片段'].map(scope=>({
    scope,backup:-1,grants:new Set(),cap:'1',spent:0
  }));
  let active=0,spent=0,calls=0,tokens=0,alerted=false;
  const history=[];
  const cap=id=>$(id).checkValidity()?Math.round($(id).valueAsNumber*100):null;
  const usable=p=>p.enabled && p.key;
  function quote(id,input=4000,output=1000){
    const agent=agents[id],policy=policies[id];
    const primary=agent.model;
    const fallback=!usable(providers[primary]);
    const index=fallback && policy.backup!==primary?policy.backup:primary;
    const provider=providers[index];
    const route=(fallback?'备用 · ':'主用 · ')+(provider?.name||'未配置');
    const stop=error=>({route,error,cost:0});
    const [status,detail]=agent.check(id===0?2:0);
    if(['助手已停用','权限不足'].includes(status)) return stop(status+'。'+detail);
    if(!provider || !usable(provider)) return stop('主模型不可用，请检查启用状态、模拟凭证或备用模型。');
    if(index!==0 && !policy.grants.has(index)) return stop('未授权向该供应商发送'+policy.scope+'。');
    const cost=(input*provider.input+output*provider.output)/1000;
    const limits=[
      ['单次',cap('callCap'),0],
      ['助手月度',id===active?cap('agentCap'):policy.cap===''?null:Math.round(Number(policy.cap)*100),policy.spent],
      ['每日',cap('dayCap'),spent],['每月',cap('monthCap'),spent]
    ];
    for(const [label,limit,used] of limits){
      if(limit===null) return stop(label+'预算请填写 0 至 99999 元，最多两位小数。');
      if(used+cost>limit) return stop(label+'预算不足，本次预计 '+money(cost)+'。');
    }
    return {route,cost,input,output,formula:money(input*provider.input/1000)+' 输入 + '+money(output*provider.output/1000)+' 输出'};
  }
  function record(id,q,source,timeout=false){
    const result=q.error?'已拦截 · '+q.error:timeout?'超时 · 按估算计入':'模拟成功';
    if(!q.error){
      spent+=q.cost;
      policies[id].spent+=q.cost;
      tokens+=q.input+q.output;
      calls++;
    }
    history.unshift({title:agents[id].name()+' · '+source,detail:q.route+' · '+result+
      (q.error?'':' · 输入 '+q.input+' / 输出 '+q.output),cost:q.cost});
    const monthly=cap('monthCap');
    if(!alerted && monthly>0 && spent*10>=monthly*8){
      alerted=true;
      window.investInbox.notify('模型费用预警','本月模拟费用已达预算的 80% 或以上','models');
    }
    refresh();
    return result;
  }
  function preview(){
    return quote(active,Number($('modelInput').value),Number($('modelOutput').value));
  }
  function refresh(){
    const monthly=cap('monthCap'),daily=cap('dayCap');
    text('monthSpend',money(spent)+' / '+(monthly===null?'待设置':money(monthly)));
    $('monthBar').value=monthly===null?0:monthly===0?1:Math.min(1,spent/monthly);
    text('daySpend',money(spent));
    text('dayLeft',daily===null?'预算待设置':'可用 '+money(Math.max(0,daily-spent)));
    text('callCount',calls+' 次');
    text('tokenTotal',tokens.toLocaleString('zh-CN')+' Token');
    text('agentSpend',agents[active].name()+' 本月已用 '+money(policies[active].spent));
    const q=preview();
    $('pricePreview').classList.toggle('warn',!!q.error);
    text('pricePreview',q.route+'\n'+(q.error||q.formula+'\n预计 '+money(q.cost)));
    $('modelHistory').replaceChildren(...history.slice(0,10).map(row=>{
      const item=document.createElement('div');
      const detail=document.createElement('small');
      detail.textContent=row.detail;
      item.append(row.title+' · '+money(row.cost),detail);
      return item;
    }));
    if(!history.length) text('modelHistory','还没有调用记录。');
  }
  function checkbox(label,value,update){
    const box=document.createElement('input');
    box.type='checkbox';
    box.checked=value;
    box.onchange=()=>{update(box.checked);render();};
    const control=document.createElement('label');
    control.append(box,' '+label);
    return control;
  }
  function render(){
    const policy=policies[active],agent=agents[active];
    $('modelAgents').replaceChildren(...agents.map((a,id)=>{
      const button=document.createElement('button');
      button.textContent=a.name();
      button.setAttribute('aria-pressed',String(id===active));
      button.onclick=()=>{active=id;render();};
      return button;
    }));
    $('agentCap').value=policy.cap;
    $('primaryModel').replaceChildren(...providers.map((p,i)=>new Option(p.name,i)));
    $('primaryModel').value=agent.model;
    $('backupModel').replaceChildren(new Option('不自动切换',-1));
    providers.forEach((p,i)=>{if(i!==agent.model) $('backupModel').add(new Option(p.name,i));});
    if(policy.backup===agent.model) policy.backup=-1;
    $('backupModel').value=policy.backup;
    text('modelScope','模拟数据范围 · '+policy.scope);
    $('providerList').replaceChildren(...providers.map((p,i)=>{
      const item=document.createElement('div');
      const label=document.createElement('b');
      label.textContent=p.name+' · '+(usable(p)?'可用':p.enabled?'缺少凭证':'已停用');
      const rate=document.createElement('small');
      rate.textContent='输入 '+money(p.input)+' / 输出 '+money(p.output)+(i?' · 仅模拟密钥状态':' · 不外发');
      const actions=document.createElement('div');
      actions.className='providerControls';
      actions.append(checkbox('启用',p.enabled,v=>p.enabled=v));
      if(i) actions.append(checkbox('模拟已配密钥',p.key,v=>p.key=v),
        checkbox('允许外发'+policy.scope,policy.grants.has(i),v=>v?policy.grants.add(i):policy.grants.delete(i)));
      item.append(label,rate,actions);
      return item;
    }));
    text('testReceipt','');
    refresh();
  }
  $('primaryModel').onchange=e=>{agents[active].model=Number(e.target.value);render();};
  $('backupModel').onchange=e=>{policies[active].backup=Number(e.target.value);render();};
  for(const id of ['agentCap','callCap','dayCap','monthCap','modelInput','modelOutput']){
    $(id).oninput=()=>{
      if(id==='agentCap') policies[active].cap=cap(id)===null?'':$(id).value;
      text('testReceipt','');
      refresh();
    };
  }
  $('testModel').onclick=()=>{
    const q=preview();
    text('testReceipt',record(active,q,'费用试算')+' · 本次计入 '+money(q.cost));
  };
  window.addEventListener('hashchange',()=>{if(location.hash==='#models')render();});
  render();
  function open(id){
    active=id;
    render();
    location.hash='models';
  }
  return {quote,record,open};
})();
