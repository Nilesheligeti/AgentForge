import { useState, type FormEvent } from 'react'
import { CircleAlert } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input } from '../../components/ui/Field'
import { Card } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { useAuthStore } from '../../stores/authStore'
import { toast } from '../../stores/toastStore'
import { useUpdateProfile } from '../auth/hooks'

export function ProfileSection() {
  const user = useAuthStore((state) => state.user)
  const updateProfile = useUpdateProfile()
  const [displayName, setDisplayName] = useState(user?.displayName ?? '')
  const [nameError, setNameError] = useState<string | undefined>()
  const [formError, setFormError] = useState<string | null>(null)

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    const trimmed = displayName.trim()
    if (!trimmed) {
      setNameError('Display name is required.')
      return
    }
    if (trimmed.length > 120) {
      setNameError('Use 120 characters or fewer.')
      return
    }
    setNameError(undefined)
    updateProfile.mutate(trimmed, {
      onSuccess: () => toast.success('Profile updated', 'Your display name was saved.'),
      onError: (error) => setFormError(getApiError(error).message),
    })
  }

  return (
    <Card className="p-5">
      <h2 className="text-sm font-semibold text-zinc-100">Profile</h2>
      <p className="mt-1 mb-4 text-xs text-zinc-500">Your account details.</p>
      <form onSubmit={onSubmit} noValidate className="max-w-md space-y-4">
        {formError && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
          >
            <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{formError}</span>
          </div>
        )}
        <Field label="Email" htmlFor="profile-email">
          <Input id="profile-email" value={user?.email ?? ''} disabled readOnly />
        </Field>
        <Field label="Display name" htmlFor="profile-display-name" error={nameError} required>
          <Input
            id="profile-display-name"
            value={displayName}
            invalid={Boolean(nameError)}
            onChange={(event) => setDisplayName(event.target.value)}
          />
        </Field>
        <Button type="submit" loading={updateProfile.isPending}>
          Save profile
        </Button>
      </form>
    </Card>
  )
}
