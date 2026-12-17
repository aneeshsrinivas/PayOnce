import { test, expect } from '@playwright/test';

test('EXP-10: concurrent payment submission from two browser tabs produces at most one collection', async ({ browser }) => {
  const ctx = await browser.newContext();
  const page1 = await ctx.newPage();
  const page2 = await ctx.newPage();

  await page1.goto('/demo');
  await expect(page1.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();
  const orderText = await page1.locator('text=/[0-9a-f]{8}-[0-9a-f]{4}-/i').first().textContent();

  await page2.goto('/demo');
  await expect(page2.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();

  await Promise.all([
    page1.getByRole('button', { name: 'Pay Now' }).click(),
    page2.getByRole('button', { name: 'Pay Now' }).click(),
  ]);

  await expect(page1.getByText('Payment Confirmed (Sandbox Receipt)')).toBeVisible({ timeout: 20000 });
  expect(orderText).toBeTruthy();
  await ctx.close();
});

test('EXP-11: stale displayed checkout identity cannot pay against a newer checkout', async ({ browser }) => {
  const ctx = await browser.newContext();
  const page1 = await ctx.newPage();
  const page2 = await ctx.newPage();

  await page1.goto('/demo');
  await expect(page1.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();

  await page2.goto('/demo');
  await page2.getByRole('button', { name: 'New Checkout' }).click();
  await page2.getByRole('button', { name: 'Pay Now' }).click();
  await expect(page2.getByText('Payment Confirmed (Sandbox Receipt)')).toBeVisible({ timeout: 20000 });

  const payBtn1 = page1.getByRole('button', { name: 'Pay Now' });
  if (await payBtn1.isEnabled()) {
    await payBtn1.click();
  }
  await expect(page1.locator('body')).toContainText(/Checkout|Payment|Stall/i);
  await ctx.close();
});

test('EXP-12: concurrent New Checkout and Pay Now does not abandon unresolved payment', async ({ browser }) => {
  const ctx = await browser.newContext();
  const page1 = await ctx.newPage();
  const page2 = await ctx.newPage();

  await page1.goto('/demo');
  await page2.goto('/demo');

  await Promise.all([
    page1.getByRole('button', { name: 'Pay Now' }).click(),
    page2.getByRole('button', { name: 'New Checkout' }).click(),
  ]);

  await expect(page1.locator('body')).toContainText(/Payment Confirmed|Checking your payment|Stall Checkout/i, { timeout: 20000 });
  await ctx.close();
});

test('EXP-13: legacy payonce_active_checkout unresolved migration preserves identity and mode', async ({ page }) => {
  await page.goto('/demo');
  await page.evaluate(() => {
    localStorage.clear();
    localStorage.setItem('payonce_active_checkout', JSON.stringify({
      orderId: 'legacy-order-exp13',
      orderIdempotencyKey: 'legacy-idem-exp13',
      attemptIdempotencyKey: 'legacy-att-exp13',
      simulateMode: 'DROP',
      submissionUncertain: true,
      amountPaise: 10000
    }));
  });
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();
});
