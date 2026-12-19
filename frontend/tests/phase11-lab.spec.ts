import { test, expect } from '@playwright/test';

test.describe('Phase 11 — Payment Reliability Lab', () => {
  test('executes Normal Payment scenario and displays timeline & financial summary', async ({ page }) => {
    const email = `lab-e2e-${Date.now()}@example.com`;
    await page.goto('/register');
    await page.getByLabel('Merchant / Stall Name').fill('Lab E2E Stall');
    await page.getByLabel('Email').fill(email);
    await page.getByLabel('Password (min 8 chars)').fill('StrongPass123!');
    await page.getByLabel('Confirm Password').fill('StrongPass123!');
    await page.getByRole('button', { name: 'Create account' }).click();
    await expect(page).toHaveURL(/\/dashboard/, { timeout: 15000 });

    await page.getByRole('link', { name: 'Reliability Lab' }).click();
    await expect(page).toHaveURL(/\/dashboard\/reliability-lab/);
    await expect(page.getByRole('heading', { name: 'Payment Reliability Lab' })).toBeVisible();
    await expect(page.getByText(/SANDBOX SIMULATION/i)).toBeVisible();

    await page.getByRole('button', { name: 'Run Scenario' }).first().click();
    await expect(page.getByText(/Verdict: PASSED/i)).toBeVisible({ timeout: 15000 });
    await expect(page.getByText(/Lifecycle Timeline/i)).toBeVisible();
    await expect(page.getByText(/Order Created/i)).toBeVisible();
  });
});
