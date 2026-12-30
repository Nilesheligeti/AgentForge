import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterEach, beforeEach } from 'vitest'
import { useAuthStore } from '../stores/authStore'
import { useWorkspaceStore } from '../stores/workspaceStore'
import { useToastStore } from '../stores/toastStore'

// Parallel test files can make the first render slower on loaded machines.
// Keep the real assertions, but allow async queries more time than the 1s default.
configure({ asyncUtilTimeout: 5000 })

// Minimal browser APIs that @xyflow/react uses and happy-dom does not provide.
if (typeof globalThis.ResizeObserver === 'undefined') {
  class ResizeObserverMock {
    observe() {}
    unobserve() {}
    disconnect() {}
  }
  ;(globalThis as unknown as { ResizeObserver: typeof ResizeObserverMock }).ResizeObserver =
    ResizeObserverMock
}

if (typeof globalThis.DOMMatrixReadOnly === 'undefined') {
  class DOMMatrixReadOnlyMock {
    m22 = 1
    constructor(_transform?: string) {}
  }
  ;(globalThis as unknown as { DOMMatrixReadOnly: typeof DOMMatrixReadOnlyMock }).DOMMatrixReadOnly =
    DOMMatrixReadOnlyMock
}

if (typeof window !== 'undefined' && typeof window.matchMedia !== 'function') {
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => undefined,
    removeListener: () => undefined,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    dispatchEvent: () => false,
  })) as typeof window.matchMedia
}

beforeEach(() => {
  window.localStorage.clear()
  useAuthStore.setState({ user: null, accessToken: null, refreshToken: null })
  useWorkspaceStore.setState({ activeWorkspaceId: null })
  useToastStore.setState({ toasts: [] })
})

afterEach(() => {
  cleanup()
})
