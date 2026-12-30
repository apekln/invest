// Offline fixtures. Freshness is relative to the expected snapshot for each instrument.
(() => {
  const $=id=>document.getElementById(id);
  const text=(id,value)=>{$(id).textContent=value;};
  function node(tag,value,style){
    const el=document.createElement(tag);
    el.textContent=value;
    if(style) el.className=style;
    return el;
  }
  const names=['富途（示例）','平安证券（示例）'];
  const instruments=[
    {title:'美团-W',code:'03690',scope:'港股通持仓',unit:'HK$',minute:960,prices:['96.80','96.75'],names,
      events:[
        ['公告','16:20','公司公告栏','示例公告 · 月度回购披露','核对披露区间、数量和实际执行情况。此处没有真实公告原文。'],
        ['研报','14:10','示例研究机构','配送业务成本观察','研究观点仅供复盘，需与公司披露的成本口径分开记录。'],
        ['新闻','10:15','示例资讯台','本地生活行业动态','行业报道尚待原始资料核实，不直接改变投资假设。']
      ],
      extra:['财报','16:30','公司公告栏','示例财报披露提醒','本次仅记录披露事件。需自行上传财报原件后再进行分析。']},
    {title:'示例科技',code:'000001',scope:'A 股自选',unit:'¥',minute:900,prices:['18.52','18.50'],names,
      events:[
        ['财报','15:45','公司公告栏','定期报告披露计划','披露计划不代表财报原文已经可用。'],
        ['公告','15:20','公司公告栏','股东大会通知','示例通知，会议日期和议案有待核实。']
      ],extra:['新闻','16:30','示例资讯台','行业数据更新','仅为待核实线索。']},
    {title:'港元兑人民币',code:'HKD/CNY',scope:'参考汇率',unit:'¥',minute:990,prices:['0.9240','0.9238'],names:['参考源 A','参考源 B'],
      events:[['汇率','16:25','示例汇率资料库','汇率口径说明','按 1 港元对应的人民币价格报价，不能替代券商结算汇率。']],
      extra:['汇率','16:30','示例汇率资料库','日内参考汇率已更新','历史成交继续保留各自的结算口径。']}
  ];
  const types=['正常','延迟 5 分钟','过期 30 分钟','连接超时','未授权'];
  const clock=m=>Math.floor(m/60)+':'+String(m%60).padStart(2,'0');
  const snapshots=new Map();
  instruments.forEach((a,id)=>{
    a.first=id===1?1:0;
    a.fallback=true;
    a.states=[0,1];
    a.follow=id===0;
  });
  let active=0;
  function resolve(a){
    const first=a.first;
    const status=a.states[first];
    const backup=1-first;
    let chosen=first;
    let reason='主源可用。';
    if(status===4) return {label:'未授权',reason:'主源未授权，停止读取。不自动使用备用源。'};
    if(status>=2){
      reason='主源'+types[status]+'。';
      if(a.fallback && a.states[backup]<2){
        chosen=backup;
        reason+='已切换至可用备用源。';
      }else{
        reason+=a.fallback?'备用源'+types[a.states[backup]]+'。':'自动切换已关闭。';
        if(status===3) return {label:'暂无报价',reason};
        reason+='仅展示旧值，不可保存为有效快照。';
      }
    }
    const state=a.states[chosen];
    const minute=a.minute-[0,5,30][state];
    return {reason,label:types[state],source:a.names[chosen],time:clock(minute),
      value:a.unit+a.prices[chosen],valid:state<2,route:chosen===first?'主源':'备用源'};
  }
  function archive(key,title,facts,sources,view,date){
    if(!snapshots.has(key)){
      snapshots.set(key,{type:'市场快照',title,versions:[{date:'12/30 '+date,finding:title,facts,sources,view}]});
    }
    window.openRunStudy(snapshots.get(key));
  }
  function choose(index){
    active=index;
    $('feedType').selectedIndex=0;
    text('pushResult','');
    render();
  }
  function feed(){
    const a=instruments[active];
    const box=$('marketFeed');
    box.replaceChildren();
    text('feedTitle',a.title+' · 动态');
    for(const [type,time,source,title,detail] of a.events){
      if($('feedType').selectedIndex && $('feedType').value!==type) continue;
      const card=node('div','');
      const header=node('div','','row');
      const key=[a.code,type,time,source,title].join('|');
      const save=node('button',snapshots.has(key)?'查看已存记录':'保存线索');
      save.onclick=()=>{
        archive(key,a.title+' · '+title,detail,[source+' · 示例发布于 12/30 '+time+'，16:30 收录。'],'虚构市场线索，不作为财报原文或已验证事实。',time);
        save.textContent='查看已存记录';
      };
      header.append(node('small',type+' · '+time+' · '+source),save);
      const info=node('details','');
      info.append(node('summary',title),node('p',detail));
      card.append(header,info);
      box.append(card);
    }
    if(!box.childElementCount) box.append(node('p','此标的暂无该类示例动态。'));
  }
  function render(){
    const a=instruments[active];
    const q=resolve(a);
    for(const id of ['watchboard','sourceTabs']){
      $(id).replaceChildren(...instruments.map((item,i)=>{
        const b=node('button',item.title);
        b.setAttribute('aria-pressed',String(active===i));
        if(id==='watchboard'){
          const result=resolve(item);
          b.append(node('strong',result.value?(result.valid?'':'旧值 ')+result.value:'—'),
            node('small',[item.code,item.scope,result.time,result.label].filter(Boolean).join(' · ')));
        }
        b.onclick=()=>choose(i);
        return b;
      }));
    }
    const hk=resolve(instruments[0]);
    text('homeMarket','美团 · '+(hk.valid?hk.value+' · ':'')+hk.label);
    text('quoteBadge',q.label);
    $('quoteBadge').classList.toggle('good',!!q.valid);
    text('quoteSource',(q.source?q.route+' · '+q.source+'\n':'')+q.reason);
    text('quoteTimes','目标时点 '+clock(a.minute)+(q.time?' · 报价 '+q.time:'')+' · 检查 16:30');
    $('followMarket').checked=a.follow;
    const key=[a.code,q.source,q.time,q.value].join('|');
    $('archiveQuote').disabled=!q.valid;
    text('archiveQuote',snapshots.has(key)?'查看已保存快照':'保存快照到研究与成果');
    text('archiveHint',q.valid?'保存时固定报价、来源与延迟状态。':'当前无有效报价，请检查数据源。');
    $('archiveQuote').onclick=()=>{
      if(!q.valid) return;
      archive(key,a.title+' · '+q.time+' 行情快照',a.code+' · '+q.value+' · '+q.label,
        [q.route+' · '+q.source+' · 12/30 '+q.time+' 报价，16:30 获取。'],
        '虚构参考值，不用于持仓估值或成交结算。',q.time);
      text('archiveQuote','查看已保存快照');
    };
    $('firstSource').replaceChildren(...a.names.map(name=>new Option(name)));
    $('firstSource').selectedIndex=a.first;
    $('allowFallback').checked=a.fallback;
    $('quoteProviders').replaceChildren(...a.names.map((name,i)=>{
      const row=node('div','');
      const label=node('label',(i===a.first?'主源':'备用源')+' · '+name);
      const select=node('select','');
      types.forEach(t=>select.add(new Option(t)));
      select.selectedIndex=a.states[i];
      select.onchange=()=>{a.states[i]=select.selectedIndex;render();};
      label.append(select);
      row.append(label);
      return row;
    }));
    text('selectedSource',q.source||q.label);
    text('sourceDecision',a.title+' · 目标 '+clock(a.minute)+'\n'+(q.value?q.value+' · '+q.time+' · '+q.label+'\n':'')+q.reason);
    feed();
  }
  $('firstSource').onchange=e=>{instruments[active].first=e.target.selectedIndex;render();};
  $('allowFallback').onchange=e=>{instruments[active].fallback=e.target.checked;render();};
  $('followMarket').onchange=e=>{instruments[active].follow=e.target.checked;text('pushResult','');};
  $('feedType').onchange=feed;
  $('pushMarket').onclick=()=>{
    const a=instruments[active];
    if(a.events.includes(a.extra)) return text('pushResult','该事件已收录，不重复提醒。');
    a.events.unshift(a.extra);
    $('feedType').selectedIndex=0;
    feed();
    if(a.follow) window.investInbox.notify(a.title+' · '+a.extra[0],a.extra[3],'market',false,()=>choose(instruments.indexOf(a)));
    text('pushResult',a.follow?'已收录并发送站内提醒。':'已收录，未订阅此标的，不发提醒。');
  };
  window.openDemoStock = () => { choose(1); location.hash='market'; };
  render();
})();
