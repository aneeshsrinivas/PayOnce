# PayOnce — Phase 10 Acceptance Report

**Branch:** `feature/phase10-12-risk-integration-release`  
**Baseline:** `3dd8105`

## 1. Root Cause & Dependency Fix
- **Defect:** `risk_model.joblib` was initially serialized with host `scikit-learn 1.9.0`, while the Docker container ran `scikit-learn 1.6.1`, causing `InconsistentVersionWarning`, `AttributeError: 'LogisticRegression' object has no attribute 'multi_class'`, and HTTP `500` on `POST /v1/risk/score`.
- **Fix:** Regenerated `risk-model-v2` inside the pinned `scikit-learn==1.6.1` container (`numpy==2.2.1`, `joblib==1.4.2`, `python 3.12`), added SHA-256 checksum & `sklearn.__version__` verification in `risk-engine/app/model_loader.py`, and updated `/health` in `risk-engine/app/main.py` to run a live `predict_proba` probe (returning HTTP `503` if degraded).

## 2. Live Inference & Failure-Isolation Experiments
- `GET /health` → `{"status":"UP","modelLoaded":true,"modelVersion":"risk-model-v2","featureSchemaVersion":"risk-features-v1"}`
- `POST /v1/risk/score` (50,000 paise, 2 attempts/5m, 0 failures) → HTTP `200`, `assessmentStatus=COMPLETED`, `riskBand=LOW`, `modelVersion=risk-model-v2`
- **Experiment A (Normal + Risk Enabled):** `orderStatus=PAID`, `assessmentStatus=COMPLETED`, `band=LOW`, `model=risk-model-v2`
- **Experiment B (Risk Service Stopped):** `orderStatus=PAID`, `unavailableCount=2`
- **Experiment C (DROP Recovery During Risk Outage):** `dropOrderStatus=PAID`
- **Experiment D (Risk Service Restored):** `total=3`, `completed=1`, `unavailable=2`

## 3. Automated Regressions
- **Python Risk Engine (`tests/test_risk_engine.py`):** **3/3 passed (`OK`)**
- **Java Risk Integration (`Phase10RiskIntegrationTest`):** **3/3 passed (`BUILD SUCCESS`)**
- **Frontend Build (`npm run build`):** **passed**
- **Playwright (`npx playwright test --workers=1`):** **10/10 passed (`1.2m`)**
- **Docker Compose (`docker compose --profile observability config -q`):** **passed (exit 0)**
