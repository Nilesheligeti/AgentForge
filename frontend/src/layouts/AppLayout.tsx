import { useEffect, useState } from 'react'
import { NavLink, Outlet, useNavigate } from 'react-router-dom'
import {
  Activity,
  BarChart3,
  Bot,
  ClipboardCheck,
  LayoutDashboard,
  LogOut,
  Menu,
  Play,
  Settings,
  Workflow,
  X,
} from 'lucide-react'
import { ErrorState, LoadingState } from '../components/ui/Feedback'
import { getApiError } from '../lib/api'
import { useActiveWorkspace } from '../features/workspaces/hooks'
import { useLogout, useMe } from '../features/auth/hooks'
import { Onboarding } from '../features/workspaces/Onboarding'
import { useAuthStore } from '../stores/authStore'
import { Spinner } from '../components/ui/Feedback'

const navItems = [
  { to: '/', label: 'Dashboard', icon: LayoutDashboard, end: true },
  { to: '/agents', label: 'Agent Studio', icon: Bot, end: false },
  { to: '/workflows', label: 'Workflow Library', icon: Workflow, end: false },
  { to: '/executions', label: 'Execution Center', icon: Play, end: false },
  { to: '/approvals', label: 'Approval Center', icon: ClipboardCheck, end: false },
  { to: '/analytics', label: 'Analytics', icon: BarChart3, end: false },
  { to: '/settings', label: 'Settings', icon: Settings, end: false },
]

export function AppLayout() {
  const navigate = useNavigate()
  const user = useAuthStore((state) => state.user)
  const setUser = useAuthStore((state) => state.setUser)
  const me = useMe()
  const logout = useLogout()
  const [mobileOpen, setMobileOpen] = useState(false)
  const { workspaces, workspace, isLoading, error, refetch, setActiveWorkspaceId } = useActiveWorkspace()

  useEffect(() => {
    if (me.data) setUser(me.data)
  }, [me.data, setUser])

  function signOut() {
    logout.mutate(undefined, {
      onSettled: () => navigate('/login', { replace: true }),
    })
  }

  if (isLoading) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-zinc-950">
        <LoadingState label="Loading workspaces..." />
      </div>
    )
  }

  if (error) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-zinc-950 p-4">
        <div className="w-full max-w-lg">
          <ErrorState message={getApiError(error).message} onRetry={() => void refetch()} />
        </div>
      </div>
    )
  }

  if (workspaces.length === 0) {
    return <Onboarding user={user} onSignOut={signOut} signingOut={logout.isPending} />
  }

  const sidebar = (
    <div className="flex h-full flex-col">
      <div className="flex items-center gap-2.5 px-5 py-5">
        <span className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
          <Activity className="h-4.5 w-4.5" aria-hidden="true" />
        </span>
        <span className="text-base font-semibold tracking-tight text-zinc-50">AgentForge</span>
      </div>

      <div className="px-4 pb-4">
        <label htmlFor="workspace-switcher" className="mb-1.5 block text-xs font-medium text-zinc-500">
          Workspace
        </label>
        <select
          id="workspace-switcher"
          value={workspace?.id ?? ''}
          onChange={(event) => setActiveWorkspaceId(event.target.value)}
          className="h-9 w-full rounded-lg border border-zinc-700 bg-zinc-900 px-2.5 text-sm text-zinc-100 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/30"
        >
          {workspaces.map((item) => (
            <option key={item.id} value={item.id}>
              {item.name}
            </option>
          ))}
        </select>
      </div>

      <nav aria-label="Main navigation" className="flex-1 space-y-1 px-3 py-2">
        {navItems.map((item) => {
          const Icon = item.icon
          return (
            <NavLink
              key={item.to}
              to={item.to}
              end={item.end}
              onClick={() => setMobileOpen(false)}
              className={({ isActive }) =>
                `flex items-center gap-3 rounded-lg px-3 py-2 text-sm font-medium transition-colors ${
                  isActive
                    ? 'bg-indigo-500/15 text-indigo-300'
                    : 'text-zinc-400 hover:bg-zinc-900 hover:text-zinc-100'
                }`
              }
            >
              <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
              {item.label}
            </NavLink>
          )
        })}
      </nav>

      <div className="border-t border-zinc-800 p-4">
        <div className="mb-3 min-w-0">
          <p className="truncate text-sm font-medium text-zinc-100">{user?.displayName ?? 'Account'}</p>
          <p className="truncate text-xs text-zinc-500">{user?.email}</p>
        </div>
        <button
          type="button"
          onClick={signOut}
          disabled={logout.isPending}
          className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-sm text-zinc-400 hover:bg-zinc-900 hover:text-zinc-100 disabled:opacity-50"
        >
          {logout.isPending ? <Spinner className="h-4 w-4" /> : <LogOut className="h-4 w-4" aria-hidden="true" />}
          Sign out
        </button>
      </div>
    </div>
  )

  return (
    <div className="min-h-screen bg-zinc-950 text-zinc-100">
      <aside className="fixed inset-y-0 left-0 z-30 hidden w-64 border-r border-zinc-800 bg-zinc-950 lg:block">
        {sidebar}
      </aside>

      {mobileOpen && (
        <div className="fixed inset-0 z-40 lg:hidden">
          <div className="absolute inset-0 bg-black/70" onClick={() => setMobileOpen(false)} aria-hidden="true" />
          <aside className="relative z-10 flex h-full w-64 flex-col border-r border-zinc-800 bg-zinc-950">
            <button
              type="button"
              onClick={() => setMobileOpen(false)}
              aria-label="Close navigation"
              className="absolute right-3 top-4 rounded-md p-1 text-zinc-400 hover:bg-zinc-800 hover:text-zinc-100"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
            {sidebar}
          </aside>
        </div>
      )}

      <div className="lg:pl-64">
        <header className="sticky top-0 z-20 flex h-14 items-center gap-3 border-b border-zinc-800 bg-zinc-950/90 px-4 backdrop-blur lg:hidden">
          <button
            type="button"
            onClick={() => setMobileOpen(true)}
            aria-label="Open navigation"
            className="rounded-md p-1.5 text-zinc-300 hover:bg-zinc-900"
          >
            <Menu className="h-5 w-5" aria-hidden="true" />
          </button>
          <span className="text-sm font-semibold text-zinc-50">AgentForge</span>
          <span className="ml-auto truncate text-xs text-zinc-400">{workspace?.name}</span>
        </header>

        <main className="mx-auto w-full max-w-6xl px-4 py-6 sm:px-6 lg:px-8 lg:py-8">
          <Outlet />
        </main>
      </div>
    </div>
  )
}
