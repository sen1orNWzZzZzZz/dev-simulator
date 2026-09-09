import React from 'react';
import ReactDOM from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { BrowserRouter, Route, Routes, Navigate } from 'react-router-dom';
import { AuthProvider } from './hooks/useAuth';
import { RequireRole } from './components/RequireRole';
import { AppLayout } from './components/AppLayout';
import { LoginPage } from './pages/LoginPage';
import { RegisterPage } from './pages/RegisterPage';
import { CatalogPage } from './pages/CatalogPage';
import { LabPage } from './pages/LabPage';
import { TenantMembersPage } from './pages/TenantMembersPage';
import { OrgUnitsPage } from './pages/OrgUnitsPage';
import { ProgramsPage } from './pages/learning/ProgramsPage';
import { MyAssignmentsPage } from './pages/learning/MyAssignmentsPage';
import { MyTasksPage } from './pages/authoring/MyTasksPage';
import { ReviewQueuePage } from './pages/admin/ReviewQueuePage';
import { ReleaseReviewPage } from './pages/admin/ReleaseReviewPage';
import { TaskVersionsPage } from './pages/admin/TaskVersionsPage';
import { InstancesPage } from './pages/admin/InstancesPage';
import { InstanceDetailPage } from './pages/admin/InstanceDetailPage';
import { TenantsPage } from './pages/admin/TenantsPage';
import './theme.css';

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
});

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <QueryClientProvider client={queryClient}>
      <BrowserRouter future={{ v7_relativeSplatPath: true }}>
        <AuthProvider>
          <Routes>
            <Route path="/login" element={<LoginPage />} />
            <Route path="/register" element={<RegisterPage />} />
            <Route element={<RequireRole><AppLayout /></RequireRole>}>
              <Route path="/catalog" element={<CatalogPage />} />
              <Route path="/lab/:instanceId" element={<LabPage />} />
              <Route path="/tenant/members" element={<TenantMembersPage />} />
              <Route path="/tenant/org-units" element={<OrgUnitsPage />} />
              <Route path="/learning/programs" element={<ProgramsPage />} />
              <Route path="/learning/assignments" element={<MyAssignmentsPage />} />
              <Route path="/authoring/tasks" element={
                <RequireRole roles={['TASK_AUTHOR']}><MyTasksPage /></RequireRole>
              } />
              <Route path="/admin/review" element={
                <RequireRole roles={['TASK_REVIEWER', 'PLATFORM_ADMIN']}><ReviewQueuePage /></RequireRole>
              } />
              <Route path="/admin/review/:releaseId" element={
                <RequireRole roles={['TASK_REVIEWER', 'PLATFORM_ADMIN']}><ReleaseReviewPage /></RequireRole>
              } />
              <Route path="/admin/versions" element={
                <RequireRole roles={['TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN']}><TaskVersionsPage /></RequireRole>
              } />
              <Route path="/admin/instances" element={
                <RequireRole roles={['INSTRUCTOR', 'PLATFORM_ADMIN']}><InstancesPage /></RequireRole>
              } />
              <Route path="/admin/instances/:instanceId" element={
                <RequireRole roles={['INSTRUCTOR', 'PLATFORM_ADMIN']}><InstanceDetailPage /></RequireRole>
              } />
              <Route path="/admin/tenants" element={
                <RequireRole roles={['PLATFORM_ADMIN']}><TenantsPage /></RequireRole>
              } />
            </Route>
            <Route path="*" element={<Navigate to="/catalog" replace />} />
          </Routes>
        </AuthProvider>
      </BrowserRouter>
    </QueryClientProvider>
  </React.StrictMode>,
);
