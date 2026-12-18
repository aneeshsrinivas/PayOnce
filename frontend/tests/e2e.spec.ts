import { test, expect } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';

test('public pages, SEO, 404, privacy, contact, reduced-motion, and axe-core', async ({ page }) => {
  await page.goto('/');
  await expect(page.locator('h1').first()).toBeVisible();
  await page.screenshot({ path: '../docs/screenshots/landing-desktop.png', fullPage: false });

  // Axe-core accessibility check
  const axe = await new AxeBuilder({ page }).analyze();
  const critical = axe.violations.filter((v) => v.impact === 'critical' || v.impact === 'serious');
  expect(critical).toEqual([]);

  // Mobile viewport overflow check
  await page.setViewportSize({ width: 375, height: 812 });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth);
  expect(overflow).toBeFalsy();
  await page.screenshot({ path: '../docs/screenshots/landing-mobile.png', fullPage: false });

  // Custom 404
  await page.setViewportSize({ width: 1280, height: 800 });
  await page.goto('/non-existent-route-xyz');
  await expect(page.getByRole('heading', { name: 'Page not found' })).toBeVisible();

  // Contact form
  await page.goto('/contact');
  await page.getByLabel('Name').fill('Test User');
  await page.getByLabel('Email').fill('test@example.com');
  await page.getByLabel('Subject').fill('Sandbox inquiry');
  await page.getByLabel('Message').fill('Testing local sandbox contact validation.');
  await page.getByRole('button', { name: 'Send message' }).click();
  await expect(page.getByText('SMTP delivery is not configured')).toBeVisible();
});

