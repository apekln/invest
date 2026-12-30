// Fixed-clock simulation. No timers, network calls, or ledger mutations.
(() => {
  const $ = id => document.getElementById(id);
  const titles = ['美团做 T 核对','同期支出分析','两期财报比较'];
  const cents = [12,8,30];
  const assistants = window.taskAssistants;
  const money = value => '¥'+(value/100).toFixed(2);
  const jobs = [];
  let selected;
  function create(kind,when,time,limit=50,notify=true){
    const job = {kind,when,time,limit,notify,paused:false,logs:[],retry:false,id:jobs.length+1};
    jobs.push(job);
    return job;
  }
  selected = create(0,'day','16:30');
  const upstream = create(1,'day','16:20');
  create(2,'file','');
  function schedule(job){
    if(job.paused) return '已暂停';
    if(job.when === 'file') return '等待财报上传';
    if(job.when === 'after') return '等待 #2 同期支出分析成功';
    return (job.time > '16:30' ? '12 月 30 日 ' : '12 月 31 日 ')+job.time;
  }
  function check(job){
    const [state,detail] = assistants[job.kind].check();
    if(['权限不足','助手已停用','缺少资料'].includes(state)) return [state,detail];
    if(job.kind === 0 && rejected) return ['已跳过','已拒绝关联，不重复发起申请。'];
    if(job.kind === 0 && linked) return ['已跳过','这组成交已确认，不重复发起申请。'];
    if(job.limit < cents[job.kind]) return ['超出预算','模拟估算超过单次上限，未执行。'];
    return null;
  }
  function render(){
    $('jobCount').textContent = jobs.filter(j=>!j.paused).length+' 项启用';
    $('jobList').replaceChildren(...jobs.map(job=>{
      const option = document.createElement('button');
      option.setAttribute('aria-pressed',String(job === selected));
      const sub = document.createElement('small');
      sub.textContent = schedule(job)+(job.logs.length ? ' · '+(job.logs[0].state==='等待本人确认' ? window.investInbox.pairStatus() : job.logs[0].state) : '');
      option.append('#'+job.id+'　'+titles[job.kind],sub);
      option.onclick = () => { selected = job; $('timeoutJob').checked = false; render(); };
      return option;
    }));
    const job = selected;
    const assistant = assistants[job.kind];
    $('jobTitle').textContent = '#'+job.id+'　'+titles[job.kind];
    $('pauseJob').textContent = job.paused ? '恢复任务' : '暂停任务';
    $('nextRun').textContent = schedule(job);
    $('triggerRule').textContent = job.when === 'day' ? '每天 '+job.time+' · 包含周末' :
      job.when === 'file' ? '事件触发 · 当前无上传文件' : '依赖触发 · 仅跟随新成功批次';
    $('jobAgent').textContent = assistant.name()+' · 查看权限 →';
    $('jobAgent').onclick = assistant.select;
    const blocked = check(job);
    $('jobCheck').textContent = blocked ? blocked.join(' · ') : '权限与预算检查通过';
    $('jobCost').textContent = money(job.limit)+' 上限 · 模拟估算 '+money(cents[job.kind]);
    $('jobNotify').textContent = job.notify ? '工作台内提醒' : '仅保留执行记录';
    $('runJob').disabled = job.paused || (job.when === 'after' && !job.retry);
    $('runJob').textContent = job.retry ? '重试一次' : job.when === 'after' ? '由 #2 触发' : '模拟触发';
    $('timeoutJob').disabled = $('runJob').disabled;
    $('jobLog').replaceChildren(...job.logs.map(({state,detail})=>{
      const row = document.createElement('p');
      const note = document.createElement('small');
      note.textContent = detail;
      row.append(state==='等待本人确认'?'执行时：'+state+' · 当前：'+window.investInbox.pairStatus():state,note);
      return row;
    }));
    if(!job.logs.length) $('jobLog').textContent = '尚未模拟执行';
  }
  function run(job,timeout=false){
    if(job.paused) return;
    const retry = job.retry;
    job.retry = false;
    let result = check(job);
    if(!result && timeout){
      job.retry = !retry;
      result = ['服务超时',retry ? '重试已用完。本次结束。' : '可手动重试一次。'];
    }
    if(!result){
      const [status,detail] = assistants[job.kind].check();
      result = [status === '等待本人确认' ? status : '已完成',detail];
    }
    const [state,detail] = result;
    job.logs.unshift({state,detail:(retry?'重试 · ':'')+detail});
    job.logs.length = Math.min(5,job.logs.length);
    if(job.notify){
      window.investInbox.notify('自动化 #'+job.id+' · '+titles[job.kind],state,'tasks',state==='等待本人确认');
    }
    // Dependencies are restricted to the fixed root task, so cycles cannot be created.
    if(job === upstream && state === '已完成'){
      const children = jobs.filter(j=>j.when === 'after' && !j.paused);
      children.forEach(child=>run(child));
      job.logs[0].detail += ' 触发下游任务 '+children.length+' 项。';
    }
  }
  $('pauseJob').onclick = () => { selected.paused = !selected.paused; render(); };
  $('runJob').onclick = () => {
    run(selected,$('timeoutJob').checked);
    $('timeoutJob').checked = false;
    render();
  };
  function draft(){
    return {kind:$('jobKind').selectedIndex,when:$('jobWhen').value,time:$('jobTime').value,
      limit:Math.round($('jobLimit').valueAsNumber*100),notify:$('notifyJob').checked};
  }
  function preview(){
    const job = draft();
    $('jobWhen').options[1].disabled = job.kind !== 2;
    if(job.kind !== 2 && job.when === 'file') $('jobWhen').value = job.when = 'day';
    $('timeLabel').hidden = $('jobTime').disabled = job.when !== 'day';
    $('jobPreview').textContent = assistants[job.kind].name()+' · '+schedule(job)+' · 单次估算 '+money(cents[job.kind])+
      (job.limit < cents[job.kind] ? '（超过预算）' : '');
  }
  $('newJob').onclick = () => {
    $('jobForm').reset();
    $('parseNote').textContent = '';
    preview();
    $('jobEditor').showModal();
  };
  $('cancelJob').onclick = () => $('jobEditor').close();
  $('jobForm').oninput = () => { $('parseNote').textContent = ''; preview(); };
  $('parseJob').onclick = () => {
    const phrase = $('phrase').value.replace(/\s/g,'');
    const daily = phrase.match(/^每天([01]\d|2[0-3]):([0-5]\d)(分析支出|核对做T)$/i);
    if(daily){
      $('jobKind').selectedIndex = daily[3] === '分析支出' ? 1 : 0;
      $('jobWhen').value = 'day';
      $('jobTime').value = daily[1]+':'+daily[2];
    }else if(phrase === '上传财报后分析'){
      $('jobKind').selectedIndex = 2;
      $('jobWhen').value = 'file';
    }else{
      $('parseNote').textContent = '无法识别，未修改下方规则。请手动选择。';
      return;
    }
    $('parseNote').textContent = '已填入，请核对下方规则。';
    preview();
  };
  $('jobForm').onsubmit = event => {
    event.preventDefault();
    const {kind,when,time,limit,notify} = draft();
    selected = create(kind,when,time,limit,notify);
    $('timeoutJob').checked = false;
    $('jobEditor').close();
    render();
    $('jobList').lastElementChild.scrollIntoView({block:'nearest',inline:'nearest'});
  };
  window.addEventListener('hashchange',()=>{ if(location.hash === '#tasks') render(); });
  window.addEventListener('pair-decided',render);
  render();
})();
