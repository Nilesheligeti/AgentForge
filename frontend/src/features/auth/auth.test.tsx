import { describe, expect, it } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'

describe('Authentication and protected routes', () => {
  it('redirects a signed-out user from a protected route to the login page', async () => {
    createFakeApi()
    renderApp(['/agents'])

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument()
  })

  it('registers a new account and shows workspace onboarding', async () => {
    const fake = createFakeApi()
    const user = userEvent.setup()
    renderApp(['/register'])

    await user.type(screen.getByLabelText(/display name/i), 'Ada Lovelace')
    await user.type(screen.getByLabelText(/^email/i), 'ada@example.com')
    await user.type(screen.getByLabelText(/^password/i), 'Password123!')
    await user.type(screen.getByLabelText(/confirm password/i), 'Password123!')
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(await screen.findByRole('heading', { name: 'Create your first workspace' })).toBeInTheDocument()
    expect(useAuthStore.getState().accessToken).toBeTruthy()
    expect(fake.requests.some((item) => item.method === 'POST' && item.path === '/v1/auth/register')).toBe(true)
  })

  it('validates the registration form before sending a request', async () => {
    const fake = createFakeApi()
    const user = userEvent.setup()
    renderApp(['/register'])

    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(await screen.findByText('Display name is required.')).toBeInTheDocument()
    expect(screen.getByText('Email is required.')).toBeInTheDocument()
    expect(fake.requests).toHaveLength(0)
  })

  it('logs in and opens the dashboard with real agent totals', async () => {
    const fake = createFakeApi()
    const owner = fake.createUser('ada@example.com', 'Password123!', 'Ada Lovelace')
    const workspace = fake.createWorkspace(owner.id, 'Acme Lab')
    fake.addAgent(workspace.id, { name: 'Research Agent' })
    const user = userEvent.setup()
    renderApp(['/login'])

    await user.type(screen.getByLabelText(/email/i), 'ada@example.com')
    await user.type(screen.getByLabelText(/password/i), 'Password123!')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))

    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument()
    expect(await screen.findByText('Recent agents')).toBeInTheDocument()
    expect(await screen.findByText('Research Agent')).toBeInTheDocument()
    expect(useAuthStore.getState().user?.email).toBe('ada@example.com')
  })

  it('shows the API error message for invalid credentials', async () => {
    const fake = createFakeApi()
    fake.createUser('ada@example.com', 'Password123!', 'Ada Lovelace')
    const user = userEvent.setup()
    renderApp(['/login'])

    await user.type(screen.getByLabelText(/email/i), 'ada@example.com')
    await user.type(screen.getByLabelText(/password/i), 'wrong-password')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password.')
    await waitFor(() => expect(useAuthStore.getState().accessToken).toBeNull())
  })

  it('creates the first workspace after registration and shows the dashboard', async () => {
    const fake = createFakeApi()
    const user = userEvent.setup()
    renderApp(['/register'])

    await user.type(screen.getByLabelText(/display name/i), 'Grace Hopper')
    await user.type(screen.getByLabelText(/^email/i), 'grace@example.com')
    await user.type(screen.getByLabelText(/^password/i), 'Password123!')
    await user.type(screen.getByLabelText(/confirm password/i), 'Password123!')
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    await screen.findByRole('heading', { name: 'Create your first workspace' })
    await user.type(screen.getByLabelText(/workspace name/i), 'Compiler Team')
    await user.click(screen.getByRole('button', { name: 'Create workspace' }))

    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument()
    expect(fake.requests.some((item) => item.method === 'POST' && item.path === '/v1/workspaces')).toBe(true)
  })
})
