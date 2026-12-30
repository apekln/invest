// 仅验证浏览器演示权限逻辑，不代表服务端授权或真实浏览器验收。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const html = fs.readFileSync('prototype/workbench.html','utf8');
const source = html.slice(html.indexOf('function respond(question)'), html.indexOf("get('#ask').onsubmit")) +
  html.slice(html.indexOf('function askTopic(question)'), html.indexOf("get('#verify').onclick"));
const output = {textContent:'',hidden:true,focus(){}};
let permission = ['助手已停用','模拟任务不会读取任何数据。'];
const messages=[];
const context = vm.createContext({
  window:{taskAssistants:[{check:()=>permission},{check:()=>permission},{check:()=>permission}]},
  get:()=>output, homeQuerySeq:0, location:{protocol:'file:'}, linked:true, rejected:false, active:'chat', sessions:{chat:{}},
  addMessage:(...args)=>messages.push(args), renderThread:()=>{}
});
vm.runInContext(source,context);
context.respond('生成复盘草稿');
assert(output.textContent.includes('助手已停用'));
context.askTopic('生成复盘草稿');
assert(!context.sessions.chat.hasDraft);
assert(messages.some(m=>m[1].includes('助手已停用')));
permission=['可读取',''];
context.askTopic('生成复盘草稿');
assert(context.sessions.chat.hasDraft);

const workflow = fs.readFileSync('prototype/workflow.js','utf8');
const join = workflow.slice(workflow.indexOf('  function join(r)'),workflow.indexOf('  function branch(r,id)'));
let financeAllowed=false;
const wf=vm.createContext({agents:[{check:()=>['可读取',''],name:()=> '投资助手'},
  {check:()=>financeAllowed?['可分析','']:['助手已停用','已停止'],name:()=> '财务助手'}],
  draw:()=>{},stop:r=>{r.end='已生成';},focus:'finance'});
vm.runInContext(join,wf);
const run={finance:{facts:'示例',extra:''},investment:{facts:'示例'},blocked:{},version:1,id:1};
wf.join(run);
assert(!run.study);
assert(run.blocked.output.includes('财务助手'));
financeAllowed=true;
wf.join(run);
assert(run.study);
assert(!run.blocked.output);
console.log('prototype assistant disabled and source recheck tests passed');
(async()=>{
  const query=html.slice(html.indexOf('async function queryExpenseAssistant()'),html.indexOf('function respond(question)'));
  let status=403;
  const live=vm.createContext({Intl,Date,URLSearchParams,fetch:async()=>({ok:status===200,status,json:async()=>({
    current:{start:'2024-03-01',end:'2024-03-15',amount:'3120.00000000'},previous:{amount:'3000.00000000'},
    percentStatus:'AVAILABLE',deltaAmount:'120.00000000',deltaPercent:'4.00'
  })})});
  vm.runInContext(query,live);
  assert((await live.queryExpenseAssistant()).includes('权限不足'));
  status=200;
  const result=await live.queryExpenseAssistant();
  assert(result.includes('3120'));
  assert(result.includes('4.00%'));
  assert(result.includes('不能推断变化原因'));
  console.log('live assistant result and authorization failure tests passed');
})().catch(e=>{console.error(e);process.exitCode=1;});
