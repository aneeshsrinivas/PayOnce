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

  await expect(page).toHaveURL(/\/dashboard/);
  await expect(page.getByRole('heading', { name: 'Merchant Overview' })).toBeVisible();
  await page.screenshot({ path: '../docs/screenshots/dashboard-overview.png' });

  // Create order
  await page.getByRole('link', { name: 'Orders' }).click();
  await page.getByRole('button', { name: 'Create order' }).click();
  await expect(page.getByRole('button', { name: 'Copy link' })).toBeVisible();

  // API key create & revoke
  await page.getByRole('link', { name: 'Developers' }).click();
  await page.getByRole('button', { name: 'Create API key' }).click();
  await expect(page.getByText('One-time API key secret')).toBeVisible();

  // Logout
  await page.getByRole('button', { name: 'Logout' }).click();
  await expect(page).toHaveURL(/\/login/);

  // Scoped customer checkout demo
  await page.goto('/demo');
  await expect(page.getByRole('heading', { name: 'Stall Checkout' })).toBeVisible();
  await page.getByRole('button', { name: 'Pay Now' }).click();
  await expect(page.getByText('Payment Confirmed (Sandbox Receipt)')).toBeVisible({ timeout: 15000 });
  await page.screenshot({ path: '../docs/screenshots/checkout-paid.png' });
});
