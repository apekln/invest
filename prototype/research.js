// Page-local snapshots. Later evidence is stored separately from each report edition.
(() => {
  const $ = id => document.getElementById(id);
  const text = (id,value) => { $(id).textContent=value; };
  const para = value => {
    const p=document.createElement('p');
    p.textContent=value;
    return p;
  };
  const oldReport='示例公司 2025 年中报 · 第 6 页：上半年营业收入为人民币 100 万元。';
  const newReport='示例公司 2026 年中报 · 第 8 页：上半年营业收入为人民币 120 万元。';
  const research={
    type:'个股研究', title:'示例公司 · 收入增长跟踪',
    hypothesis:'2026 年上半年营业收入同比增长至少 15%。', baseline:'2026/03/31 提出 · 以中报同口径收入核对',
    observed:newReport+' 同比增长 20%，高于预期下限 5 个百分点。',
    versions:[
      {date:'03/31',finding:'待验证 · 收入门槛为 115 万元',facts:'上年同期营业收入 100 万元。',sources:[oldReport],view:'15% 是个人假设，需等本期中报披露后核对。'},
      {date:'08/31',finding:'营业收入同比增长 20%',facts:'本期 120 万元，上年同期 100 万元，增幅为 (120 − 100) ÷ 100。',sources:[oldReport,newReport],view:'收入达到预设门槛。仅凭收入无法判断利润率或现金流是否改善。'}
    ]
  };
  const finance={
    type:'月度财务',title:'12 月支出复盘',link:'#expense',
    versions:[{date:'12/30',finding:'同期支出增加 ¥1,200（7.06%）',facts:'12 月 1–30 日支出 ¥18,200，11 月同期 ¥17,000。',sources:['示例分类汇总 · 定投增加 ¥800，餐饮增加 ¥400，其余合计持平。'],view:'定投贡献了增量的三分之二。尚未覆盖 12 月 31 日，不能当作全月结算。'}]
  };
  const studies=[research,{
    type:'财报分析',title:'示例公司 · 中报对比',
    versions:[{date:'08/31',finding:'上半年营业收入增加 20 万元',facts:'两期收入分别为 100 万元和 120 万元。',sources:[oldReport,newReport],view:'仅使用两份虚构财报片段。缺少成本和费用数据，无法判断盈利变化。'}]
  },finance,{
    type:'每日简报',title:'12 月 30 日 · 收盘回顾',
    versions:[{date:'12/30 16:30',finding:'美团有两笔成交可供核对',facts:'港股通账户 A 跨日卖出、买入各 500 股。',sources:['12/29 卖出 HK$98.50，12/30 买入 HK$96.80。'],view:'简报生成时尚未确认关联，未统计做 T 结果。'}],link:'#chat'
  }];
  const trade={
    type:'做 T 专项',title:'美团 03690 · 跨日复盘',link:'#chat',
    hypothesis:'本次做 T 扣除两笔费用后净价差为正。',baseline:'12/30 · 以实际结算明细为准',
    observed:'已确认 500 股配对，费用和结算明细缺失，净价差待核实。',
    versions:[]
  };
  let selected=research;
  let index=1;
  function list(){
    const box=$('studyList');
    box.replaceChildren();
    const query=$('studyQuery').value.trim().toLowerCase();
    for(const study of studies){
      if(!(study.type+study.title).toLowerCase().includes(query)) continue;
      const button=document.createElement('button');
      const label=document.createElement('small');
      label.textContent=study.type+' · v'+study.versions.length;
      button.append(label,study.title);
      button.setAttribute('aria-pressed',String(selected===study));
      button.onclick=()=>openStudy(study);
      box.append(button);
    }
    if(!box.childElementCount) box.textContent='无匹配报告，右侧保留当前阅读内容。';
  }
  function assessments(){
    const records=selected.records || [];
    $('assessmentLog').replaceChildren(...records.map(record=>para(record)));
  }
  // Unsaved fields belong to the selected snapshot and must never enter an export.
  const drafts = new WeakMap();
  const revisionText = $('revision').querySelector('textarea');
  const assessmentText = $('assess').querySelector('textarea');
  function cacheDraft(){
    drafts.set(selected.versions[index],{
      note:revisionText.value, reason:assessmentText.value, verdict:$('verdict').value
    });
  }
  $('revision').oninput = $('assess').oninput = cacheDraft;
  function openStudy(study,version=study.versions.length-1,message=''){
    selected=study;
    index=version;
    list();
    const v=study.versions[index];
    const previous=study.versions[index-1];
    $('edition').replaceChildren(...study.versions.map((_,i)=>new Option('版本 v'+(i+1),i)));
    $('edition').selectedIndex=index;
    text('studyType',study.type+' · 样例');
    text('studyTitle',study.title);
    text('cutoff','数据截至 2026/'+v.date+' · '+(index===study.versions.length-1?'最新版本':'历史快照'));
    text('finding',v.finding);
    text('facts',v.facts);
    text('interpretation',v.view);
    $('footnotes').open=false;
    $('evidence').replaceChildren(...v.sources.map(para));
    $('personal').hidden=!v.note;
    text('comment',v.note || '');
    $('changes').hidden=!previous;
    $('changes').open=false;
    $('diff').replaceChildren();
    if(previous){
      for(const [key,label] of [['finding','结论'],['facts','事实'],['view','判断'],['note','个人复盘']]){
        if(previous[key]!==v[key]) $('diff').append(para(label+' · v'+index+'　'+(previous[key]||'未填写')+'\nv'+(index+1)+'　'+v[key]));
      }
      for(const source of v.sources.filter(s=>!previous.sources.includes(s))) $('diff').append(para('新增依据 · '+source));
    }
    $('studyLink').hidden=!study.link;
    $('studyLink').href=study.link || '#research';
    text('studyLink','打开相关对话 →');
    const draft=drafts.get(v);
    revisionText.value=draft?.note || '';
    $('revision').hidden=!revisionText.value;
    revisionText.readOnly=index!==study.versions.length-1;
    $('revision').querySelector('.primary').hidden=revisionText.readOnly;
    $('reviseStudy').hidden=index!==study.versions.length-1;
    text('studyMessage',revisionText.readOnly && draft?.note ? '旧版草稿仅供回看，请在最新版补充。' : message);
    $('assess').reset();
    $('followup').hidden=!study.hypothesis;
    if(study.hypothesis){
      text('hypothesis',study.hypothesis);
      text('baseline',study.baseline);
      text('observed','后续证据 · '+study.observed);
      assessmentText.value=draft?.reason || '';
      $('verdict').value=draft?.verdict || '';
      assessments();
    }
  }
  $('studyQuery').oninput=list;
  $('edition').onchange=e=>openStudy(selected,e.target.selectedIndex);
  $('reviseStudy').onclick=()=>{
    $('revision').hidden=false;
    $('revision').querySelector('textarea').focus();
  };
  $('discardRevision').onclick=()=>{ $('revision').hidden=true; $('revision').reset(); cacheDraft(); };
  $('revision').onsubmit=e=>{
    e.preventDefault();
    const note=$('revision').querySelector('textarea').value.trim();
    if(!note) return text('studyMessage','请填写补充内容。');
    const v=selected.versions[index];
    revisionText.value='';
    cacheDraft();
    selected.versions.push({...v,note:[v.note,note].filter(Boolean).join('\n')});
    openStudy(selected,undefined,'已保存，原版本可从上方切换查看。');
  };
  $('assess').onsubmit=e=>{
    e.preventDefault();
    const reason=$('assess').querySelector('textarea').value.trim();
    if(!reason) return;
    selected.records ??= [];
    selected.records.unshift('12/30 · 对照 v'+(index+1)+' · '+$('verdict').value+'\n'+reason);
    $('assess').reset();
    cacheDraft();
    assessments();
  };
  $('saveStudy').onclick=()=>{
    const [status,reason]=window.taskAssistants[0].check(1);
    if(['助手已停用','权限不足'].includes(status)){ $('draftFeedback').textContent=status+'。'+reason; return; }
    $('draftFeedback').textContent='';
    const note=$('draft').querySelector('textarea').value.trim();
    const duplicate=trade.versions.some(v=>v.draft===note);
    if(!duplicate){
      if(!trade.versions.length) studies.unshift(trade);
      trade.versions.push({date:'12/30',finding:'已匹配 500 股 · 毛价差 HK$850',facts:'港股通账户 A · (98.50 − 96.80) × 500 = 850 港元。',sources:['12/29 10:12 卖出 500 股，每股 HK$98.50。','12/30 14:06 买入 500 股，每股 HK$96.80。'],view:'交易费用待核实，不能计算净收益。配对差额不再累加到账本收益。',note,draft:note});
    }
    $('studyQuery').value='';
    openStudy(trade,duplicate?trade.versions.findIndex(v=>v.draft===note):undefined,duplicate?'该草稿已保存，已打开对应版本。':'已保存示例复盘。');
    location.hash='research';
  };
  $('exportStudy').onclick=()=>{
    const v=selected.versions[index];
    const rows=['虚构示例 · '+selected.title+' v'+(index+1),'数据截至 2026/'+v.date,v.finding,v.facts,'依据',...v.sources,'判断与局限',v.view];
    if(v.note) rows.push('个人复盘',v.note);
    if(selected.hypothesis) rows.push('原假设',selected.hypothesis,selected.baseline);
    rows.push('本文件仅含当前快照，不含后续验证记录。');
    const url=URL.createObjectURL(new Blob([rows.join('\n\n')],{type:'text/plain;charset=utf-8'}));
    const link=document.createElement('a');
    link.href=url;
    link.download=selected.title+'-v'+(index+1)+'.txt';
    link.click();
    setTimeout(()=>URL.revokeObjectURL(url),1000);
  };
  // Execution results are archived only on request. Reopening the same run reuses its report.
  window.openRunStudy = study => {
    if(!studies.includes(study)) studies.unshift(study);
    $('studyQuery').value='';
    openStudy(study);
    location.hash='research';
  };
  openStudy(research);
})();
