// Local fixtures: evidence stays separate from editable candidate text.
(() => {
  const el = id => document.getElementById(id);
  function node(tag,text){
    const item = document.createElement(tag);
    item.textContent = text;
    return item;
  }
  const notes = [];
  let page = 'review';
  let extracted = false;
  function add(type,text,source,evidence,state='review'){
    const note = {type,text,source,evidence,state,version:1};
    notes.unshift(note);
    return note;
  }
  const limit = add('个人规则','美团做 T 最多使用 1/3 仓位','11/15 · 手动设置','美团做 T 仓位上限为三分之一。','saved');
  add('个人偏好','美团保留部分底仓','11/18 · 对话','我想保留一部分美团底仓。','saved');
  add('行为观察','近 30 天有 3 次跨日配对','12/30 · 示例统计','统计区间 12/01–12/30，美团 5 次已确认配对，其中 3 次跨日。','saved');
  add('复盘经验','卖出前先写下买回条件','12/29 · 美团复盘','上次临时改变计划，下次卖出前先写下买回条件。');
  function action(label,fn,primary=false){
    const b = node('button',label);
    if(primary) b.className = 'primary';
    b.onclick = fn;
    return b;
  }
  function archive(note,reason){
    note.state = 'history';
    note.reason = reason;
  }
  function conflict(note){
    if(note.type==='个人规则' && note.state==='review'){
      return notes.find(n=>n.type===note.type && n.state==='saved');
    }
    return note.previous?.state === 'saved' ? note.previous : null;
  }
  function confirmNote(note){
    if(!note.text.trim()) return render('请填写记忆内容。');
    const same = notes.some(n=>n.state==='saved' && n.text.trim()===note.text.trim());
    if(same) return render('已有相同内容，请忽略重复候选。');
    const old = conflict(note);
    if(old) archive(old,'已被替换');
    note.state = 'saved';
    note.text = note.text.trim();
    render('已保存至「我的记忆」'+(old?'，旧版本已归档。':'。'));
  }
  function card(note){
    const item = node('article','');
    const top = node('div','');
    top.className = 'row';
    if(note.type==='个人规则' && note.state==='review'){
      note.version=1+Math.max(...notes.filter(n=>n.type===note.type && n.state!=='review' && n.reason!=='已忽略').map(n=>n.version));
    }
    const heading = node('h2',note.type+' · v'+note.version);
    top.append(heading,node('small',note.reason || note.source));
    item.append(top);
    const old = conflict(note);
    if(note.state==='review'){
      if(old) item.append(node('blockquote','当前 v'+old.version+'　'+old.text));
      const input = node('textarea','');
      input.setAttribute('aria-label','候选内容 · '+note.type);
      input.rows = 2;
      input.maxLength = 300;
      input.value = note.text;
      input.oninput = () => {note.text=input.value;};
      item.append(input);
    }else item.append(node('p',note.text));
    const proof = node('details','');
    proof.open = note.state==='review';
    proof.append(node('summary','查看来源 · '+note.source), node('blockquote',note.evidence || '手动填写，无外部来源。'));
    item.append(proof);
    const buttons = node('div','');
    buttons.className = 'noteActions';
    if(note.state==='review'){
      buttons.append(action(old?'保留原版本':'忽略',()=>{
        archive(note,'已忽略');
        render('候选已忽略，可在历史中查看。');
      }),action(old?'确认替换':'确认保存',()=>confirmNote(note),true));
    }else if(note.state==='saved'){
      if(note.type!=='行为观察') buttons.append(action('修订',()=>{
        if(!notes.some(n=>n.state==='review' && n.previous===note)){
          const draft=add(note.type,note.text,'手动修订 · '+note.source,note.evidence);
          draft.previous=note;
          draft.version=note.version+1;
        }
        switchPage('review','修改候选后再确认，当前版本继续有效。');
      }));
      buttons.append(action('停用',()=>{
        archive(note,'已停用');
        render('已停用，不再参与引用。');
      }));
    }
    if(buttons.childElementCount) item.append(buttons);
    return item;
  }
  function references(){
    const allowed = el('shareNotes').checked;
    const active = notes.filter(n=>n.state==='saved' && n.type!=='行为观察');
    for(const id of ['references','chatNotes']){
      const box = el(id);
      box.replaceChildren();
      if(!allowed || !active.length){
        box.append(node('p',allowed?'暂无生效记忆。':'个人记忆引用已关闭。'));
        continue;
      }
      for(const note of active){
        const ref = node('p',note.text);
        ref.prepend(node('small',note.type+' v'+note.version+' · '+note.source),node('br',''));
        box.append(ref);
      }
    }
  }
  function render(message=''){
    const docs = page==='reports';
    el('documents').hidden = !docs;
    el('noteFilters').hidden = docs;
    el('intake').hidden = page!=='review';
    el('notice').textContent = message;
    document.querySelectorAll('#shelves button').forEach(b=>{
      b.setAttribute('aria-pressed',String(b.dataset.page===page));
    });
    el('shelves').firstElementChild.textContent='待确认 '+notes.filter(n=>n.state==='review').length;
    const list = el('noteList');
    list.replaceChildren();
    const term = el('findNote').value.trim().toLowerCase();
    const type = el('noteType');
    if(!docs){
      for(const note of notes){
        if(note.state!==page || (type.selectedIndex && type.value!==note.type)) continue;
        if([note.text,note.source,note.evidence].join(' ').toLowerCase().includes(term)) list.append(card(note));
      }
      if(!list.childElementCount) list.append(node('article','当前没有符合条件的记录。'));
    }
    references();
    window.investInbox.sync(notes,card,message);
  }
  window.refreshMemoryReview=()=>render();
  function switchPage(next,message){
    page=next;
    el('findNote').value='';
    el('noteType').selectedIndex=0;
    render(message);
  }
  el('extract').onclick=()=>{
    if(extracted) return switchPage('review','此样例已处理，不重复创建。');
    extracted=true;
    add('投资逻辑','看好美团的长期竞争优势','12/30 · 示例对话','我看好美团的长期竞争优势。');
    const draft = add('个人规则','美团做 T 最多使用 1/5 仓位','12/30 · 示例对话','以后美团做 T 最多用五分之一仓位。');
    draft.previous=limit;
    draft.version=2;
    switchPage('review','提取了 2 条候选。临时看行情的想法未保留。');
  };
  el('writeNote').onclick=()=>{
    add('复盘经验','','手动记录 · 美团','');
    switchPage('review','新增美团复盘经验，确认后才会生效。');
    el('noteList').querySelector('textarea').focus();
  };
  el('findNote').oninput=el('noteType').onchange=()=>render();
  el('shareNotes').onchange=references;
  document.querySelectorAll('#shelves button').forEach(b=>b.onclick=()=>switchPage(b.dataset.page));
  function reports(){
    const range=el('period').selectedIndex;
    const box=el('citations');
    box.replaceChildren(node('b',range===0?'两期营业收入同比增加 20%': '仅选一期，无法跨期比较'));
    ['2026 年中报 · 第 8 页','2025 年中报 · 第 6 页'].forEach((title,index)=>{
      if(range && range!==index+1) return;
      const source=node('details','');
      source.append(node('summary',title+' · 展开原文'),node('blockquote','示例公司上半年营业收入为人民币'+(index?100:120)+'万元。'));
      box.append(source);
    });
  }
  el('period').onchange=reports;
  reports();
  render();
})();
