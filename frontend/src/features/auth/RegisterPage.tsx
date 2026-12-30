import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { CircleAlert } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { toast } from '../../stores/toastStore'
import { AuthShell } from './AuthShell'
import { useRegister } from './hooks'

interface RegisterErrors {
  displayName?: string
  email?: string
  password?: string
  confirmPassword?: string
}

export default function RegisterPage() {
  const navigate = useNavigate()
  const register = useRegister()
  const [displayName, setDisplayName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [errors, setErrors] = useState<RegisterErrors>({})
  const [formError, setFormError] = useState<string | null>(null)

  function validate(): boolean {
    const next: RegisterErrors = {}
    if (!displayName.trim()) next.displayName = 'Display name is required.'
    else if (displayName.trim().length > 120) next.displayName = 'Use 120 characters or fewer.'
    if (!email.trim()) next.email = 'Email is required.'
    else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())) next.email = 'Enter a valid email address.'
    if (!password) next.password = 'Password is required.'
    else if (password.length < 8) next.password = 'Use at least 8 characters.'
    else if (password.length > 72) next.password = 'Use 72 characters or fewer.'
    if (confirmPassword !== password) next.confirmPassword = 'Passwords do not match.'
    setErrors(next)
    return Object.keys(next).length === 0
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    if (!validate()) return
    register.mutate(
      { displayName: displayName.trim(), email: email.trim(), password },
      {
        onSuccess: () => {
          toast.success('Account created', 'Create a workspace to get started.')
          navigate('/', { replace: true })
        },
        onError: (error) => {
          const apiError = getApiError(error)
          if (apiError.details) {
            setErrors({
              displayName: apiError.details.displayName,
              email: apiError.details.email,
              password: apiError.details.password,
            })
          }
          setFormError(apiError.message)
        },
      },
    )
  }

  return (
    <AuthShell
      title="Create your account"
      subtitle="Start building and running AI agents."
      footer={
        <>
          Already have an account?{' '}
          <Link to="/login" className="font-medium text-indigo-400 hover:text-indigo-300">
            Sign in
          </Link>
        </>
      }
    >
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
          >
            <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{formError}</span>
          </div>
        )}
        <Field label="Display name" htmlFor="register-name" error={errors.displayName} required>
          <Input
            id="register-name"
            autoComplete="name"
            value={displayName}
            invalid={Boolean(errors.displayName)}
            onChange={(event) => setDisplayName(event.target.value)}
            placeholder="Ada Lovelace"
          />
        </Field>
        <Field label="Email" htmlFor="register-email" error={errors.email} required>
          <Input
            id="register-email"
            type="email"
            autoComplete="email"
            value={email}
            invalid={Boolean(errors.email)}
            onChange={(event) => setEmail(event.target.value)}
            placeholder="you@example.com"
          />
        </Field>
        <Field
          label="Password"
          htmlFor="register-password"
          error={errors.password}
          hint="8 to 72 characters."
          required
        >
          <Input
            id="register-password"
            type="password"
            autoComplete="new-password"
            value={password}
            invalid={Boolean(errors.password)}
            onChange={(event) => setPassword(event.target.value)}
          />
        </Field>
        <Field label="Confirm password" htmlFor="register-confirm" error={errors.confirmPassword} required>
          <Input
            id="register-confirm"
            type="password"
            autoComplete="new-password"
            value={confirmPassword}
            invalid={Boolean(errors.confirmPassword)}
            onChange={(event) => setConfirmPassword(event.target.value)}
          />
        </Field>
        <Button type="submit" className="w-full" loading={register.isPending}>
          Create account
        </Button>
      </form>
    </AuthShell>
  )
}
