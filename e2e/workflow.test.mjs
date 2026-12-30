import { chromium } from 'playwright-core'
import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { mkdir } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'

const origin='http://127.0.0.1:'+(process.env.APP_PORT||8080)
const password=process.env.ADMIN_PASSWORD

test('dispatch a new request across desktop and mobile layouts', {timeout:90000}, async t=>{
  assert.ok(password,'Set ADMIN_PASSWORD for a disposable instance')
  const browser=await chromium.launch({channel:'chrome',headless:true})
  t.after(()=>browser.close())
  const page=await browser.newPage({viewport:{width:1440,height:920}})
  const errors=[]
  page.on('pageerror',e=>errors.push(e.message))
  page.setDefaultTimeout(12000)
  const button=(name)=>page.getByRole('button',{name,exact:true})
  const field=(name)=>page.locator('[name="'+name+'"]')
  const shot=async name=>{
    if(process.env.CAPTURE){
      await mkdir('screenshots',{recursive:true})
      await page.screenshot({path:'screenshots/'+name+'.png',fullPage:true})
    }
  }
  await page.goto(origin)
  await field('login').waitFor()
  await shot('login')
  await field('login').fill('admin')
  await field('password').fill(password)
  await button('Sign in').click()
  await button('New request').waitFor()
  const key=randomUUID().slice(0,6)
  const label='Field station '+key
  const form=async (title,lon)=>{
    await field('label').fill(title)
    await field('item').selectOption('BLANKET')
    await field('quantity').fill('4')
    await field('site').fill('North gate')
    await field('lat').fill('24.132')
    await field('lon').fill(lon)
  }
  await button('Add supply').click()
  await form('Transit depot '+key,'74.205')
  await button('Register supply').click()
  await button('Update inventory').waitFor()
  await button('Close').click()
  await button('New request').click()
  await form(label,'74.213')
  await field('priority').selectOption('URGENT')
  await button('Create request').click()
  await button('Cancel request').waitFor()
  for(let i=0;i<12 && !(await button('Confirm dispatch').isVisible());i++){
    await page.waitForTimeout(500)
    await button('Refresh details').click()
    await button('Cancel request').waitFor()
  }
  await button('Confirm dispatch').click()
  await button('Confirm dispatch').click()
  await page.getByText('Record updated.').waitFor()
  await page.locator('tr').filter({hasText:label}).getByText('In transit').waitFor()
  await shot('overview')
  await page.setViewportSize({width:390,height:844})
  await button(label).click()
  await button('Confirm delivery').waitFor()
  await shot('mobile')
  await button('Confirm delivery').click()
  await field('reason').fill('Confirmed at collection point')
  await button('Confirm delivery').click()
  await page.locator('tr').filter({hasText:label}).getByText('Delivered').waitFor()
  await button('Menu').click()
  await button('Sign out').click()
  await field('login').waitFor()
  assert.deepEqual(errors,[])
})
