// 轻量 DOM 和合成响应：验证入口统一调用与撤权后禁止新汇总。
const fs=require('fs'), vm=require('vm'), assert=require('assert');
class Element {
  constructor(tag='div'){this.tag=tag;this.children=[];this.listeners={};this.textContent='';this.disabled=false;this.value='';this.attributes={};}
  append(...items){for(const item of items){item.parentElement=this;this.children.push(item);}}
  prepend(item){item.parentElement=this;this.children.unshift(item);}
  after(item){const parent=this.parentElement;item.parentElement=parent;parent.children.splice(parent.children.indexOf(this)+1,0,item);}
  querySelector(selector){return selector==='h1'?this.children.find(e=>e.tag==='h1'):null;}
  addEventListener(name,fn){this.listeners[name]=fn;}
  setAttribute(name,value){this.attributes[name]=value;}
  async fire(name){if(this.disabled)return;return this.listeners[name]?.();}
}
const roots={};
for(const key of ['#tasks','#execution','#workflow']){ roots[key]=new Element('main'); roots[key].append(new Element('h1')); }
let status=200;
const calls=[];
const payload={current:{start:'2024-03-01',end:'2024-03-15',amount:'100.00000000'},previous:{start:'2024-02-01',end:'2024-02-15',amount:'50.00000000'},deltaAmount:'50.00000000',deltaPercent:'100.00',percentStatus:'AVAILABLE'};
const context=vm.createContext({
 document:{querySelector:s=>roots[s]||null,createElement:t=>new Element(t)},
 location:{pathname:'/prototype/workbench.html',protocol:'https:'},Intl,Date,URLSearchParams,
 fetch:async(url,options)=>{calls.push({url,options});return {ok:status===200,status,json:async()=>payload};}
});
vm.runInContext(fs.readFileSync('prototype/finance-assistant-panel.js','utf8'),context);
const getPanel=key=>roots[key].children.find(e=>e.className==='finance-live-panel');
(async()=>{
  for(const key of Object.keys(roots)) assert(getPanel(key),key);
  const workflow=getPanel('#workflow'), controls=workflow.children[2], date=controls.children[0].children[0];
  const start=controls.children[1], summary=controls.children[2], message=workflow.children[3], result=workflow.children[4];
  assert(summary.disabled);
  await start.fire('click'); assert(result.textContent.includes('100')); assert(!summary.disabled);
  status=403; await summary.fire('click');
  assert(message.textContent.includes('权限不足')); assert(message.textContent.includes('步骤已完成'));
  assert.strictEqual(result.textContent,''); assert(!summary.disabled);
  status=200; await summary.fire('click'); assert(message.textContent.includes('重新检查授权')); assert(result.textContent.includes('100'));
  date.value='2024-02-15'; await date.fire('change'); assert(summary.disabled); assert.strictEqual(result.textContent,'');
  const task=getPanel('#tasks'), taskStart=task.children[2].children[1]; status=401; await taskStart.fire('click');
  assert(task.children[3].textContent.includes('登录已失效')); assert.strictEqual(task.children[4].textContent,'');
  assert(calls.every(c=>c.url.startsWith('/api/assistant/finance/expense-comparison?asOf=')&&c.options.credentials==='same-origin'));
  assert.strictEqual(calls.length,4);
  console.log('live entry, revocation, reauthorization, date change and session tests passed');
})().catch(e=>{console.error(e);process.exitCode=1;});
(async()=>{
  const root=new Element('main');root.append(new Element('h1'));
  let perm={assistantEnabled:true,toolEnabled:true,scopeEnabled:true}, status=200, submitted;
  const context=vm.createContext({document:{querySelector:s=>s==='#agents'?root:null,createElement:t=>new Element(t)},
    window:{addEventListener(){}},location:{pathname:'/prototype/workbench.html',protocol:'https:',hash:'#agents'},Intl,Date,URLSearchParams,
    fetch:async(url,options)=>{
      if(options.method==='PUT' && status===200) submitted=JSON.parse(options.body);
      return {ok:status===200,status,json:async()=>perm};
    }});
  vm.runInContext(fs.readFileSync('prototype/finance-assistant-panel.js','utf8'),context);
  await new Promise(resolve=>setImmediate(resolve));
  const panel=root.children.find(e=>e.className==='finance-live-panel');
  const fields=panel.children[2],actions=panel.children[3],save=actions.children[0],refresh=actions.children[1],message=panel.children[4];
  assert.strictEqual(fields.disabled,false);
  assert.strictEqual(fields.children[0].children[0].checked,true);
  fields.children[0].children[0].checked=false;
  await save.fire('click');assert.strictEqual(submitted.assistantEnabled,false);assert(message.textContent.includes('已保存'));
  status=503;await refresh.fire('click');assert(fields.disabled);assert(save.disabled);assert.strictEqual(refresh.disabled,false);
  status=200;perm={assistantEnabled:false,toolEnabled:true,scopeEnabled:true};await refresh.fire('click');
  assert.strictEqual(fields.disabled,false);assert.strictEqual(fields.children[0].children[0].checked,false);
  console.log('server permission settings, save and retry tests passed');
})().catch(e=>{console.error(e);process.exitCode=1;});
(async()=>{
  const main=new Element('main');main.append(new Element('h1'));
  let network=false;
  const context=vm.createContext({document:{querySelector:s=>s==='main'?main:null,createElement:t=>new Element(t)},
    window:{addEventListener(){}},location:{pathname:'/prototype/finance.html',protocol:'file:'},Intl,Date,URLSearchParams,
    fetch:async()=>{network=true;throw new Error('unexpected');}});
  vm.runInContext(fs.readFileSync('prototype/finance-assistant-panel.js','utf8'),context);
  const panel=main.children.find(e=>e.className==='finance-live-panel');assert(panel);
  await panel.children[2].children[1].fire('click');
  assert(panel.children[3].textContent.includes('HTTPS'));assert.strictEqual(panel.children[4].textContent,'');assert(!network);
  console.log('embedded finance entry and offline failure tests passed');
})().catch(e=>{console.error(e);process.exitCode=1;});
