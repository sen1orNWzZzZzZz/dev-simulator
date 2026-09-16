import { lazy, Suspense, type ReactNode } from 'react';
import { Navigate, Route, Routes } from 'react-router-dom';
import { RequireRole } from '../components/RequireRole';
import { WorkspaceRoute } from '../components/WorkspaceRoute';
import { AppShell } from '../components/AppShell';
import { LoginPage } from '../pages/LoginPage';
import { RegisterPage } from '../pages/RegisterPage';

/** FE-001 路由级代码分割：首屏只载登录/目录，重页面（Lab 终端、管理端）按路由拆分。 */
const CatalogPage = lazy(() => import('../pages/CatalogPage').then((m) => ({ default: m.CatalogPage })));
const LabPage = lazy(() => import('../pages/LabPage').then((m) => ({ default: m.LabPage })));
const TenantMembersPage = lazy(() => import('../pages/TenantMembersPage').then((m) => ({ default: m.TenantMembersPage })));
const OrgUnitsPage = lazy(() => import('../pages/OrgUnitsPage').then((m) => ({ default: m.OrgUnitsPage })));
const ProgramsPage = lazy(() => import('../pages/learning/ProgramsPage').then((m) => ({ default: m.ProgramsPage })));
const MyAssignmentsPage = lazy(() => import('../pages/learning/MyAssignmentsPage').then((m) => ({ default: m.MyAssignmentsPage })));
const MyTasksPage = lazy(() => import('../pages/authoring/MyTasksPage').then((m) => ({ default: m.MyTasksPage })));
const ReviewQueuePage = lazy(() => import('../pages/admin/ReviewQueuePage').then((m) => ({ default: m.ReviewQueuePage })));
const ReleaseReviewPage = lazy(() => import('../pages/admin/ReleaseReviewPage').then((m) => ({ default: m.ReleaseReviewPage })));
const TaskVersionsPage = lazy(() => import('../pages/admin/TaskVersionsPage').then((m) => ({ default: m.TaskVersionsPage })));
const InstancesPage = lazy(() => import('../pages/admin/InstancesPage').then((m) => ({ default: m.InstancesPage })));
const InstanceDetailPage = lazy(() => import('../pages/admin/InstanceDetailPage').then((m) => ({ default: m.InstanceDetailPage })));
const TenantsPage = lazy(() => import('../pages/admin/TenantsPage').then((m) => ({ default: m.TenantsPage })));

const lazyFallback = <div className="muted" role="status" style={{ padding: 32 }}>页面加载中…</div>;

function lazy_(node: ReactNode) {
  return <Suspense fallback={lazyFallback}>{node}</Suspense>;
}

/** 全站路由表（FE-001）：WorkspaceRoute 在壳内统一兜底工作空间类型不合法的路由。 */
export function AppRoutes() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route path="/register" element={<RegisterPage />} />
      <Route element={<RequireRole><AppShell /></RequireRole>}>
        <Route path="/catalog" element={lazy_(<CatalogPage />)} />
        <Route path="/lab/:instanceId" element={lazy_(<LabPage />)} />
        <Route path="/tenant/members" element={lazy_(
          <WorkspaceRoute><TenantMembersPage /></WorkspaceRoute>)} />
        <Route path="/tenant/org-units" element={lazy_(
          <WorkspaceRoute><OrgUnitsPage /></WorkspaceRoute>)} />
        <Route path="/learning/programs" element={lazy_(
          <WorkspaceRoute><ProgramsPage /></WorkspaceRoute>)} />
        <Route path="/learning/assignments" element={lazy_(
          <WorkspaceRoute><MyAssignmentsPage /></WorkspaceRoute>)} />
        <Route path="/authoring/tasks" element={
          <RequireRole roles={['TASK_AUTHOR']}>{lazy_(<MyTasksPage />)}</RequireRole>
        } />
        <Route path="/admin/review" element={
          <RequireRole roles={['TASK_REVIEWER', 'PLATFORM_ADMIN']}>{lazy_(<ReviewQueuePage />)}</RequireRole>
        } />
        <Route path="/admin/review/:releaseId" element={
          <RequireRole roles={['TASK_REVIEWER', 'PLATFORM_ADMIN']}>{lazy_(<ReleaseReviewPage />)}</RequireRole>
        } />
        <Route path="/admin/versions" element={
          <RequireRole roles={['TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN']}>{lazy_(<TaskVersionsPage />)}</RequireRole>
        } />
        <Route path="/admin/instances" element={
          <RequireRole roles={['INSTRUCTOR', 'PLATFORM_ADMIN']}>{lazy_(<InstancesPage />)}</RequireRole>
        } />
        <Route path="/admin/instances/:instanceId" element={
          <RequireRole roles={['INSTRUCTOR', 'PLATFORM_ADMIN']}>{lazy_(<InstanceDetailPage />)}</RequireRole>
        } />
        <Route path="/admin/tenants" element={
          <RequireRole roles={['PLATFORM_ADMIN']}>{lazy_(<TenantsPage />)}</RequireRole>
        } />
      </Route>
      <Route path="*" element={<Navigate to="/catalog" replace />} />
    </Routes>
  );
}
