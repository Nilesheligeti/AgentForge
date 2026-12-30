import { PageHeader } from '../../components/PageHeader'
import { useActiveWorkspace } from '../workspaces/hooks'
import { ProfileSection } from './ProfileSection'
import { WorkspaceSection } from './WorkspaceSection'
import { ModelConnectionsSection } from './ModelConnectionsSection'
import { ToolsSection } from './ToolsSection'

export default function SettingsPage() {
  const { workspace } = useActiveWorkspace()
  if (!workspace) return null

  return (
    <div className="space-y-6">
      <PageHeader title="Settings" description="Manage your profile, workspace, members and integrations." />
      <ProfileSection />
      <WorkspaceSection workspace={workspace} />
      <ModelConnectionsSection workspace={workspace} />
      <ToolsSection workspace={workspace} />
    </div>
  )
}
