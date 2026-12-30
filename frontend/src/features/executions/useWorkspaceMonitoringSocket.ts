import { useEffect, useRef, useState } from 'react'
import { useAuthStore } from '../../stores/authStore'
import type { LiveConnectionState } from './useExecutionSocket'

interface Options {
  workspaceId: string | undefined
  onUpdate: () => void
  onReconnect?: () => void
}

/**
 * Workspace-wide authenticated monitoring socket.
 * Subscribes to live workflow execution events, direct agent execution updates,
 * and multi-agent delegation updates. Reconnects with backoff and triggers a
 * state refresh whenever a connection is established or restored.
 */
export function useWorkspaceMonitoringSocket({
  workspaceId,
  onUpdate,
  onReconnect,
}: Options) {
  const token = useAuthStore((state) => state.accessToken)
  const [state, setState] = useState<LiveConnectionState>('closed')
  const onUpdateRef = useRef(onUpdate)
  const onReconnectRef = useRef(onReconnect)
  onUpdateRef.current = onUpdate
  onReconnectRef.current = onReconnect
  const reconnectAttempt = useRef(0)

  useEffect(() => {
    if (!workspaceId || !token || typeof WebSocket === 'undefined') {
      setState('closed')
      return
    }
    let closedByClient = false
    let socket: WebSocket | null = null
    let timer: ReturnType<typeof setTimeout> | null = null

    function connect() {
      if (closedByClient) return
      const protocol = window.location.protocol === 'https:' ? 'wss' : 'ws'
      const url = `${protocol}://${window.location.host}/ws/executions?token=${encodeURIComponent(
        token as string,
      )}&workspaceId=${encodeURIComponent(workspaceId as string)}`
      setState(reconnectAttempt.current === 0 ? 'connecting' : 'reconnecting')
      try {
        socket = new WebSocket(url)
      } catch {
        scheduleReconnect()
        return
      }

      socket.onopen = () => {
        socket?.send(JSON.stringify({ action: 'subscribe' }))
      }

      socket.onmessage = (message) => {
        let payload: unknown
        try {
          payload = JSON.parse(String(message.data))
        } catch {
          return
        }
        if (!payload || typeof payload !== 'object') return
        const data = payload as Record<string, unknown>
        if (data.type === 'subscribed') {
          const wasReconnect = reconnectAttempt.current > 0
          reconnectAttempt.current = 0
          setState('live')
          if (wasReconnect) {
            onReconnectRef.current?.()
          }
          return
        }
        if (data.type === 'execution_event' || data.type === 'monitoring_update') {
          onUpdateRef.current()
        }
      }

      socket.onerror = () => {
        // onclose schedules reconnection.
      }

      socket.onclose = () => {
        if (!closedByClient) {
          scheduleReconnect()
        }
      }
    }

    function scheduleReconnect() {
      if (closedByClient) return
      setState('reconnecting')
      reconnectAttempt.current += 1
      const delay = Math.min(1000 * reconnectAttempt.current, 5000)
      timer = setTimeout(connect, delay)
    }

    connect()

    return () => {
      closedByClient = true
      if (timer) clearTimeout(timer)
      if (socket) {
        socket.onopen = null
        socket.onmessage = null
        socket.onerror = null
        socket.onclose = null
        try {
          socket.close()
        } catch {
          // Already closed.
        }
      }
    }
  }, [workspaceId, token])

  return { state }
}
