import { Suspense, lazy } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { AuthProvider } from './features/auth/AuthContext';
import { ToastProvider } from './components/feedback/ToastProvider';
import { LandingPage } from './pages/LandingPage';
import {
  ContactPage,
  DevelopersPage,
  DocsPage,
  FeaturesPage,
  HowItWorksPage,
  NotFoundPage,
  PrivacyPage,
  SecurityPage,
  TermsPage,
} from './pages/PublicPages';
import { LoginPage, RegisterPage } from './pages/AuthPages';
import { CheckoutPage } from './pages/CheckoutPage';

const DashboardOverviewPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.DashboardOverviewPage })));
const RiskIntelligencePage = lazy(() => import('./pages/RiskIntelligencePage').then((m) => ({ default: m.RiskIntelligencePage })));
const ReliabilityLabPage = lazy(() => import('./pages/ReliabilityLabPage').then((m) => ({ default: m.ReliabilityLabPage })));
const OrdersPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.OrdersPage })));
const TransactionsPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.TransactionsPage })));
const RefundsPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.RefundsPage })));
const ReconciliationPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.ReconciliationPage })));
const DeveloperSettingsPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.DeveloperSettingsPage })));
const SettingsPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.SettingsPage })));
const AdminPage = lazy(() => import('./pages/DashboardPages').then((m) => ({ default: m.AdminPage })));

export function App() {
  return (
    <ToastProvider>
      <AuthProvider>
        <BrowserRouter>
          <Suspense fallback={<div style={{ padding: 32 }}>Loading...</div>}>
            <Routes>
              <Route path="/" element={<LandingPage />} />
              <Route path="/features" element={<FeaturesPage />} />
              <Route path="/how-it-works" element={<HowItWorksPage />} />
              <Route path="/developers" element={<DevelopersPage />} />
              <Route path="/docs" element={<DocsPage />} />
              <Route path="/security" element={<SecurityPage />} />
              <Route path="/contact" element={<ContactPage />} />
              <Route path="/privacy" element={<PrivacyPage />} />
              <Route path="/terms" element={<TermsPage />} />
              <Route path="/login" element={<LoginPage />} />
              <Route path="/register" element={<RegisterPage />} />
              <Route path="/demo" element={<CheckoutPage />} />
              <Route path="/checkout/:orderId" element={<CheckoutPage />} />
              <Route path="/dashboard" element={<DashboardOverviewPage />} />
              <Route path="/dashboard/orders" element={<OrdersPage />} />
              <Route path="/dashboard/orders/:orderId" element={<OrdersPage />} />
              <Route path="/dashboard/transactions" element={<TransactionsPage />} />
              <Route path="/dashboard/refunds" element={<RefundsPage />} />
              <Route path="/dashboard/reconciliation" element={<ReconciliationPage />} />
              <Route path="/dashboard/risk" element={<RiskIntelligencePage />} />
              <Route path="/dashboard/reliability-lab" element={<ReliabilityLabPage />} />
              <Route path="/dashboard/developers" element={<DeveloperSettingsPage />} />
              <Route path="/dashboard/settings" element={<SettingsPage />} />
              <Route path="/admin" element={<AdminPage />} />
              <Route path="*" element={<NotFoundPage />} />
            </Routes>
          </Suspense>
        </BrowserRouter>
      </AuthProvider>
    </ToastProvider>
  );
}
export default App;
