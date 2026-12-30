import { useEffect } from 'react'
import { Navigate, Route, Routes, useNavigate } from 'react-router-dom'
import { Toaster } from '../components/Toaster'
import { AppLayout } from '../layouts/AppLayout'
import LoginPage from '../features/auth/LoginPage'
import RegisterPage from '../features/auth/RegisterPage'
import DashboardPage from '../features/dashboard/DashboardPage'
import AgentStudioPage from '../features/agents/AgentStudioPage'
import CreateAgentPage from '../features/agents/CreateAgentPage'
import IntelligentAgentCreatorPage from '../features/agents/IntelligentAgentCreatorPage'
import EditAgentPage from '../features/agents/EditAgentPage'
import AgentDetailsPage from '../features/agents/AgentDetailsPage'
import WorkflowLibraryPage from '../features/workflows/WorkflowLibraryPage'
import IntelligentWorkflowCreatorPage from '../features/workflows/IntelligentWorkflowCreatorPage'
import WorkflowBuilderPage from '../features/workflows/WorkflowBuilderPage'
import ExecutionCenterPage from '../features/executions/ExecutionCenterPage'
import ExecutionDetailsPage from '../features/executions/ExecutionDetailsPage'
import AnalyticsPage from '../features/analytics/AnalyticsPage'
import ApprovalCenterPage from '../features/approvals/ApprovalCenterPage'
import SettingsPage from '../features/settings/SettingsPage'
import { setUnauthorizedHandler } from '../lib/api'
import { ProtectedRoute, PublicOnlyRoute } from './ProtectedRoute'

function NotFoundPage() {
  return (
    <div className="flex flex-col items-center justify-center gap-3 py-24 text-center">
      <p className="text-5xl font-semibold text-zinc-700">404</p>
      <h1 className="text-lg font-semibold text-zinc-100">Page not found</h1>
      <p className="text-sm text-zinc-400">The page you requested does not exist.</p>
      <a href="/" className="text-sm font-medium text-indigo-400 hover:text-indigo-300">
        Back to dashboard
      </a>
    </div>
  )
}

export default function App() {
  const navigate = useNavigate()

  useEffect(() => {
    setUnauthorizedHandler(() => {
      navigate('/login', { replace: true })
    })
    return () => setUnauthorizedHandler(null)
  }, [navigate])

  return (
    <>
      <Routes>
        <Route
          path="/login"
          element={
            <PublicOnlyRoute>
              <LoginPage />
            </PublicOnlyRoute>
          }
        />
        <Route
          path="/register"
          element={
            <PublicOnlyRoute>
              <RegisterPage />
            </PublicOnlyRoute>
          }
        />
        <Route
          element={
            <ProtectedRoute>
              <AppLayout />
            </ProtectedRoute>
          }
        >
          <Route index element={<DashboardPage />} />
          <Route path="agents" element={<AgentStudioPage />} />
          <Route path="agents/new" element={<CreateAgentPage />} />
          <Route path="agents/create-ai" element={<IntelligentAgentCreatorPage />} />
          <Route path="agents/:agentId" element={<AgentDetailsPage />} />
          <Route path="agents/:agentId/edit" element={<EditAgentPage />} />
          <Route path="workflows" element={<WorkflowLibraryPage />} />
          <Route path="workflows/create-ai" element={<IntelligentWorkflowCreatorPage />} />
          <Route path="workflows/:workflowId" element={<WorkflowBuilderPage />} />
          <Route path="executions" element={<ExecutionCenterPage />} />
          <Route path="executions/:executionId" element={<ExecutionDetailsPage />} />
          <Route path="analytics" element={<AnalyticsPage />} />
          <Route path="approvals" element={<ApprovalCenterPage />} />
          <Route path="settings" element={<SettingsPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Route>
        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
      <Toaster />
    </>
  )
}
