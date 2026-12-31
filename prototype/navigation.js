// Keep the existing business sketches mounted when switching workbench sections.
const navigation = (() => {
  const groups = [
    ['工作台',[
      ['home','今日工作台','M3 10 12 3l9 7v11h-6v-7H9v7H3Z'],
      ['chat','对话中心','M4 4h16v13H9l-5 4ZM8 9h8M8 13h5'],
      ['inbox','待办与消息','M4 4h16v16H4ZM4 13h5l1 2h4l1-2h5M9 8l2 2 4-4']]],
    ['个人财务',[
      ['dashboard','财务概览','M3 3v18h18M7 16v-4m5 4V6m5 10V9'],
      ['balances','账户与余额','M3 8l9-5 9 5H3m3 3v7m6-7v7m6-7v7M3 21h18'],
      ['finance','收支录入','M3 6h17v14H3zM3 6l13-3v3m5 5h-6v4h6Z']]],
    ['投资管理',[
      ['investment','投资档案','M3 20V6h7l2 3h9v11ZM7 16l4-4 3 2 3-3'],
      ['transaction','买卖成交','M3 7h17l-4-4m5 14H4l4 4'],
      ['trade-t','做 T 管理','M4 10a8 8 0 0 1 15-2m1-5v6h-6m6 5a8 8 0 0 1-15 2m-1 5v-6h6']]],
    ['研究与记忆',[
      ['market','市场情报','M2 12h5l3-8 4 16 3-8h5'],
      ['research','研究与成果','M5 3h10l4 4v14H5ZM9 9h3m-3 4h6m-6 4h6'],
      ['memory','记忆与知识库','M12 6Q7 3 2 5v14q5-2 10 1 5-3 10-1V5q-5-2-10 1v14']]],
    ['Agent 中心',[
      ['agents','助手与工具','M4 7h16v13H4ZM12 3v4m-4 5v2m8-2v2m-7 3h6'],
      ['execution','任务执行中心','M4 4h16v16H4ZM10 8l6 4-6 4Z'],
      ['workflow','工作流编排','M9 3h6v5H9ZM3 16h6v5H3Zm12 0h6v5h-6ZM12 8v4M6 16v-4h12v4'],
      ['tasks','自动化任务','M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M12 7v5l4 2']]],
    ['系统设置',[
      ['sources','数据源管理','M4 6a8 3 0 1 0 16 0 8 3 0 1 0-16 0v12a8 3 0 0 0 16 0V6M4 12a8 3 0 0 0 16 0'],
      ['models','模型与费用','M3 6h18v14H3ZM3 10h18M7 15h4m5 0h1']]]

  ];
  const pages = new Map();
  const frames = new Map();
  // 三个入口共用同一个本人账本，避免转页丢失当前档案，离线草图保持原样。
  const livePortfolio = key => location.protocol === 'https:' && ['investment','transaction','trade-t'].includes(key);
  const legacy = new Set(['dashboard','balances','finance','investment','transaction','trade-t']);
  const rail = document.querySelector('#rail');
  const dock = document.querySelector('#dock');
  const drawer = document.querySelector('#drawer');
  function link(key,label,path){
    const a = document.createElement('a');
    a.href = '#'+key;
    a.title = label;
    a.setAttribute('aria-label',label);
    a.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="'+path+'"/></svg><span></span>';
    a.lastElementChild.textContent = label;
    return a;
  }
  for(const [group,items] of groups){
    const heading = document.createElement('small');
    heading.textContent = group;
    rail.append(heading);
    for(const [key,label,path] of items){
      pages.set(key,{group,label,path});
      rail.append(link(key,label,path));
    }
  }
  drawer.querySelector('nav').append(...Array.from(rail.children,n=>n.cloneNode(true)));
  for(const [key,label] of [['home','首页'],['chat','对话'],['dashboard','财务'],['investment','投资']]){
    dock.insertBefore(link(key,label,pages.get(key).path),dock.lastElementChild);
  }
  const more = document.querySelector('#morePages');
  more.onclick = () => drawer.showModal();
  drawer.onclick = event => {
    if(event.target.closest('a,button') || event.target===drawer) drawer.close();
  };
  const toggle = document.querySelector('#collapseRail');
  toggle.onclick = () => {
    const compact = document.body.classList.toggle('compact');
    toggle.setAttribute('aria-expanded',String(!compact));
    toggle.title = toggle.ariaLabel = compact?'展开导航':'收起导航';
  };
  // Send only feature flags and a fixed example identifier, never account or form values.
  const roles={dashboard:1,finance:1,investment:2,transaction:0,'trade-t':0};
  let handoff=false;
  function syncHelper(key){
    // 余额页面不对演示助手开放任何上下文或预填功能。
    if(key==='balances' || livePortfolio(key) || !window.taskAssistants) return;
    frames.get(key)?.contentWindow.postMessage({
      pageHelper:key, allowed:window.taskAssistants[roles[key]].pageAccess(),
      stockHint:key==='transaction' && handoff
    },'*');
  }
  function show(key){
    if(!pages.has(key)) key='home';
    const {group,label} = pages.get(key);
    document.title = label+' · Invest';
    document.querySelector('#crumb').textContent = group+'　/　'+label;
    document.querySelectorAll('nav a').forEach(a=>{
      if(a.hash==='#'+key) a.setAttribute('aria-current','page');
      else a.removeAttribute('aria-current');
    });
    more.classList.toggle('selected',!dock.querySelector('[aria-current]'));
    if(drawer.open) drawer.close();
    const embedded = legacy.has(key);
    const host = document.querySelector('#business');
    if (location.protocol === 'https:') {
      document.querySelector('.workspaceBar .sample').textContent =
        ['finance','dashboard','balances'].includes(key) || livePortfolio(key) ? '本人数据' : '演示数据';
    }
    host.hidden = !embedded;
    const frameKey = livePortfolio(key) ? 'portfolio' : key;
    if(embedded && !frames.has(frameKey)){
      const frame = document.createElement('iframe');
      frame.title = label;
      frame.src = frameKey+'.html' + (livePortfolio(key) ? '#'+key : '');
      frames.set(frameKey,frame);
      host.append(frame);
    }
    frames.forEach((frame,id)=>{ frame.hidden=id!==frameKey; });
    if(livePortfolio(key)) frames.get(frameKey).contentWindow.postMessage({portfolioPage:key},location.origin);
    if(embedded) syncHelper(key);
    return embedded;
  }
  // file: pages can have opaque origins. Accept only route names from our visible frame.
  window.addEventListener('message',event=>{
    const sender = frames.get(location.hash.slice(1));
    if(!sender || sender.contentWindow!==event.source) return;
    const key=location.hash.slice(1);
    if(key==='balances') return;
    const data=event.data;
    if(legacy.has(data?.investPage)) location.hash=data.investPage;
    if(data?.helperReady===key) syncHelper(key);
    if(data?.stockHandled && key==='transaction') handoff=false;
    if(data?.helperAction==='settings'){
      window.taskAssistants[roles[key]].select();
      location.hash='agents';
    }
    if(!window.taskAssistants[roles[key]].pageAccess()) return;
    if(key==='investment' && data?.helperAction==='stock'){
      handoff=true;
      location.hash='transaction';
    }
    if(['trade-t','investment'].includes(key) && data?.helperAction==='market') window.openDemoStock();
  });
  return {show};
})();
