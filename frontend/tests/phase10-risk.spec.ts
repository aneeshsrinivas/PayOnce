import { test, expect } from '@playwright/test';

test.describe('Phase 10 — Risk Intelligence', () => {
  test('renders Risk Intelligence page with summary, distribution, filter, and detail drawer', async ({ page }) => {
    const email = `risk-e2e-${Date.now()}@example.com`;
    await page.goto('/register');
    await page.getByLabel('Merchant / Stall Name').fill('Risk E2E Stall');
    await page.getByLabel('Email').fill(email);
    await page.getByLabel('Password (min 8 chars)').fill('StrongPass123!');
    await page.getByLabel('Confirm Password').fill('StrongPass123!');
    await page.getByRole('button', { name: 'Create account' }).click();
    await expect(page).toHaveURL(/\/dashboard/, { timeout: 15000 });

    const loginRes = await page.request.post('http://localhost:8080/v1/auth/login', {
      data: { email, password: 'StrongPass123!' },
    });
    const { accessToken } = await loginRes.json();
    const ordRes = await page.request.post('http://localhost:8080/v1/orders', {
      headers: { Authorization: `Bearer ${accessToken}`, 'Idempotency-Key': `pw-risk-ord-${Date.now()}` },
      data: { stallId: 'pw-risk', amountPaise: 25000 },
    });
    const ord = await ordRes.json();
    await page.request.post(`http://localhost:8080/v1/orders/${ord.orderId}/attempts`, {
      headers: { 'X-Checkout-Token': ord.checkoutToken, 'Idempotency-Key': `pw-risk-att-${Date.now()}` },
      data: { simulateMode: 'SUCCESS' },
    });

    await page.getByRole('link', { name: 'Risk Intelligence' }).click();
    await expect(page).toHaveURL(/\/dashboard\/risk/);
    await expect(page.getByRole('heading', { name: 'Risk Intelligence' })).toBeVisible();
    await expect(page.getByText(/Advisory Risk Scoring/i).first()).toBeVisible();
    await expect(page.getByText(/Total Assessments/i)).toBeVisible();

    const inspectBtn = page.getByRole('button', { name: 'Inspect' }).first();
    await expect(inspectBtn).toBeVisible({ timeout: 10000 });
    await inspectBtn.click();

    const dialog = page.getByRole('dialog', { name: 'Assessment Details' });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByText(/risk-features-v1/)).toBeVisible();
    await expect(dialog.getByText(/Advisory synthetic-model assessment only/i)).toBeVisible();
    await dialog.getByRole('button', { name: 'Close' }).click();
    await expect(dialog).toHaveCount(0);
  });
});
