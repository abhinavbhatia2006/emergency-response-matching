import { chromium } from 'playwright-core'
import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { mkdir } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'

const origin = 'http://127.0.0.1:' + (process.env.APP_PORT || 8080)
const password = process.env.ADMIN_PASSWORD

test('dispatch a new request across desktop and mobile layouts', { timeout: 90000 }, async (t) => {
  assert.ok(password, 'Set ADMIN_PASSWORD for a disposable instance')
  const browser = await chromium.launch({ channel: 'chrome', headless: true })
  t.after(() => browser.close())
  const page = await browser.newPage({ viewport: { width: 1440, height: 920 } })
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.setDefaultTimeout(12000)
  const button = (name) => page.getByRole('button', { name, exact: true })
  const field = (name) => page.locator('[name="' + name + '"]')
  const shot = async (name) => {
    if (process.env.CAPTURE) {
      await mkdir('screenshots', { recursive: true })
      await page.screenshot({ path: 'screenshots/' + name + '.png', fullPage: true })
    }
  }
  await page.goto(origin)
  await field('login').waitFor()
  await shot('login')
  // Exercise the real service worker without requesting permission or contacting a push provider.
  const script = await page.evaluate(async () => {
    await navigator.serviceWorker.register('/alerts.js')
    const registration = await navigator.serviceWorker.ready
    const url = registration.active?.scriptURL
    await registration.unregister()
    return url
  })
  assert.equal(script, origin + '/alerts.js')
  await field('login').fill('admin')
  await field('password').fill(password)
  await button('Sign in').click()
  await button('New request').waitFor()
  await button('Account security').click()
  await button('Password recovery').click()
  await field('password').fill(password)
  await button('Create recovery key').click()
  await button('I saved it').waitFor()
  await button('Close').click()
  await button('Reports').click()
  await page.getByText('Demand by intake date').waitFor()
  await button('Overview').click()
  const key = randomUUID().slice(0, 6)
  const label = 'Field station ' + key
  const form = async (title, lon) => {
    await field('label').fill(title)
    await field('item').selectOption('BLANKET')
    await field('quantity').fill('4')
    await field('site').fill('North gate')
    await field('lat').fill('24.132')
    await field('lon').fill(lon)
  }
  await button('Add supply').click()
  await button('Pick on map').click()
  await page.locator('.mapview').click({ position: { x: 210, y: 118 } })
  assert.ok((await field('lat').inputValue()).length > 0)
  await button('Hide map').click()
  await form('Transit depot ' + key, '74.205')
  await button('Register supply').click()
  await button('Update inventory').waitFor()
  await button('Close').click()
  await button('New request').click()
  await form(label, '74.213')
  await field('priority').selectOption('URGENT')
  await button('Create request').click()
  await button('Cancel request').waitFor()
  for (let i = 0; i < 12 && !(await button('Confirm dispatch').isVisible()); i++) {
    await page.waitForTimeout(500)
    await button('Refresh details').click()
    await button('Cancel request').waitFor()
  }
  await button('Confirm dispatch').click()
  await button('Confirm dispatch').click()
  await page.getByText('Record updated.').waitFor()
  await page.locator('tr').filter({ hasText: label }).getByText('In transit').waitFor()
  await shot('overview')
  await button('Coverage map').click()
  await page.locator('.pinlist button').filter({ hasText: label }).click()
  await page.getByText('View location on map').click()
  await page.locator('dialog .mapview').waitFor()
  await button('Close').click()
  await button('Overview').click()
  await page.setViewportSize({ width: 390, height: 844 })
  await button(label).click()
  await button('Confirm delivery').waitFor()
  await shot('mobile')
  await button('Confirm delivery').click()
  await field('reason').fill('Confirmed at collection point')
  await button('Confirm delivery').click()
  await page.locator('tr').filter({ hasText: label }).getByText('Delivered').waitFor()
  await button('Menu').click()
  await button('Sign out').click()
  await field('login').waitFor()
  assert.deepEqual(errors, [])
})

