// 仅使用登录回归创建的隔离账号，验证工作台内跨年确认、模式切换和历史读取。
const assert = require('node:assert/strict');
module.exports = async function verifyBalances(page) {
  await page.evaluate(() => { location.hash = 'balances'; });
  const frame = page.frameLocator('iframe[src*="balances.html"]');
  const field = id => frame.locator('#' + id);
  const amount = key => frame.locator('#components [name=' + key + ']');
  const card = name => frame.locator('article').filter({hasText:name});
  // 等待对应写入及其后的月度重查，避免沿用上一次保存状态。
  async function save(form) {
    const write = page.waitForResponse(r => r.request().method() === 'PUT' && r.url().includes('/balances/'));
    await field(form).locator('button.primary').click();
    assert.equal((await write).status(),204);
    await field('message').filter({hasText:'已保存'}).waitFor();
  }
  async function create(kind, name) {
    await field('newAccount').click();
    await field('kind').selectOption(kind);
    await field('name').fill(name);
    await save('accountForm');
  }
  await field('month').fill('2024-12');
  await create('SECURITIES','测试券商');
  await card('测试券商').getByText('录入余额').click();
  await amount('cash').fill('20000');
  await amount('holding').fill('80000');
  await amount('fund').fill('10000');
  await save('balanceForm');
  assert.equal(await field('assets').innerText(),'¥110,000');
  await create('CREDIT','测试负债');
  assert.equal(await field('net').innerText(),'暂不计算');
  await card('测试负债').getByText('录入余额').click();
  await amount('principal').fill('1000');
  await amount('interest').fill('12.50');
  await save('balanceForm');
  assert.equal(await field('net').innerText(),'¥108,987.5');
  await field('month').fill('2025-01');
  await field('progress').filter({hasText:'待确认 2 户'}).waitFor();
  assert.equal(await field('assets').innerText(),'未记录');
  await card('测试券商').getByText('核对上月值').click();
  assert.equal(await amount('fund').inputValue(),'10000');
  await field('mode').selectOption('TOTAL');
  await amount('amount').fill('115000');
  await save('balanceForm');
  assert.equal(await field('assets').innerText(),'¥115,000');
  await card('测试负债').getByText('核对上月值').click();
  await save('balanceForm');
  assert.equal(await field('net').innerText(),'¥113,987.5');
  await page.setViewportSize({width:1280,height:800});
  await field('month').fill('2024-12');
  await field('net').filter({hasText:'108,987.5'}).waitFor();
  await field('newAccount').click();
  assert.equal(await field('bank').locator('option').count(),15);
  await field('bank').selectOption('OTHER');
  await field('custom').fill('测试银行');
  await field('name').fill('测试活期');
  await save('accountForm');
  await card('测试活期').getByText('录入余额').click();
  assert.equal(await amount('amount').inputValue(),'');
  await amount('amount').fill('0');
  await save('balanceForm');
  assert.equal(await field('net').innerText(),'¥108,987.5');
  console.log('Balance history, carry-forward, components, debt and explicit zero passed');
};
