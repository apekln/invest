// 每次切换档案都重置文件和引用，旧响应不得覆盖新标的。
(() => {
  const el = id => document.getElementById(id);
  const time = t => new Date(t*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'});
  const states = {READY:'已解析',PARTIAL:'部分页无文字',EMPTY:'无可检索文字，需文字版'};
  const message = el('researchStatus');
  let current;
  function node(tag,text) {
    const n=document.createElement(tag);
    n.textContent=text;
    return n;
  }
  function button(text,fn) {
    const b=node('button',text);
    b.onclick=fn;
    return b;
  }

  window.loadResearch = book => {
    const context={};
    current=context;
    const base='/api/investment/'+book;
    let reports=[], busy=false;
    el('uploadReport').reset();
    el('findReports').reset();
    el('periodFilter').value='';
    el('refreshFeed').disabled=true;
    for (const id of ['sourceInfo','quotes','documents','excerpts']) el(id).replaceChildren();

    // 共用会话失效处理，禁止打印检索词、文档和行情内容。
    async function request(path,method='GET',data) {
      const options={method,cache:'no-store',signal:AbortSignal.timeout(30000)};
      if (data) {
        const pdf=data instanceof File;
        options.headers={'Content-Type':pdf?'application/pdf':'application/json'};
        options.body=pdf?data:JSON.stringify(data);
      }
      const response=await window.investFetch(base+path,options);
      if (!response.ok) {
        console.warn('Research request failed',response.status,response.headers.get('X-Request-Id'));
        throw new Error(response.status===409?'文件重复、正在处理或记录已变化，请重新读取。':
          response.status===400?'请检查报告期、文档格式、大小和所选范围。加密或损坏的文件无法处理。':'请求未完成，请稍后重试。');
      }
      if (response.status===204) return;
      return response.headers.get('Content-Type').includes('octet-stream')?response.blob():response.json();
    }
    async function run(task) {
      if (busy || current!==context) return;
      busy=true;
      message.textContent='正在处理…';
      el('research').inert=true;
      try {
        await task();
        if (current===context) message.textContent='';
      } catch (err) {
        if (current===context) message.textContent=err.name==='Error'?err.message:'操作未完成，请重新读取档案。';
      } finally {
        busy=false;
        if (current===context) el('research').inert=false;
      }
    }

    // 同时展示行情和汇率时点，缺少汇率时不猜测人民币参考价。
    async function read(auto=false) {
      const data=await request('/research');
      if (current!==context) return;
      el('sourceInfo').textContent=data.enabled?'参考快照 · 上海时间 · 不计入持仓和收益':'未配置行情源，不能刷新。';
      el('refreshFeed').disabled=!data.enabled;
      const quotes=el('quotes');
      quotes.replaceChildren();
      if (!data.snapshots.length) quotes.append(node('p','暂无快照'));
      const history=node('details','');
      history.append(node('summary','历史快照'));
      for (const [index,s] of data.snapshots.entries()) {
        const item=node('article',s.source+' · '+s.currency+' '+s.price+'  ·  '+time(s.observed));
        if (s.source==='隔离模拟源') item.append(node('p','合成数据 · 非实时 · 无费用 · 公告地址仅作示例'));
        if (Date.now()-s.fetched*1000>60000) item.append(node('p','历史数据，距获取已超过一分钟。'));
        if (s.currency!=='CNY') item.append(node('p',s.rate==null?'缺少汇率，无法折算':
          '汇率 '+s.rate+'（'+time(s.rateAt)+'） · 参考单价 ¥'+(s.price*s.rate).toFixed(4)));
        item.append(node('p','获取于 '+time(s.fetched)),node('h3',s.title),node('p',time(s.published)+' · '+s.url));
        (index?history:quotes).append(item);
      }
      if (data.snapshots.length>1) quotes.append(history);
      reports=data.reports;
      renderReports();
      // 仅已授权源在打开档案时按需刷新，失败保留原快照，财报检索不会触发行情请求。
      if (auto && data.automatic && (!data.snapshots.length || Date.now()-data.snapshots[0].fetched*1000>=60000)) {
        try {
          await request('/snapshots','POST');
          if (current===context) await read();
        } catch {
          throw new Error('自动刷新失败，当前仅展示上次读取的资料。');
        }
      }
    }
    function renderReports() {
      const list=el('documents');
      list.replaceChildren();
      el('excerpts').replaceChildren();
      for (const doc of reports.filter(d=>d.period.includes(el('periodFilter').value.trim()))) {
        const item=node('article',''), label=node('label',''), check=node('input','');
        check.type='checkbox';
        check.value=doc.id;
        check.onchange=()=>el('excerpts').replaceChildren();
        label.className='actions';
        label.append(check,doc.period+' · '+states[doc.state]+' · '+time(doc.uploaded)+' · '+doc.id.slice(0,8));
        const path='/reports/'+doc.id;
        const actions=node('div','');
        actions.className='actions';
        actions.append(button('下载原件',()=>run(async()=>{
          const blob=await request(path);
          if (current!==context) return;
          const a=node('a','');
          a.href=URL.createObjectURL(blob);
          a.download=doc.period+'-'+doc.id+'.pdf';
          a.click();
          setTimeout(()=>URL.revokeObjectURL(a.href),10000);
        })),button('核对期间并重试',()=>{
          const period=prompt('报告期（年份-Q1 / H1 / Q3 / FY）',doc.period);
          if (period) run(async()=>{
            await request(path,'PUT',{period,previous:doc.period});
            await read();
          });
        }),button('删除',()=>{
          if (confirm('永久删除此报告原件和解析内容？')) run(async()=>{
            await request(path,'DELETE');
            await read();
          });
        }));
        item.append(label,actions);
        list.append(item);
      }
      if (!list.childElementCount) list.append(node('p','暂无匹配报告'));
    }
    el('periodFilter').oninput=renderReports;
    el('refreshFeed').onclick=()=>run(async()=>{await request('/snapshots','POST'); await read();});
    el('uploadReport').onsubmit=e=>{
      e.preventDefault();
      const file=el('pdfFile').files[0];
      if (!file || file.size>5242880) {message.textContent='请选择不超过 5 MB 的 PDF';return;}
      run(async()=>{
        await request('/reports/upload/'+el('period').value,'POST',file);
        if (current!==context) return;
        el('uploadReport').reset();
        el('periodFilter').value='';
        await read();
      });
    };
    el('keyword').oninput=()=>el('excerpts').replaceChildren();
    el('findReports').onsubmit=e=>{
      e.preventDefault();
      const ids=Array.from(el('documents').querySelectorAll('input:checked'),i=>i.value);
      const term=el('keyword').value.trim();
      if (!term || !ids.length || ids.length>5) {message.textContent='请输入关键词并选择 1–5 份报告。';return;}
      run(async()=>{
        const out=el('excerpts');
        out.replaceChildren();
        const hits=await request('/reports/search','POST',{ids,term});
        if (current!==context) return;
        for (const h of hits) {
          const row=node('article',h.period+' · '+h.id.slice(0,8)+' · '+states[h.state]);
          row.append(node('p',h.page?'PDF 第 '+h.page+' 页\n'+h.excerpt:'资料不足，未命中关键词。'));
          out.append(row);
        }
      });
    };
    run(()=>read(true));
  };
})();
