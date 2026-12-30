import { useEffect, useRef, useState } from 'react'
import { useAuthStore } from '../../stores/authStore'
import type { ExecutionEvent } from '../../types'

export type LiveConnectionState = 'connecting' | 'live' | 'reconnecting' | 'closed'

interface Options {
  workspaceId: string | undefined
  executionId: string | undefined
  onEvent: (event: ExecutionEvent) => void
}

/**
 * Authenticated execution monitor socket.
 * Reconnects with backoff and asks the server to replay every event after the
 * last sequence it has seen, so no update is lost during a disconnect.
 */
export function useExecutionSocket({ workspaceId, executionId, onEvent }: Options) {
  const token = useAuthStore((state) => state.accessToken)
  const [state, setState] = useState<LiveConnectionState>('connecting')
  const [lastSequence, setLastSequence] = useState(0)
  const onEventRef = useRef(onEvent)
  onEventRef.current = onEvent
  const lastSequenceRef = useRef(0)
  const reconnectAttempt = useRef(0)

  useEffect(() => {
    if (!workspaceId || !executionId || !token || typeof WebSocket === 'undefined') {
      setState('closed')
      return
    }
    let closedByClient = false
    let socket: WebSocket | null = null
    let timer: ReturnType<typeof setTimeout> | null = null
    lastSequenceRef.current = 0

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
        socket?.send(
          JSON.stringify({
            action: 'subscribe',
            executionId,
            afterSequence: lastSequenceRef.current,
          }),
        )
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
        if (data.type === 'connected') return
        if (data.type === 'subscribed') {
          reconnectAttempt.current = 0
          setState('live')
          return
        }
        if (data.type === 'execution_event' && data.event) {
          const event = data.event as ExecutionEvent
          if (typeof event.sequence === 'number' && event.sequence <= lastSequenceRef.current) {
            return
          }
          if (typeof event.sequence === 'number') {
            lastSequenceRef.current = event.sequence
            setLastSequence(event.sequence)
          }
          onEventRef.current(event)
        }
      }

      socket.onerror = () => {
        // onclose handles reconnection.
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
  }, [workspaceId, executionId, token])

  return { state, lastSequence }
}
