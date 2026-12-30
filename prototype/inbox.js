// Live decisions come from the original business pages. Receipts are snapshots.
window.investInbox = (() => {
  const $ = id => document.getElementById(id);
  const history = [];
  const alerts = [];
  let pending = [];
  let queue = 'pending';
  let reviewing, memoryCard;
  const pairStatus = () => linked?'已确认关联':rejected?'已拒绝关联':'等待本人确认';
  function node(tag,text){
    const n = document.createElement(tag);
    n.textContent = text;
    return n;
  }
  function action(text,fn){
    const button=node('button',text);
    button.onclick=fn;
    return button;
  }
  function notify(title,state,target,pair=false,onOpen){
    alerts.unshift({title,state,target,pair,onOpen,read:false});
    render();
  }
  function sync(notes,card,message){
    memoryCard=card;
    const next=notes.filter(note=>note.state==='review');
    for(const note of pending){
      if(next.includes(note)) continue;
      const outcome=note.state==='saved'?'已保存':'已忽略';
      history.unshift({title:note.type+' · v'+note.version,source:note.source,detail:note.text,state:outcome});
      notify(note.type+' · v'+note.version,outcome,'memory');
    }
    pending=next;
    if(reviewing){
      if(!pending.includes(reviewing)) closeReview();
      else $('noteError').textContent=message;
    }
    render();
  }
  function review(note){
    reviewing=note;
    $('noteError').textContent='';
    $('reviewBody').replaceChildren(memoryCard(note));
    $('memoryReview').showModal();
  }
  function closeReview(){
    reviewing=null;
    $('memoryReview').close();
    $('reviewBody').replaceChildren();
  }
  function deferReview(){
    closeReview();
    window.refreshMemoryReview();
  }
  $('memoryReview').oncancel=event=>{event.preventDefault();deferReview();};
  $('laterNote').onclick=deferReview;
  function entry(title,source,detail,controls){
    const card=node('article','');
    const row=node('div','');
    row.className='row';
    row.append(node('h2',title),node('small',source));
    card.append(row,node('p',detail));
    if(controls.length){
      const buttons=node('div','');
      buttons.className='queueButtons';
      buttons.append(...controls);
      card.append(buttons);
    }
    $('inboxItems').append(card);
    return card;
  }
  function render(){
    const pairPending=!linked&&!rejected;
    const count=pending.length+Number(pairPending);
    const unread=alerts.filter(a=>!a.read).length;
    $('pendingNumber').textContent=count;
    $('pendingParts').textContent='做 T 关联 '+Number(pairPending)+'　个人记忆 '+pending.length;
    $('homeInbox').textContent=count+' 项待确认 · '+unread+' 条未读';
    const tabs={pending:'待我确认 '+count,history:'已处理 '+history.length,alerts:'消息 '+unread};
    document.querySelectorAll('#queues button').forEach(button=>{
      button.textContent=tabs[button.dataset.queue];
      button.setAttribute('aria-pressed',String(button.dataset.queue===queue));
    });
    $('onlyNew').hidden=$('readAll').hidden=queue!=='alerts';
    $('readAll').disabled=!unread;
    $('itemFilter').hidden=queue==='alerts';
    const latest=alerts[0];
    if(latest){
      $('taskNotice').hidden=false;
      $('taskNotice').textContent='最新动态 · '+latest.title+' · '+(latest.pair?pairStatus():latest.state);
    }
    const items=$('inboxItems');
    items.replaceChildren();
    const filter=$('itemFilter').selectedIndex;
    if(queue==='pending'){
      if(pairPending && filter!==2){
        entry('美团-W · 跨日做 T','港股通账户 A · 03690','12/29 卖出、12/30 买入各 500 股。请核对操作意图，费用尚未核实。',
          [action('核对成交',()=>dialog.showModal())]);
      }
      if(filter!==1) for(const note of pending){
        entry(note.type,note.source,note.text||'尚未填写候选内容',[action('核对记忆',()=>review(note))]);
      }
    }else if(queue==='history'){
      for(const receipt of history){
        if(filter && filter!==(receipt.pair?1:2)) continue;
        entry(receipt.title,receipt.state,receipt.source+' · '+receipt.detail,
          receipt.pair?[action('查看成交',()=>dialog.showModal())]:[]);
      }
    }else{
      for(const alert of alerts){
        if(alert.read && $('unreadOnly').checked) continue;
        const buttons=[];
        if(!alert.read) buttons.push(action('标为已读',()=>{alert.read=true;render();}));
        if(alert.pair) buttons.push(action('查看成交',()=>{alert.read=true;render();dialog.showModal();}));
        const links={market:'市场情报',workflow:'工作流编排',models:'模型与费用',tasks:'自动化任务',memory:'记忆与知识库',execution:'任务执行中心'};
        if(links[alert.target]) buttons.push(action('前往'+links[alert.target],()=>{
          alert.read=true;
          render();
          alert.onOpen?.();
          location.hash=alert.target;
        }));
        const detail=alert.pair?'触发时：'+alert.state+' · 当前：'+pairStatus():'通知时：'+alert.state;
        entry(alert.title,alert.read?'已读':'未读',detail,buttons);
      }
    }
    if(!items.childElementCount) items.append(node('article',queue==='alerts'?'暂无符合条件的消息':'当前筛选下没有记录'));
  }
  document.querySelectorAll('#queues button').forEach(b=>{
    b.onclick=()=>{queue=b.dataset.queue;render();};
  });
  $('itemFilter').onchange=$('unreadOnly').onchange=render;
  $('readAll').onclick=()=>{alerts.forEach(a=>a.read=true);render();};
  window.addEventListener('pair-decided',()=>{
    history.unshift({pair:true,title:'美团-W · 跨日做 T',state:pairStatus(),source:'港股通账户 A',
      detail:linked?'已匹配 500 股，费用待核实。':'保留两笔原成交，不计入做 T。'});
    notify('美团做 T 核对',pairStatus(),'chat',true);
  });
  window.addEventListener('hashchange',()=>{if(location.hash==='#inbox') render();});
  return {sync,notify,pairStatus};
})();
