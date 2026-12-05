import { Navigate, Route, Routes } from 'react-router-dom';
import { isStaff, useAuth } from './auth/auth';
import { Shell } from './components/Shell';
import { Login } from './pages/Login';
import { Register } from './pages/Register';
import { Overview } from './pages/customer/Overview';
import { AccountPage } from './pages/customer/Account';
import { TransferPage } from './pages/customer/Transfer';
import { Payments } from './pages/customer/Payments';
import { Beneficiaries } from './pages/customer/Beneficiaries';
import { Invest } from './pages/customer/Invest';
import { Orders } from './pages/customer/Orders';
import { Ops } from './pages/admin/Ops';
import { Transactions } from './pages/admin/Transactions';
import { Customers } from './pages/admin/Customers';
import { Fraud } from './pages/admin/Fraud';
import { Refunds } from './pages/admin/Refunds';
import { Recon } from './pages/admin/Recon';
import { Audit } from './pages/admin/Audit';

export default function App() {
  const { me, ready } = useAuth();
  if (!ready) return null;
  if (!me) {
    return (
      <Routes>
        <Route path="/register" element={<Register />} />
        <Route path="*" element={<Login />} />
      </Routes>
    );
  }
  const staff = isStaff(me);
  return (
    <Routes>
      <Route path="/login" element={<Navigate to={staff ? '/ops' : '/'} replace />} />
      <Route element={<Shell />}>
        {staff ? (
          <>
            <Route path="/ops" element={<Ops />} />
            <Route path="/ops/transactions" element={<Transactions />} />
            <Route path="/ops/customers" element={<Customers />} />
            <Route path="/ops/fraud" element={<Fraud />} />
            <Route path="/ops/refunds" element={<Refunds />} />
            <Route path="/ops/recon" element={<Recon />} />
            <Route path="/ops/audit" element={<Audit />} />
            <Route path="*" element={<Navigate to="/ops" replace />} />
          </>
        ) : (
          <>
            <Route path="/" element={<Overview />} />
            <Route path="/accounts/:id" element={<AccountPage />} />
            <Route path="/transfer" element={<TransferPage />} />
            <Route path="/payments" element={<Payments />} />
            <Route path="/beneficiaries" element={<Beneficiaries />} />
            <Route path="/invest" element={<Invest />} />
            <Route path="/orders" element={<Orders />} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </>
        )}
      </Route>
    </Routes>
  );
}
