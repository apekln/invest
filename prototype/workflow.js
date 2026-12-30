// Two independently scheduled demo branches. Only their summaries reach the local report.
(() => {
  const el=id=>document.getElementById(id);
  const text=(id,value)=>{el(id).textContent=value;};
  const money=c=>'¥'+(c/100).toFixed(2);
  const agents=window.taskAssistants;
  const versions=[],runs=[];
  let current,focus='finance',version=0;
  const rules=()=>({limit:Number(el('flowLimit').value),omit:el('flowDecline').value==='omit',notify:el('flowNotice').checked});
  const difference=18200-17000;
  const changed=()=>JSON.stringify(rules())!==JSON.stringify(versions[version]);
  const running=()=>current && !current.end;
  function button(parent,label,fn,primary=false){
    const b=document.createElement('button');
    b.textContent=label;
    b.onclick=fn;
    if(primary) b.className='primary';
    el(parent).append(b);
  }
  function selectVersion(index){
    version=index;
    current=null;
    const config=versions[index];
    el('flowLimit').value=config.limit;
    el('flowDecline').value=config.omit?'omit':'stop';
    el('flowNotice').checked=config.notify;
    el('flowVersion').selectedIndex=index;
    draw();
  }
  function save(){
    versions.push(Object.freeze(rules()));
    el('flowVersion').add(new Option('版本 v'+versions.length));
    selectVersion(versions.length-1);
  }
  function describe(){
    const cfg=rules();
    const expand=difference>=cfg.limit;
    const instructions={
      finance:'读取个人收支汇总，对比 11 月和 12 月前 30 天。向下一步传递支出差额，不读取投资成交。',
      threshold:'增量达到 ¥'+cfg.limit.toLocaleString('zh-CN')+' 时附上分类变化，否则仅保留总额差异。',
      trade:'只读取港股通账户 A 的美团成交。已有明确决定时复用，不重复发起审批。',
      pair:'本人确认后方可计算毛价差。拒绝时'+(cfg.omit?'不传递成交数据，只保留财务报告。':'终止本轮汇总。'),
      output:'各助手只处理自己获准的数据。汇总不再调用模型，人民币支出与港元价差分开列示。'
    };
    const r=current;
    const statuses={
      finance:r?.finance?'已完成':'等待执行',
      threshold:r?.finance?(expand?'展开分类':'仅比较总额'):'按增量分流',
      trade:r?.read?'已核对':'等待执行',
      pair:r?.omit?'已排除':r?.investment?'已完成':linked?'已有关联':rejected?'已拒绝':'需本人核对',
      output:r?.study?'已生成':r?.end?'未生成':'等待分支结果'
    };
    const results={finance:r?.finance?.facts,threshold:r?.finance?.extra,trade:r?.read?'已读取两笔示例成交。':'',pair:r?.investment?.facts,output:r?.study?.versions[0].facts};
    text('flowRule','增量 ≥ ¥'+cfg.limit.toLocaleString('zh-CN'));
    document.querySelectorAll('[data-node]').forEach(b=>{
      const key=b.dataset.node;
      const hold=r?.blocked[key] || (key==='pair' && running() && r.read && !linked && !rejected && '等待确认');
      b.dataset.tone=hold?'hold':results[key]?'done':'';
      b.querySelector('span').textContent=hold?'待处理':statuses[key];
      b.setAttribute('aria-pressed',String(key===focus));
    });
    text('nodeInfo',instructions[focus]+(r?.blocked[focus]?'\n'+r.blocked[focus]:'')+(results[focus]?'\n输出 · '+results[focus]:''));
  }
  function history(){
    el('flowHistory').replaceChildren();
    for(const r of runs){
      const row=document.createElement('div');
      row.className='row';
      const detail=document.createElement('details');
      const caption=document.createElement('summary');
      caption.textContent='#'+r.id+' · v'+r.version+' · '+(r.end||'处理中')+' · '+money(r.cost);
      const log=document.createElement('p');
      log.style.whiteSpace='pre-line';
      log.textContent=r.events.join('\n');
      detail.append(caption,log);
      row.append(detail);
      if(r.study){
        const open=document.createElement('button');
        open.textContent=r.saved?'查看成果':'保存到研究与成果';
        open.onclick=()=>{r.saved=true;window.openRunStudy(r.study);history();};
        row.append(open);
      }
      el('flowHistory').append(row);
    }
    if(!runs.length) text('flowHistory','尚未执行，保存版本后可以重复运行。');
  }
  function draw(){
    const r=current;
    const busy=!!running();
    el('flowFields').disabled=el('flowVersion').disabled=busy;
    el('saveFlow').disabled=busy||!changed();
    text('versionHint',changed()?'请先保存新版本，切换版本会放弃未保存的修改。':'运行时锁定规则，旧版仍可回看和运行。');
    describe();
    history();
    el('flowButtons').replaceChildren();
    const add=(label,fn,primary)=>button('flowButtons',label,fn,primary);
    const blockers=Object.entries(r?.blocked||{});
    const waiting=busy && r.read && !linked && !rejected;
    const state=r?.end || (blockers.length?'分支受限':waiting?'等待本人确认':busy?'并行处理中':'准备运行');
    text('flowState',state);
    let info='两条分支各自检查工具和模型预算。点击流程节点查看输入与输出。';
    if(busy){
      info=blockers.map(([key,reason])=>(key==='finance'?'财务':key==='output'?'汇总':'投资')+' · '+reason).join('\n');
      if(waiting){
        info+='\n核对两笔美团成交后自动继续。';
        add('核对成交',()=>dialog.showModal(),true);
      }
      if(blockers.length) add('重新检查受限分支',()=>{
        for(const [key] of blockers){
          if(!running()) break;
          delete r.blocked[key];
          if(key==='output') join(r);
          else branch(r,key==='finance'?1:0);
        }
      },true);
      add('终止本次运行',()=>stop(r,'本人终止'));
    }else{
      if(r) info=r.study?r.study.versions[0].facts:r.events.at(-1);
      if(!changed()) add('运行 v'+(version+1),start,true);
      else info='保存修改后即可运行。';
    }
    text('flowReason',info.trim()||'正在处理各分支…');
    text('flowCharge','本次模拟费用 '+money(r?.cost||0)+' · 实际费用 ¥0');
    text('flowEvents',r?r.events.join('\n'):'等待首次运行');
  }
  function stop(r,reason){
    r.end=reason;
    r.blocked={};
    r.events.push(reason);
    if(r.config.notify) window.investInbox.notify('综合复盘 #'+r.id+' · v'+r.version,reason,'workflow');
    draw();
  }
  function join(r){
    if(!r.finance || (!r.investment && !r.omit)) return draw();
    // 已完成分支只是历史结果；新汇总必须重新检查每个来源的当前权限。
    for (const [id, task] of [[1,0], ...(r.investment ? [[0,1]] : [])]) {
      const [status,reason]=agents[id].check(task);
      if (['助手已停用','权限不足'].includes(status)) {
        r.blocked.output='汇总来源受限：'+agents[id].name()+' · '+status+'。'+reason;
        return draw();
      }
    }
    delete r.blocked.output;
    const facts=[r.finance.facts,r.finance.extra,r.investment?.facts].filter(Boolean).join('\n');
    const sources=['11/01–30 ¥17,000；12/01–30 ¥18,200。'];
    if(r.investment) sources.push('港股通账户 A · 美团 12/29 卖出 500 股 × HK$98.50，12/30 买入 500 股 × HK$96.80。');
    r.study={type:'工作流复盘',title:'12 月'+(r.omit?'财务':'综合')+'复盘 · v'+r.version+' #'+r.id,
      versions:[{date:'12/30',finding:r.omit?'仅汇总财务分支':'财务与投资分项汇总',facts,sources,
        view:r.omit?'本人拒绝关联，未纳入投资数据。':'未核实费用，净收益未知。原币分列，不将毛价差计入账本收益。'}]};
    focus='output';
    stop(r,r.omit?'已生成财务报告':'已生成综合报告');
  }
  function branch(r,id){
    if(current!==r || r.end || (id?r.finance:r.investment||r.omit)) return;
    let key=id?'finance':'trade';
    function block(reason){
      r.blocked[key]=reason;
      r.events.push((id?'财务':'投资')+'暂停 · '+reason);
      draw();
    }
    const [state,reason]=agents[id].check(id?0:linked||rejected?1:0);
    if(['助手已停用','权限不足'].includes(state)) return block(reason);
    if(!id){
      r.read=true;
      if(rejected){
        if(!r.config.omit) return stop(r,'已拒绝关联，终止汇总');
        r.omit=true;
        r.events.push('本人拒绝关联，排除投资分支。');
        return join(r);
      }
      if(!linked){
        r.events.push('投资分支等待成交确认，财务分支可独立继续。');
        return draw();
      }
      key='pair';
    }
    // Quote immediately before each call. A completed sibling is never billed on retry.
    const q=window.modelCenter.quote(id);
    window.modelCenter.record(id,q,'工作流 #'+r.id+' · v'+r.version);
    if(q.error) return block(q.error);
    r.cost+=q.cost;
    r.events.push(agents[id].name()+' · '+q.route+' · '+money(q.cost));
    if(id){
      r.finance={facts:'同期支出增加 ¥1,200（7.06%）。',extra:difference>=r.config.limit?'定投增加 ¥800，餐饮增加 ¥400。':'未达阈值，不展开分类。'};
    }else{
      r.investment={facts:'美团已配对 500 股，毛价差 HK$850。'};
    }
    join(r);
  }
  function start(){
    if(running() || changed()) return;
    const r={id:runs.length+1,version:version+1,config:versions[version],cost:0,blocked:{},events:['已按 v'+(version+1)+' 启动两个分支。']};
    current=r;
    runs.unshift(r);
    draw();
    setTimeout(()=>branch(r,0),450);
    setTimeout(()=>branch(r,1),850);
  }
  window.addEventListener('pair-decided',()=>{
    if(running() && current.read && !current.blocked.trade) branch(current,0);
    else if(!current) describe();
  });
  document.querySelectorAll('[data-node]').forEach(b=>b.onclick=()=>{focus=b.dataset.node;describe();});
  el('flowFields').onchange=()=>{current=null;draw();};
  el('flowVersion').onchange=e=>selectVersion(e.target.selectedIndex);
  el('saveFlow').onclick=save;
  save();
})();
