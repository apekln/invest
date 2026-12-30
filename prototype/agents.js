// Local design fixture only. The workbench and existing chat retain their own demo state.
(() => {
  const el = id => document.getElementById(id);
  const presets = [
    {
      name:'投资助手', skill:'跨日做 T 复盘', scope:'港股通账户 A',
      instruction:'先核对成交，再解释配对依据。缺少费用时只列毛价差，不推算净收益。',
      tools:[['读取成交','只读 · 成交时间、价格、数量'],['计算毛价差','计算 · 使用两笔成交'],['发起关联确认','需本人确认 · 不自动写入']],
      tasks:[
        ['核对美团做 T 关联',[0,1,2],'等待本人确认','两笔各 500 股，毛价差 HK$850。仅预览关联申请，未写入账本。'],
        ['查询成交明细',[0],'可读取','可查看账户 A 的两笔示例成交，不创建关联。'],
        ['计算毛价差',[0,1],'可计算','毛价差 HK$850。费用未核实，不提供净收益。']
      ]
    },
    {
      name:'财务助手', skill:'同期支出比较', scope:'本人 · 人民币',
      instruction:'按同一截止日比较支出，单独列出定投变化，避免重复统计。',
      tools:[['读取月度汇总','只读 · 两期支出总额'],['读取分类汇总','只读 · 包含已成交定投']],
      tasks:[
        ['分析 12 月支出变化',[0,1],'可分析','较上月同期增加 ¥1,200，其中定投增加 ¥800，餐饮增加 ¥400。'],
        ['查询本月支出',[0],'可读取','12 月 1–30 日支出 ¥18,200。']
      ]
    },
    {
      name:'研究助手', skill:'跨期财报分析', scope:'本人上传的财报',
      instruction:'仅根据选定财报原文回答，注明报告期及页码。没有原文时停止分析。',
      tools:[['读取财报目录','只读 · 文件和报告期'],['检索财报原文','只读 · 限所选文件']],
      tasks:[['比较两期财报',[0,1],'缺少资料','当前上传文件为 0 份。请先准备两期财报，不使用网络资料补齐。']]
    }
  ];
  const agents = presets.map(template => ({
    template, pageHelp:true, name:template.name, instruction:template.instruction, model:0,
    enabled:true, allowed:template.tools.map(()=>true), task:0, history:[]
  }));
  let current = agents[0];
  const nameOf = agent => agent.name.trim() || '未命名助手';
  function roster(){
    el('roster').replaceChildren(...agents.map(agent => {
      const button = document.createElement('button');
      button.setAttribute('aria-pressed',String(agent === current));
      const sub = document.createElement('small');
      sub.textContent = (agent.enabled ? '启用 · ' : '停用 · ') + agent.template.skill;
      button.append(nameOf(agent),sub);
      button.onclick = () => { current = agent; load(); };
      return button;
    }));
  }
  function evaluate(agent = current, task = agent.task){
    const [title,required,status,detail] = agent.template.tasks[task];
    if(!agent.enabled) return ['助手已停用','模拟任务不会读取任何数据。'];
    const missing = required.filter(i => !agent.allowed[i]).map(i => agent.template.tools[i][0]);
    if(missing.length) return ['权限不足','缺少工具：'+missing.join('、')+'。任务停止。'];
    if(agent.template===presets[0] && task===0 && (linked || rejected)){
      return ['已处理',linked?'已确认关联，无需再申请。':'已拒绝关联，不重复发起申请。'];
    }
    return [status,detail];
  }
  // Scheduled examples use the three original assistants, independently of the selected trial.
  window.taskAssistants = agents.map((agent,index) => ({
    name: () => nameOf(agent),
    pageAccess: () => agent.enabled && agent.pageHelp,
    get model(){ return agent.model; },
    set model(index){
      agent.model=index;
      if(agent===current) el('model').selectedIndex=index;
    },
    check: (task=0) => evaluate(agent,task),
    select: () => { current = agents[index]; load(); }
  }));
  function preview(){
    const [status,detail] = evaluate();
    const box = el('outcome');
    box.dataset.hold = String(!status.startsWith('可'));
    const heading = document.createElement('b');
    heading.textContent = '预计结果 · '+status;
    const text = document.createElement('p');
    text.textContent = detail;
    box.replaceChildren(heading,text);
    el('boundary').textContent = '已选 '+current.allowed.filter(Boolean).length+' / '+current.allowed.length+' 项工具 · '+(current.enabled?'按任务检查所需权限':'助手停用，所有工具暂停');
  }
  function history(){
    el('runs').textContent = current.history.length+' 次';
    const rows = current.history.slice(0,5).map(entry => {
      const row = document.createElement('p');
      const detail = document.createElement('small');
      detail.textContent = entry.detail;
      row.append(entry.label,detail);
      return row;
    });
    el('runHistory').replaceChildren(...(rows.length ? rows : ['还没有试运行记录']));
  }
  function load(){
    roster();
    const template = current.template;
    el('agentName').value = current.name;
    el('instruction').value = current.instruction;
    el('enabled').checked = current.enabled;
    el('pageHelp').checked = current.pageHelp;
    el('model').selectedIndex = current.model;
    el('skill').textContent = template.skill;
    el('scope').textContent = template.scope;
    el('permissions').replaceChildren(...template.tools.map(([name,note],i) => {
      const label = document.createElement('label');
      const text = document.createElement('span');
      const description = document.createElement('small');
      description.textContent = note;
      text.append(name,description);
      const toggle = document.createElement('input');
      toggle.type = 'checkbox';
      toggle.checked = current.allowed[i];
      toggle.onchange = () => { current.allowed[i] = toggle.checked; preview(); };
      label.append(text,toggle);
      return label;
    }));
    el('scenario').replaceChildren(...template.tasks.map(([title]) => new Option(title)));
    el('scenario').selectedIndex = current.task;
    preview();
    history();
  }
  el('duplicate').onclick = () => {
    current = {...current, name:nameOf(current).slice(0,14)+' 副本', allowed:[...current.allowed], enabled:false, history:[]};
    agents.push(current);
    load();
    el('agentName').select();
  };
  el('pageHelp').onchange = e => { current.pageHelp = e.target.checked; };
  el('enabled').onchange = e => { current.enabled = e.target.checked; roster(); preview(); };
  el('agentName').oninput = e => { current.name = e.target.value; roster(); };
  el('instruction').oninput = e => { current.instruction = e.target.value; };
  el('model').onchange = e => { current.model = e.target.selectedIndex; };
  el('scenario').onchange = e => { current.task = e.target.selectedIndex; preview(); };
  el('runDemo').onclick = () => {
    const [status,detail] = evaluate();
    current.history.unshift({label:current.template.tasks[current.task][0]+' · '+status,detail});
    history();
  };
  window.addEventListener('pair-decided',preview);
  load();
})();
