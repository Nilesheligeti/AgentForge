import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { authService, type LoginPayload, type RegisterPayload } from '../../services/authService'
import { useAuthStore } from '../../stores/authStore'

export function useMe() {
  const accessToken = useAuthStore((state) => state.accessToken)
  return useQuery({
    queryKey: queryKeys.me,
    queryFn: authService.me,
    enabled: Boolean(accessToken),
    staleTime: 5 * 60 * 1000,
  })
}

export function useLogin() {
  const setSession = useAuthStore((state) => state.setSession)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: LoginPayload) => authService.login(payload),
    onSuccess: (data) => {
      queryClient.clear()
      setSession(data)
    },
  })
}

export function useRegister() {
  const setSession = useAuthStore((state) => state.setSession)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: RegisterPayload) => authService.register(payload),
    onSuccess: (data) => {
      queryClient.clear()
      setSession(data)
    },
  })
}

export function useLogout() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async () => {
      const { refreshToken } = useAuthStore.getState()
      if (refreshToken) {
        try {
          await authService.logout(refreshToken)
        } catch {
          // The local session is cleared even if the server call fails.
        }
      }
    },
    onSettled: () => {
      queryClient.clear()
      useAuthStore.getState().clearSession()
    },
  })
}

export function useUpdateProfile() {
  const setUser = useAuthStore((state) => state.setUser)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (displayName: string) => authService.updateProfile(displayName),
    onSuccess: (user) => {
      setUser(user)
      queryClient.setQueryData(queryKeys.me, user)
    },
  })
}
