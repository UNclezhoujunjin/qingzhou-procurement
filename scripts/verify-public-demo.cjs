const { chromium } = require('playwright');
const path = require('node:path');
const fs = require('node:fs');
const assert = require('node:assert/strict');

const out = path.resolve('demo-captures');
const url = 'https://www.wszjj.me/#demo';
fs.mkdirSync(out, { recursive: true });

async function run() {
  const browser = await chromium.launch({ headless: true });
  try {
    const desktop = await browser.newPage({ viewport: { width: 1440, height: 960 } });
    const errors = [], apiCalls = [];
    desktop.on('pageerror', e => errors.push(e.message));
    desktop.on('request', r => { if (new URL(r.url()).pathname.startsWith('/api/')) apiCalls.push(r.method()); });
    await desktop.goto(url, { waitUntil: 'networkidle', timeout: 45000 });
    await desktop.getByRole('heading', { name: '采购协同工作台' }).waitFor();
    await desktop.screenshot({ path: path.join(out, 'guest-dashboard.png'), fullPage: true });
    await desktop.getByRole('button', { name: '库存预警', exact: true }).click();
    await desktop.getByRole('heading', { name: '库存预警', exact: true }).waitFor();
    assert.equal(await desktop.getByRole('row').count(), 5);
    await desktop.screenshot({ path: path.join(out, 'guest-inventory.png'), fullPage: true });
    await desktop.getByRole('button', { name: 'AI 智能体', exact: true }).click();
    await desktop.getByRole('button', { name: 'A4 办公纸还需要补多少？', exact: true }).click();
    await desktop.getByText('建议补货 12 包', { exact: false }).waitFor();
    await desktop.screenshot({ path: path.join(out, 'guest-agent.png'), fullPage: true });
    await desktop.getByRole('button', { name: '带入补货表单' }).click();
    await desktop.getByRole('heading', { name: '提交申请', exact: true }).waitFor();
    await desktop.screenshot({ path: path.join(out, 'guest-workflow.png'), fullPage: true });
    for (const label of ['提交给林主管', '通过审批', '生成采购订单', '确认全量收货']) {
      await desktop.getByRole('button', { name: label, exact: true }).click();
    }
    await desktop.getByRole('heading', { name: '办公纸已入库' }).waitFor();
    await desktop.getByText('库存从 8 包增加到 20 包', { exact: false }).waitFor();
    await desktop.getByRole('button', { name: '库存预警', exact: true }).click();
    const paperRow = desktop.getByRole('row').filter({ hasText: 'OF-001' });
    assert.match(await paperRow.innerText(), /20\s*包/);
    assert.match(await paperRow.innerText(), /正常/);
    assert.equal(apiCalls.length, 0, 'Guest demo must not call business APIs');
    assert.deepEqual(errors, []);
    console.log('DESKTOP PASS: dashboard, inventory, AI example, simulated approval and receipt; no business API calls');
    const mobile = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 });
    await mobile.goto(url, { waitUntil: 'networkidle', timeout: 45000 });
    await mobile.getByRole('heading', { name: '采购协同工作台' }).waitFor();
    await mobile.screenshot({ path: path.join(out, 'guest-mobile.png'), fullPage: true });
    for (const name of ['工作台', '采购与审批', '库存预警', 'AI 智能体']) {
      await mobile.getByRole('button', { name, exact: true }).click();
      const geometry = await mobile.evaluate(() => ({ width: document.documentElement.clientWidth, scroll: document.documentElement.scrollWidth }));
      assert.ok(geometry.scroll <= geometry.width + 1, name + ' mobile document overflow: ' + JSON.stringify(geometry));
    }
    await mobile.getByRole('button', { name: 'A4 办公纸还需要补多少？', exact: true }).click();
    await mobile.getByText('建议补货 12 包', { exact: false }).waitFor();
    console.log('MOBILE PASS: 390px viewport, four tabs and AI example; no page-level horizontal overflow');
  } finally { await browser.close(); }
}

run().catch(e => { console.error(e.message); process.exitCode = 1; });
