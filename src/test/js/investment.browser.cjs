// 复用余额回归的测试证券账户，仅在独立本机服务写入合成成交。
const assert = require('node:assert/strict');
module.exports = async function verifyInvestment(page) {
  await page.evaluate(() => { location.hash='investment'; });
  const frame = page.frameLocator('iframe[src*="portfolio.html"]');
  const field = id => frame.locator('#'+id);
  const input = (form,name) => field(form).locator('[name="'+name+'"]');
  async function save(form) {
    const write = page.waitForResponse(r => r.request().method()==='PUT' && r.url().includes('/api/investment/'));
    const read = page.waitForResponse(r => r.request().method()==='GET' && r.url().includes('/api/investment/'));
    await field(form).locator('button.primary').click();
    assert.equal((await write).status(),204);
    await read;
    await field('detail').waitFor();
  }
  await field('create').click();
  for (const [name,value] of Object.entries({code:'600001',name:'合成标的',quantity:'0',cost:'0'}))
    await input('bookForm',name).fill(value);
  await save('bookForm');
  await page.evaluate(() => { location.hash='transaction'; });
  await field('heading').filter({hasText:'买卖成交'}).waitFor();
  for (const [side,day,quantity,price,commission] of [['BUY','02','100','10','5'],['SELL','04','50','12','3']]) {
    await field('trade').click();
    await input('tradeForm','side').selectOption(side);
    for (const [name,value] of Object.entries({time:'2024-12-'+day+'T10:00',quantity,price,commission,otherFee:'0'}))
      await input('tradeForm',name).fill(value);
    await save('tradeForm');
  }
  assert.match(await field('stats').innerText(),/94.5/);
  await page.evaluate(() => { location.hash='trade-t'; });
  await field('pair').click();
  await field('legs').locator('input').nth(0).fill('50');
  await field('legs').locator('input').nth(1).fill('50');
  await input('recordForm','facts').fill('合成跨日关联');
  await save('recordForm');
  assert.match(await field('groups').innerText(),/净差额 ¥94.5/);
  for (const [button,amount] of [['value','660'],['dividend','20'],['review','']]) {
    await field(button).click();
    if (amount) await input('recordForm','amount').fill(amount);
    await input('recordForm','facts').fill('合成复盘数据');
    await save('recordForm');
  }
  assert.match(await field('stats').innerText(),/¥272$/);
  await field('fills').getByText('修订成交').first().click();
  await input('tradeForm','price').fill('10.1');
  await input('tradeForm','reason').fill('合成修订');
  await save('tradeForm');
  assert.match(await field('groups').innerText(),/净差额 ¥89.5/);
  assert.match(await field('stats').innerText(),/¥262$/);
  await field('search').fill('600001');
  await field('symbol').selectOption({index:1});
  await field('title').filter({hasText:'合成标的'}).waitFor();
  // 沿用固定收支回归中的待成交计划，核对实际含费净额只增加一次。
  const dashboard = page.frameLocator('iframe[src*="dashboard.html"]');
  const today = await dashboard.locator('#asOf').inputValue();
  await field('trade').click();
  for (const [name,value] of Object.entries({time:today+'T00:00',quantity:'10',price:'10',commission:'1',otherFee:'2'}))
    await input('tradeForm',name).fill(value);
  await input('tradeForm','ruleId').selectOption({label:'基金计划'});
  await input('tradeForm','planMonth').fill(today.slice(0,7));
  await save('tradeForm');
  // 由本机浏览器生成虚构 PDF，验证快照不参与估值、摘录定位与原件读取。
  await field('quotes').filter({hasText:'模拟公告'}).waitFor();
  await field('refreshFeed').click();
  const synthetic=await page.context().newPage();
  await synthetic.setContent('<p>Revenue 120</p>');
  const buffer=await synthetic.pdf();
  await synthetic.close();
  await field('period').fill('2025-FY');
  await field('pdfFile').setInputFiles({name:'test.pdf',mimeType:'application/pdf',buffer});
  await field('uploadReport').locator('button').click();
  await field('documents').locator('input').check();
  await field('keyword').fill('Revenue');
  await field('findReports').locator('button').click();
  await field('excerpts').filter({hasText:'PDF 第 1 页'}).waitFor();
  assert.match(await field('excerpts').innerText(),/Revenue 120/);
  const download=page.waitForEvent('download');
  await field('documents').getByText('下载原件').click();
  assert.deepEqual(require('node:fs').readFileSync(await (await download).path()),buffer);
  page.once('dialog',dlg=>dlg.accept());
  await field('documents').getByText('删除').click();
  await field('documents').filter({hasText:'暂无匹配报告'}).waitFor();
  assert.equal(await field('excerpts').innerText(),'');
  console.log('Snapshot, local PDF upload, citation, original and deletion passed');
  await page.evaluate(() => { location.hash='finance'; });
  const finance = page.frameLocator('iframe[src*="finance.html"]');
  await finance.locator('#fixedList').filter({hasText:'已关联定投'}).waitFor();
  await finance.locator('#cashTotals').filter({hasText:'118.65'}).waitFor();
  await page.evaluate(() => { location.hash='dashboard'; });
  await dashboard.locator('#monthExpense').filter({hasText:'118.65'}).waitFor();
  console.log('Investment plan net outflow counted once in cashflow and dashboard');
  console.log('Investment replay, fees, cross-day pairing, review, dividend, valuation and revision passed');
};
