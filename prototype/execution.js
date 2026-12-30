// Interactive plan simulation. Only explicit user action opens the shared confirmation dialog.
(() => {
  const el = id => document.getElementById(id);
  const write = (id,text) => { el(id).textContent=text; };
  const money = cents => '¥'+(cents/100).toFixed(2);
  const assistants = window.taskAssistants;
  const labels = {
    ready:'等待启动', running:'正在执行', paused:'已暂停', approval:'等待本人确认',
    model:'模型调用受限',missing:'缺少财报', blocked:'授权不足', budget:'预算不足', timeout:'服务超时',
    failed:'重试未成功', stopped:'已终止', done:'报告已生成'
  };
  let run, timer, number=0;
  function plan(){
    clearTimeout(timer);
    const trade = el('runGoal').selectedIndex===0;
    const withReport = trade && el('includeReport').checked;
    const steps = trade ? [
      ['读取美团成交',0,1,2,'港股通账户 A · 12/29 卖出 500 股 × HK$98.50，12/30 买入 500 股 × HK$96.80。'],
      ['核对跨日关联',0,0,0,'本人已确认这两笔成交属于同一组做 T，未新增成交。','approval'],
      ['计算匹配价差',0,2,4,'(98.50 − 96.80) × 500 = HK$850。交易费用和结算明细缺失，净收益未知。'],
      ...(withReport ? [['核对上传财报',2,0,8,'限本人选定的财报，不查询外部资料。','report']] : [])
    ] : [
      ['读取两期支出',1,1,2,'12 月 1–30 日 ¥18,200，11 月 1–30 日 ¥17,000。'],
      ['分析分类变化',1,0,4,'定投增加 ¥800，餐饮增加 ¥400，其余分类合计持平。']
    ];
    steps.push(['生成复盘报告',trade?0:1,trade?2:0,0,'汇总本次执行依据，单独标注数据缺口。','summary']);
    run={trade,steps:steps.map(([title,agent,tool,cost,output,kind])=>
      ({title,agent,tool,cost,output,kind,tries:0})),position:0,spent:0,state:'ready',logs:[]};
    el('reportOption').hidden=!trade;
    el('runFault').checked=false;
    write('runScope',trade?'03690 · 2026/10/01–12/30':'人民币 · 2026 年 12 月与 11 月前 30 天');
    draw();
  }
  function log(message){
    run.logs.unshift(message);
  }
  function transition(state,message){
    clearTimeout(timer);
    run.state=state;
    if(['done','blocked','model','missing','budget','timeout','failed','stopped','approval'].includes(state)){
      window.investInbox.notify('执行 #'+run.id+' · '+(run.trade?'美团复盘':'支出分析'),labels[state],'execution',state==='approval');
    }
    log(message);
    draw();
  }
  function resume(){
    transition('running','继续检查当前步骤');
    timer=setTimeout(advance,750);
  }
  function start(){
    run.id=++number;
    transition('running','任务 #'+run.id+' 已启动');
    timer=setTimeout(advance,850);
  }
  function finish(){
    const trade=run.trade;
    const finding=trade?'一组已确认配对 · 毛价差 HK$850':'同期支出增加 ¥1,200（7.06%）';
    const facts=trade?'10/01–12/30 仅有两笔示例成交，不能据此推算完整季度收益。':'定投贡献增量的三分之二，其余增量来自餐饮。';
    const view=(trade?'费用缺失，无法计算净收益。价差不重复计入账本。':'12 月 31 日未纳入，不能当作全月结算。')+
      (run.steps.some(s=>s.skipped)?' 已跳过财报核对，无财报结论。':'');
    const sources=run.steps.slice(0,-1).filter(s=>!s.skipped).map(s=>s.title+' · '+s.output);
    run.study={title:(trade?'美团 03690 · 做 T 复盘':'12 月同期支出分析')+' #'+run.id,
      type:trade?'做 T 专项':'月度财务',link:trade?'#chat':'#expense',
      versions:[{date:'12/30',finding,facts,view,sources}]};
    transition('done',finding);
  }
  function advance(){
    if(run.state!=='running') return;
    const step=run.steps[run.position];
    const [status,reason]=assistants[step.agent].check(step.kind==='approval' && linked?1:step.tool);
    if(status==='助手已停用'||status==='权限不足'){
      run.restriction=status+'。'+reason;
      return transition('blocked',run.restriction);
    }
    if(step.kind==='summary') {
      // 汇总是新调用，必须重新检查已完成步骤的来源权限。
      for (const source of run.steps.slice(0,run.position).filter(item=>!item.skipped)) {
        const [sourceStatus,sourceReason]=assistants[source.agent].check(source.kind==='approval' && linked?1:source.tool);
        if (['助手已停用','权限不足'].includes(sourceStatus)) {
          run.restriction='汇总来源受限：'+assistants[source.agent].name()+' · '+sourceStatus+'。'+sourceReason;
          return transition('blocked',run.restriction);
        }
      }
    }
    if(step.kind==='approval' && rejected) return transition('stopped','已拒绝关联，不生成做 T 报告。');
    if(step.kind==='approval' && !linked) return transition('approval','已暂停，等待核对两笔成交。');
    if(status==='缺少资料') return transition('missing','上传文件为 0 份，未调用外部搜索。');
    // Only synthesis uses a model. Check its current route and budget on every attempt.
    const quote=step.kind==='summary'?window.modelCenter.quote(step.agent):null;
    if(quote?.error){
      window.modelCenter.record(step.agent,quote,'执行 #'+run.id);
      run.restriction=quote.error;
      return transition('model',quote.error);
    }
    if(quote) step.cost=quote.cost;
    if(run.spent+step.cost>Number(el('runBudget').value)) return transition('budget','预计下一步超过上限，已停止调用。');
    run.spent+=step.cost;
    step.tries++;
    if(quote){
      window.modelCenter.record(step.agent,quote,'执行 #'+run.id,el('runFault').checked);
      log(quote.route+' · 输入 '+quote.input+' / 输出 '+quote.output+' Token');
    }
    if(el('runFault').checked && step.cost>0){
      el('runFault').checked=false;
      return transition(step.tries===1?'timeout':'failed',step.title+'超时 · 计入模拟成本 '+money(step.cost));
    }
    log(step.title+'完成 · '+money(step.cost));
    run.position++;
    if(run.position===run.steps.length) return finish();
    draw();
    timer=setTimeout(advance,1100);
  }
  function button(title,action,primary=false){
    const b=document.createElement('button');
    b.textContent=title;
    if(primary) b.className='primary';
    b.onclick=action;
    el('runActions').append(b);
  }
  function draw(){
    const {position,steps,state,spent}=run;
    const step=steps[position];
    const end=['done','failed','stopped'].includes(state);
    const summary=steps[steps.length-1];
    const estimate=end ? null : window.modelCenter.quote(summary.agent);
    if(estimate) summary.cost=estimate.cost;
    const total=steps.reduce((sum,s)=>sum+s.cost,0);
    el('runGoal').disabled=el('includeReport').disabled=state!=='ready';
    el('runBudget').disabled=!['ready','paused','budget'].includes(state);
    el('faultLabel').hidden=end;
    write('planState',state==='ready'?'可调整范围':'任务 #'+run.id);
    write('runCounter',position+' / '+steps.length+' 步已处理');
    el('runProgress').max=steps.length;
    el('runProgress').value=position;
    write('runState',labels[state]);
    write('homeRun',labels[state]+' · '+position+'/'+steps.length);
    write('runSpend','模拟累计 '+money(spent)+(estimate?.error?' · 报告费用待核对':' · 计划参考 '+money(total)));
    const list=el('planSteps');
    const opened=Array.from(list.children,d=>d.open);
    list.replaceChildren();
    steps.forEach((s,i)=>{
      const d=document.createElement('details');
      d.open=opened[i]??false;
      const title=document.createElement('summary');
      const badge=document.createElement('small');
      badge.textContent=s.skipped?'已跳过':i<position?'已完成':end?'未完成':i===position && state!=='ready'?labels[state]:'待执行';
      title.append((i+1)+'　'+s.title,badge);
      const info=document.createElement('p');
      info.textContent=assistants[s.agent].name()+(s===summary && estimate?.error?' · 报告费用待核对':' · 每次 '+money(s.cost))+' · 执行 '+s.tries+' 次。'+
        (s.skipped?'用户选择跳过。':i<position?s.output:'尚无结果。');
      d.append(title,info);
      list.append(d);
    });
    el('runLog').replaceChildren(...run.logs.map(message=>{
      const p=document.createElement('p');
      p.textContent=message;
      return p;
    }));
    if(!run.logs.length) write('runLog','开始后将按时间倒序显示每步结果。');
    el('runActions').replaceChildren();
    let info=step?.title || '';
    if(state==='ready'){
      info=estimate.error?'报告预检：'+estimate.error+' 可先执行前置步骤。':'报告预估 · '+estimate.route+' '+money(estimate.cost)+'。展开步骤可查看明细。';
      button('开始执行',start,true);
    }else if(state==='running'){
      button('暂停执行',()=>transition('paused','已暂停，保留已完成步骤。'),true);
    }else if(state==='approval'){
      info='请核对 12/29 卖出与 12/30 买入是否属于同一次做 T。';
      if(linked) button('继续执行',resume,true);
      else button('核对成交',()=>dialog.showModal(),true);
    }else if(state==='missing'){
      info='没有可用的上传财报。可只生成交易复盘，报告会注明缺少财报依据。';
      button('跳过财报，继续复盘',()=>{
        step.skipped=true;
        run.position++;
        log('用户选择跳过财报核对');
        resume();
      },true);
    }else if(state==='model'){
      info=run.restriction;
      button('模型与费用',()=>window.modelCenter.open(step.agent));
      button('重新检查',resume,true);
    }else if(state==='blocked'){
      info=run.restriction;
      button('查看助手权限',()=>{assistants[step.agent].select(); location.hash='agents';});
      button('重新检查',resume,true);
    }else if(state==='done'){
      const v=run.study.versions[0];
      info=[v.finding,v.facts,v.view].join('\n');
      button(run.archived?'查看已保存报告':'保存到研究与成果',()=>{
        run.archived=true;
        window.openRunStudy(run.study);
        draw();
      },true);
    }else if(!end){
      if(state==='budget') info+='需要 '+money(step.cost)+'。可调整预算后继续。';
      if(state==='timeout') info+='超时。仅重试此步，重试计入累计预算。';
      button(state==='timeout'?'重试一次':'继续执行',resume,true);
    }else info=state==='failed'?'本步重试已用完，未生成报告。':'后续步骤已取消，已确认的业务操作保持不变。';
    if(end) button('新建计划',plan);
    else if(state!=='ready') button('终止任务',()=>transition('stopped','用户终止了任务。'));
    write('runInfo',info);
  }
  window.addEventListener('hashchange',()=>{if(location.hash==='#execution') draw();});
  el('runGoal').onchange=el('includeReport').onchange=plan;
  dialog.addEventListener('close',()=>{
    if(run.state==='approval' && linked) resume();
    if(run.state==='approval' && rejected) transition('stopped','已拒绝关联，不生成做 T 报告。');
  });
  plan();
})();
