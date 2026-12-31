// Isolated local helper for the five embedded business sketches.
(() => {
  if(window.parent===window) return;
  const page=location.pathname.split('/').pop().replace(/\.html$/,'');
  if(page==='finance' && location.protocol==='https:') return; // 演示预填不能操作本人收支表单。
  const role={dashboard:'财务',finance:'财务',investment:'研究',transaction:'投资','trade-t':'投资'}[page];
  const $=id=>document.getElementById(id);
  const send=data=>parent.postMessage(data,'*');
  const css=document.createElement('link');
  css.rel='stylesheet';
  css.href='page-helper.css';
  document.head.append(css);
  const box=document.createElement('aside');
  box.id='pageHelper';
  box.innerHTML=`
    <div class="phBar"><b>✦ ${role}助手</b><span id="phContext"></span>
      <button id="phToggle" type="button" class="phGo" aria-controls="phBody">展开助手</button></div>
    <div id="phBody" hidden>
      <div><b>本页核对</b><p id="phCheck"></p><div class="phButtons" id="phLinks"></div></div>
      <div>
        <div id="phEntry" hidden>
          <label for="phText">一句话预填 · 按示例格式输入</label>
          <input id="phText" maxlength="90" autocomplete="off">
          <div class="phButtons"><button id="phExample">填入示例</button><button id="phParse">预览字段</button></div>
        </div>
        <p id="phOutput" role="status"></p>
        <button id="phApply" class="phGo" hidden>确认填入表单</button>
        <small>本地规则演示 · 仅核对当前页，不上传、不自动提交。</small>
      </div>
    </div>`;
  document.querySelector('main').before(box);
  let allowed=false, hint=false, draft=null;
  const entry=page==='finance'||page==='transaction';
  function open(show){
    $('phBody').hidden=!show;
    $('phToggle').textContent=show?'收起助手':'展开助手';
    $('phToggle').setAttribute('aria-expanded',String(show));
  }
  function link(label,fn){
    const b=document.createElement('button');
    b.textContent=label;
    b.onclick=fn;
    $('phLinks').append(b);
  }
  function reset(message=''){
    draft=null;
    $('phApply').hidden=true;
    $('phOutput').textContent=message;
  }
  function review(){
    $('phLinks').replaceChildren();
    $('phEntry').hidden=!allowed||!entry;
    let context='',note='';
    if(!allowed){
      context='当前助手或页内核对权限已关闭';
      note='可继续手动录入。请到助手与工具检查启用状态和页内权限。';
      link('查看助手权限',()=>send({helperAction:'settings'}));
      reset();
    }else if(page==='dashboard'){
      context='2026 年 11 月 1–15 日 · 人民币';
      const filter=document.querySelectorAll('main select')[1];
      note=document.body.classList.contains('hidden')?'金额已隐藏，助手同步隐藏金额和比较结果。':
        filter.selectedIndex?'当前分类缺少上期明细，无法计算分类增幅。请选择全部分类查看总额对比。':
        '本期支出 ¥18,200，上月同期 ¥17,000，增加 ¥1,200（7.06%）。本期包含定投，上期缺少分类明细，无法归因。';
      link('打开 12 月收支录入',()=>send({investPage:'finance'}));
    }else if(page==='finance'){
      context='2026 年 12 月 · '+$('progress').textContent;
      note='带出的上月余额仍需逐项确认。当前表单为'+$('form').elements.frequency.value+$('form').elements.direction.value+'，仅支持预填单次收支。';
    }else if(page==='investment'){
      context='示例科技 · 000001 · 示例账户';
      const reports=Array.from(document.querySelectorAll('input[name=report]:checked'),r=>r.value);
      const filter=document.querySelector('[data-filter][aria-selected=true]');
      note='时间线：'+(filter?.dataset.filter||'全部')+'。档案关注核心业务增长和利润率变化。\n'+
        (reports.length?'已勾选示例目录：'+reports.join('、')+'。':'还未选择报告。')+'没有上传原文，不能给出财报结论。';
      link('查看该股动态',()=>send({helperAction:'market'}));
      link('带入股票录成交',()=>send({helperAction:'stock'}));
      link('查看做 T 示例',()=>send({investPage:'trade-t'}));
    }else if(page==='transaction'){
      context=$('account').selectedOptions[0].textContent+' · '+($('symbol').value?$('name').value+' '+$('symbol').value:'尚未选择股票');
      note='方向：'+$('out-side').textContent+' · 成交金额：'+$('out-amount').textContent+'。\n'+$('out-status').textContent+'。'+$('out-fees').textContent+'。费用空白表示未知。';
      if($('currency').value!==( $('market').value==='港股通'?'HKD':'CNY')) note+=' 请核对市场与币种。';
      if(hint){
        note='来自投资档案：示例科技 000001。只带入标的，请重新核对账户。\n'+note;
        link('预览带入标的',()=>preview({stock:'demo-a'}));
        link('忽略带入',()=>{clearHint();reset();review();});
      }
    }else{
      context='示例科技 · 000001 · 示例证券账户';
      note=$('error').textContent||('买入 '+$('buy').textContent+'，卖出 '+$('sell').textContent+'，可匹配 '+$('matched').textContent+'。'+
        '尚未配对：'+$('remaining').textContent+'。'+$('state').textContent+'。\n仅核对数量，本页未确定费用分摊，不推算净收益。');
      link('查看该股动态',()=>send({helperAction:'market'}));
      link('返回投资档案',()=>send({investPage:'investment'}));
    }
    $('phContext').textContent=context;
    $('phCheck').textContent=note;
  }
  function clearHint(){
    hint=false;
    send({stockHandled:true});
  }
  function preview(data){
    reset();
    const form=$('form');
    const lines=[];
    if(page==='finance'){
      if(form.elements.frequency.value!=='单次') return reset('请先手动选择单次记录，固定收支不自动改写。');
      if(!$('date').value || !$('date').value.startsWith('2026-12-')) return reset('请先选择本演示月内的发生日期。');
      if(!categories[data.direction].includes(data.type)) return reset('类型与方向不匹配，请核对分类。');
      lines.push($('date').value+' · 单次'+data.direction+' · '+data.type+' · '+data.name+' · ¥'+data.value);
      if($('name').value||$('value').value||$('category').value) lines.push('确认会替换现有分类、名称及金额。');
    }else{
      const stock=stockData[data.stock];
      if($('holding').value!==data.stock && ['search','symbol','price','qty','commission','tax','other','settlement','remark','time'].some(id=>$(id).value)){
        return reset('当前表单已有其他标的或录入内容。请先手动核对并选择目标股票，未覆盖原表单。');
      }
      const currencyCode=stock.market==='港股通'?'HKD':'CNY';
      if($('holding').value===data.stock && $('currency').value!==currencyCode){
        return reset('成交币种与所选市场不一致，请先手动核对币种。');
      }
      lines.push(stock.display+' · '+currencyCode);
      if(data.side){
        lines.push(data.side+' '+data.qty+' 股 × '+data.price+'。确认将更新方向、数量和价格，沿用页面佣金规则。');
      }else lines.push('仅填入股票与对应市场、币种。');
      lines.push('成交时间、税费和实际结算信息请另行核对。');
    }
    draft=data;
    $('phOutput').textContent=lines.join('\n');
    $('phApply').hidden=false;
  }
  function parse(){
    if(!allowed)return;
    const phrase=$('phText').value.trim();
    if(page==='finance'){
      const m=phrase.match(/^(支出|收入)\s+(\S+)\s+(.{1,60}?)\s+(\d{1,10}(?:\.\d{1,2})?)元?$/);
      if(m&&Number(m[4])>0) return preview({direction:m[1],type:m[2],name:m[3].trim(),value:m[4]});
    }else{
      const m=phrase.match(/^(买入|卖出)\s*(示例科技|000001|示例港股|09999)\s+(\d{1,12})股\s+(\d{1,8}(?:\.\d{1,8})?)$/);
      if(m&&Number(m[3])>0&&Number(m[4])>=0.0001) return preview({side:m[1],stock:['示例科技','000001'].includes(m[2])?'demo-a':'demo-h',qty:m[3],price:m[4]});
    }
    reset('无法识别，请按示例句式填写。表单未修改。');
  }
  function apply(){
    if(!draft||!allowed)return;
    const data=draft;
    const change=field=>field.dispatchEvent(new Event('change',{bubbles:true}));
    if(page==='finance'){
      $('form').elements.direction.value=data.direction;
      change($('form').querySelector('[name=direction]:checked'));
      $('category').value=data.type;
      $('name').value=data.name;
      $('value').value=data.value;
      $('feedback').textContent='';
    }else{
      if($('holding').value!==data.stock){
        $('holding').value=data.stock;
        change($('holding'));
      }
      if(data.side){
        $('form').elements.side.value=data.side;
        $('qty').value=data.qty;
        $('price').value=data.price;
        $('price').dispatchEvent(new Event('input',{bubbles:true}));
      }
      $('error').textContent=$('result').textContent='';
      if(hint && data.stock==='demo-a')clearHint();
    }
    reset('已预填，请核对下方表单。尚未提交。');
    review();
  }
  $('phText').placeholder=page==='finance'?'支出 餐饮 午餐 36元':'买入 示例科技 100股 12.50';
  $('phExample').onclick=()=>{reset();$('phText').value=$('phText').placeholder;};
  $('phText').oninput=()=>reset();
  $('phText').onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing)parse();};
  $('phParse').onclick=parse;
  $('phApply').onclick=apply;
  $('phToggle').onclick=()=>{review();open($('phBody').hidden);};
  for(const type of ['input','change','reset','click']){
    document.querySelector('main').addEventListener(type,event=>{
      if(type==='click'&&!event.target.closest('button'))return;
      if(draft)reset('表单已变化，请重新预览。');
      review();
      if(type==='reset')setTimeout(review,0);
    });
  }
  window.addEventListener('message',event=>{
    if(event.source!==parent||event.data?.pageHelper!==page)return;
    allowed=event.data.allowed===true;
    hint=event.data.stockHint===true;
    review();
    if(hint){open(true);box.scrollIntoView({block:'start'});}
  });
  open(false);
  review();
  send({helperReady:page});
})();