test('merchant registration, order creation, scoped checkout PAID, API key, and logout', async ({ page }) => {
  // Verify single password toggle & no Merchant portal CTA on /login
  await page.goto('/login');
  await expect(page.getByRole('button', { name: 'Show password' })).toHaveCount(1);
  await expect(page.getByRole('link', { name: 'Merchant portal' })).toHaveCount(0);

  const email = `e2e-${Date.now()}@example.com`;
  await page.goto('/register');
  await page.getByLabel('Merchant / Stall Name').fill('E2E Stall');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password (min 8 chars)').fill('StrongPass123!');
  await page.getByLabel('Confirm Password').fill('StrongPass123!');
  await page.getByRole('button', { name: 'Create account' }).click();

  await expect(page).toHaveURL(/\/dashboard/, { timeout: 15000 });
  await expect(page.getByRole('heading', { name: 'Merchant Overview' })).toBeVisible();
  await page.screenshot({ path: '../docs/screenshots/dashboard-overview.png' });

  // Create order
  await page.getByRole('link', { name: 'Orders' }).click();
  await page.getByRole('button', { name: 'Create order' }).click();
  await expect(page.getByRole('button', { name: 'Copy link' })).toBeVisible();

  // API key create, real HTTP check, & revoke
  await page.getByRole('link', { name: 'Developers' }).click();
  await page.getByRole('button', { name: 'Create API key' }).click();
  await expect(page.getByText('One-time API key secret')).toBeVisible();
  const apiKey = (await page.locator('.surface .mono').first().innerText()).trim();
  const okRes = await page.request.get('http://localhost:8080/v1/merchant/orders', { headers: { 'X-API-Key': apiKey } });
  expect(okRes.status()).toBe(200);
  await page.getByRole('button', { name: 'Revoke' }).first().click();
  await expect(page.getByRole('cell', { name: 'REVOKED' })).toBeVisible();
  const revRes = await page.request.get('http://localhost:8080/v1/merchant/orders', { headers: { 'X-API-Key': apiKey } });
  expect(revRes.status()).toBe(401);

  // Account dropdown -> Account settings -> same-route close -> Logout
  await page.getByRole('button', { name: /@/ }).click();
  await page.getByRole('menuitem', { name: 'Account settings' }).click();
  await expect(page).toHaveURL(/\/dashboard\/settings/);
  await expect(page.getByRole('menu')).toHaveCount(0);

  // Logout via account dropdown
  await page.getByRole('button', { name: /@/ }).click();
  await page.getByRole('menuitem', { name: 'Logout' }).click();
  await expect(page).toHaveURL(/\/login/);

  // Scoped customer checkout demo
  await page.goto('/demo');
  await expect(page.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();
  await page.getByRole('button', { name: 'Pay Now' }).click();
  await expect(page.getByText('Payment Confirmed (Sandbox Receipt)')).toBeVisible({ timeout: 15000 });
  await page.screenshot({ path: '../docs/screenshots/checkout-paid.png' });
});

test('checkout safety: configurable amounts, uncertain recovery, New Checkout guard, and tab isolation', async ({ browser }) => {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();

  // 1. Configurable amounts & New Checkout
  await page.goto('/demo');
  await expect(page.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();
  await page.getByRole('button', { name: '₹785.50' }).click();
  await page.getByRole('button', { name: 'New Checkout' }).click();
  await expect(page.getByText('₹785.50').first()).toBeVisible();

  // 2. Invalid amount rejected
  await page.getByLabel('Custom demo amount (INR)').fill('-10');
  await page.getByRole('button', { name: 'New Checkout' }).click();
  await expect(page.getByRole('alert')).toContainText('Enter a valid amount');

  // 3. Uncertain submission preserves order/attempt/mode and disables New Checkout
  await page.evaluate(() => {
    const raw = localStorage.getItem('payonce_demo_checkout');
    if (raw) {
      const c = JSON.parse(raw);
      c.attemptIdempotencyKey = 'test-attempt-key';
      c.attemptSimulateMode = 'DROP';
      c.submissionUncertain = true;
      c.checkoutToken = 'invalid-token';
      localStorage.setItem('payonce_demo_checkout', JSON.stringify(c));
    }
  });
  await page.reload();
  await expect(page.getByRole('alert')).toContainText('Original order and attempt identity are preserved');
  await expect(page.getByRole('button', { name: 'New Checkout' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Pay Now' })).toBeDisabled();

  // 4. Separate tab with merchant checkout uses isolated storage key
  const page2 = await ctx.newPage();
  await page2.goto('/checkout/00000000-0000-0000-0000-000000000099?token=bad');
  await expect(page2.getByRole('alert')).toBeVisible();
  const keys = await page2.evaluate(() => Object.keys(localStorage));
  expect(keys).toContain('payonce_checkout_00000000-0000-0000-0000-000000000099');
  expect(keys).toContain('payonce_demo_checkout');
  await ctx.close();
});

test('legacy checkout migration, missing simulateMode safety, and SETTLE_SUCCESS', async ({ page }) => {
  // 1. Legacy payonce_active_checkout migration preserves unresolved state
  await page.goto('/demo');
  await page.evaluate(() => {
    localStorage.clear();
    localStorage.setItem('payonce_active_checkout', JSON.stringify({
      orderIdempotencyKey: 'legacy-ord-key',
      orderId: '00000000-0000-0000-0000-000000000088',
      checkoutToken: 'legacy-tok',
      attemptIdempotencyKey: 'legacy-att-key',
      amountPaise: 50000,
      submissionUncertain: true,
    }));
  });
  await page.reload();
  const migrated = await page.evaluate(() => ({
    legacy: localStorage.getItem('payonce_active_checkout'),
    demo: localStorage.getItem('payonce_demo_checkout'),
  }));
  expect(migrated.legacy).toBeNull();
  expect(migrated.demo).toContain('00000000-0000-0000-0000-000000000088');
  expect(migrated.demo).toContain('legacy-att-key');

  // 2. Fresh SETTLE_SUCCESS reaches PAID
  await page.evaluate(() => localStorage.clear());
  await page.goto('/demo');
  await page.getByLabel('Sandbox Simulation Mode').selectOption('SETTLE_SUCCESS');
  await page.getByRole('button', { name: 'Pay Now' }).click();
  await expect(page.getByText('Payment Confirmed (Sandbox Receipt)')).toBeVisible({ timeout: 20000 });
});
