import { test, expect } from '@playwright/test';

test.describe('Phase 9A — Expired Checkout Authorization Recovery UX', () => {
  test('renders recovery message, terminates loading, preserves order & attempt identity, and does not auto-resubmit', async ({ page }) => {
    const orderId = '00000000-0000-4000-8000-000000000901';
    const orderIdempotencyKey = '00000000-0000-4000-8000-000000000902';
    const attemptIdempotencyKey = '00000000-0000-4000-8000-000000000903';

    let postOrderCount = 0;
    let postAttemptCount = 0;

    await page.route('**/v1/orders', async (route) => {
      if (route.request().method() === 'POST') {
        postOrderCount++;
      }
      await route.continue();
    });

    await page.route(`**/v1/orders/${orderId}/attempts`, async (route) => {
      if (route.request().method() === 'POST') {
        postAttemptCount++;
        await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ error: 'Unauthorized' }) });
        return;
      }
      await route.continue();
    });

    await page.route(`**/v1/orders/${orderId}`, async (route) => {
      await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ error: 'Unauthorized' }) });
    });

    await page.addInitScript(({ oId, oKey, aKey }) => {
      localStorage.setItem('payonce_demo_checkout', JSON.stringify({
        orderId: oId,
        orderIdempotencyKey: oKey,
        checkoutToken: 'expired-token',
        attemptIdempotencyKey: aKey,
        submissionUncertain: true,
        amountPaise: 10000,
      }));
    }, { oId: orderId, oKey: orderIdempotencyKey, aKey: attemptIdempotencyKey });

    await page.goto('/demo');

    await expect(page.getByText('Loading checkout...')).toHaveCount(0);
    await expect(page.getByText(/Checkout authorization expired or is invalid/i).first()).toBeVisible();

    const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('payonce_demo_checkout') || '{}'));
    expect(stored.orderId).toBe(orderId);
    expect(stored.orderIdempotencyKey).toBe(orderIdempotencyKey);
    expect(stored.attemptIdempotencyKey).toBe(attemptIdempotencyKey);
    expect(postOrderCount).toBe(0);
    expect(postAttemptCount).toBe(0);
  });
});