test('community accounts share only a reviewed handoff', { timeout: 100000 }, async (t) => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true })
  t.after(() => browser.close())
  const id = randomUUID().slice(0, 8)
  const secret = randomUUID()
  const button = (page, name) => page.getByRole('button', { name, exact: true })
  const field = (page, name) => page.locator('[name="' + name + '"]')
  async function session(user, signup) {
    const page = await browser.newPage()
    page.setDefaultTimeout(15000)
    await page.goto(origin)
    if (signup) {
      await button(page, signup).click()
      await field(page, 'login').fill(user)
      await field(page, 'password').fill(secret)
      await button(page, 'Create account').click()
      await page.getByText('Account created.', { exact: false }).waitFor()
    }
    await field(page, 'login').fill(user)
    await field(page, 'password').fill(signup ? secret : password)
    await button(page, 'Sign in').click()
    await button(page, 'Sign out').waitFor()
    return page
  }
  async function submission(page, role, title) {
    await button(page, role).click()
    await field(page, 'label').fill(title)
    await field(page, 'item').selectOption('POWER_BANK')
    await field(page, 'site').fill('Transit point')
    // Put this pair at its own point so stock restored by earlier runs cannot win a distance tie.
    await field(page, 'lat').fill(String(parseInt(id.slice(0, 4), 16) / 1000))
    await field(page, 'lon').fill(String(parseInt(id.slice(4), 16) / 1000))
    await field(page, 'contact').fill('desk@example.invalid')
    await button(page, 'Submit for review').click()
    await page.getByText('Awaiting review').waitFor()
  }
  const requester = await session('rq' + id, 'Request help')
  await requester.setViewportSize({ width: 390, height: 844 })
  const provider = await session('sp' + id, 'Offer supplies')
  await submission(requester, 'Request help', 'Request ' + id)
  await submission(provider, 'Offer supplies', 'Supply ' + id)
  if (process.env.CAPTURE) {
    await requester.screenshot({ path: 'screenshots/requester.png', fullPage: true })
    await provider.screenshot({ path: 'screenshots/provider.png', fullPage: true })
  }
  const staff = await session('admin')
  await button(staff, 'Review queue').click()
  for (const title of ['Supply ' + id, 'Request ' + id]) {
    const card = staff.locator('article').filter({ hasText: title })
    await card.getByRole('button', { name: 'Approve' }).click()
    await field(staff, 'note').fill('Availability confirmed')
    await button(staff, 'Approve submission').click()
    await card.waitFor({ state: 'detached' })
  }
  await button(requester, 'Recent updates').click()
  await requester.locator('.inbox li').filter({hasText:'reserved'}).waitFor()
  await button(requester, 'Close').click()
  await requester.getByText('Reserved', { exact: true }).waitFor()
  await button(provider, 'Active pickups').click()
  await provider.getByText('Reserved', { exact: true }).waitFor()
  assert.equal(await provider.getByText('Request ' + id).count(), 0)
  await button(requester, 'Cancel request').click()
  await field(requester, 'note').fill('Resolved locally')
  await button(requester, 'Yes, cancel request').click()
  await requester.getByText('Cancelled', { exact: true }).waitFor()
  await button(provider, 'My offers').click()
  await provider.getByText('1 available', { exact: false }).waitFor()
  await button(staff, 'Team').click()
  await staff.getByRole('textbox', { name: 'Search users' }).fill('rq' + id)
  staff.once('dialog', (dialog) => dialog.accept())
  await staff
    .locator('.member')
    .filter({ hasText: 'rq' + id })
    .getByText('Issue recovery code')
    .click()
  const code = await staff.getByLabel('Recovery code', { exact: true }).inputValue()
  await button(staff, 'Close').click()
  await button(requester, 'Sign out').click()
  await button(requester, 'Forgot password?').click()
  await field(requester, 'login').fill('rq' + id)
  await field(requester, 'code').fill(code)
  const newPassword = randomUUID()
  await field(requester, 'password').fill(newPassword)
  await button(requester, 'Reset password').click()
  await button(requester, 'Sign in').waitFor()
  await field(requester, 'login').fill('rq' + id)
  await field(requester, 'password').fill(newPassword)
  await button(requester, 'Sign in').click()
  await requester.getByText('Cancelled', { exact: true }).waitFor()
})
