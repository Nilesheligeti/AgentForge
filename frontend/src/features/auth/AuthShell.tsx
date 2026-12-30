import type { ReactNode } from 'react'
import { Activity } from 'lucide-react'

interface AuthShellProps {
  title: string
  subtitle: string
  children: ReactNode
  footer: ReactNode
}

export function AuthShell({ title, subtitle, children, footer }: AuthShellProps) {
  return (
    <main className="flex min-h-screen items-center justify-center bg-zinc-950 px-4 py-12">
      <div className="w-full max-w-md">
        <div className="mb-8 flex items-center justify-center gap-2.5">
          <span className="flex h-9 w-9 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
            <Activity className="h-5 w-5" aria-hidden="true" />
          </span>
          <span className="text-lg font-semibold tracking-tight text-zinc-50">AgentForge</span>
        </div>
        <div className="rounded-xl border border-zinc-800 bg-zinc-900/70 p-6 shadow-xl sm:p-8">
          <h1 className="text-xl font-semibold tracking-tight text-zinc-50">{title}</h1>
          <p className="mt-1 mb-6 text-sm text-zinc-400">{subtitle}</p>
          {children}
        </div>
        <p className="mt-6 text-center text-sm text-zinc-400">{footer}</p>
      </div>
    </main>
  )
}
