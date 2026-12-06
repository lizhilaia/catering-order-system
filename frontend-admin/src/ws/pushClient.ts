import { tokenStorage } from '@/api/http'
import { HEARTBEAT_INTERVAL_MS, HEARTBEAT_TIMEOUT_MS, RECONNECT_DELAYS_MS } from '@/constants/kds'

/**
 * I-08 推送通道的浏览器客户端（I-09 首次使用）。
 *
 * <h3>与后端冻结契约的对应关系</h3>
 * <ul>
 *   <li>端点 {@code /ws/push}：握手不带令牌，连接后<b>立刻</b>发 AUTH（token + storeId），5 秒内没收到
 *       {@code accepted=true} 就主动关掉重连；</li>
 *   <li>心跳 30 秒一次，服务端收到立即回包；连续两次（60 秒）没有回包就判断线；</li>
 *   <li>断线按 1/2/4/8/16/30 秒退避重连，封顶 30 秒（任务书 6.4）。</li>
 * </ul>
 *
 * <h3>两个容易踩的点</h3>
 * <ol>
 *   <li><b>重连前必须先关旧连接</b>：I-08 不做多端互踢，旧连接不关就会在服务端堆僵尸会话，
 *       直到 60 秒心跳判死才清掉。</li>
 *   <li><b>令牌不进 URL、不打日志</b>：AUTH 是唯一的令牌通道，本类任何地方都不 console 输出它。</li>
 * </ol>
 */

export type ConnectionState = 'connected' | 'connecting' | 'disconnected'

export type PushMessageType =
  | 'AUTH'
  | 'NEW_ORDER'
  | 'ORDER_STATUS'
  | 'ORDER_CANCEL'
  | 'TABLE_STATUS'
  | 'ORDER_CANCEL'
  | 'HEARTBEAT'

/** 服务端消息体（四字段必带 + 按类型的附加字段）。未用到的字段留成可选。 */
export interface PushMessage {
  type: PushMessageType
  storeId: number
  bizId: string
  timestamp: number
  orderNo?: string
  tableNo?: string
  items?: { dishName: string; skuName: string; quantity: number; amount: number }[]
  createdAt?: string
  oldStatus?: number
  oldStatusLabel?: string
  newStatus?: number
  newStatusLabel?: string
  // ---- TABLE_STATUS（I-11 消费；只补类型字段，不改变任何连接参数与行为） ----
  tableId?: number
  status?: number
  statusLabel?: string
  accepted?: boolean
  reason?: string
}

/** onStateChange 的第二参数：区分「首次鉴权成功」与「断线重连成功」。 */
export interface ConnectionInfo {
  /** true = 页面生命周期内第一次鉴权成功；false = 断线重连成功。 */
  firstConnect: boolean
}

export interface PushClientOptions {
  /** 账号门店：AUTH 里的一致性校验值，必须与令牌账号记录一致。 */
  storeId: number
  onMessage: (message: PushMessage) => void
  onStateChange: (state: ConnectionState, info?: ConnectionInfo) => void
  /** 鉴权被拒（令牌失效 / 门店不一致 / 总部账号）：停止重连，由页面提示重新登录。 */
  onAuthFailed?: (reason: string) => void
}

/** 与后端 push.auth-timeout-seconds 对齐：5 秒没回执就当失败。 */
const AUTH_TIMEOUT_MS = 5_000
const WS_PATH = '/ws/push'

export class PushClient {
  private readonly options: PushClientOptions
  private ws: WebSocket | null = null
  private heartbeatTimer: number | null = null
  private authTimer: number | null = null
  private reconnectTimer: number | null = null
  private lastPongAt = 0
  private attempt = 0
  private stopped = false
  /** 是否已成功鉴权过：区分首次连接与重连（store 据此决定是否走增量补齐）。 */
  private everConnected = false
  /** 最后一条订单类消息（NEW_ORDER / ORDER_STATUS）的服务端 timestamp，0 表示还没收到。 */
  private lastOrderMessageAtValue = 0

  constructor(options: PushClientOptions) {
    this.options = options
  }

  /**
   * 最后一条订单类消息的服务端时间戳（epoch 毫秒，0 表示还没收到）。
   * 只用于观测与证据断言：**不拿它推进 since 游标**——推送失败只 warn 不补发，消息时间晚于已提交的变更，
   * 用它当游标会跳过「已提交但推送丢了」的订单，正好破坏 I-10 要补的场景。
   */
  get lastOrderMessageAt(): number {
    return this.lastOrderMessageAtValue
  }

  /** 首次连接（重复调用会先关旧连接再连）。 */
  connect(): void {
    this.stopped = false
    this.attempt = 0
    this.open()
  }

  /** 页面卸载时调用：停掉所有定时器并关闭连接，不再重连。 */
  stop(): void {
    this.stopped = true
    this.clearTimers()
    this.closeSocket()
    this.options.onStateChange('disconnected')
  }

  private open(): void {
    // 关键：先关旧连接。旧连接留着只会让服务端多一个直到 60 秒后才被清掉的僵尸会话。
    this.closeSocket()
    this.clearTimers()
    this.options.onStateChange('connecting')

    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    const socket = new WebSocket(`${protocol}//${window.location.host}${WS_PATH}`)
    this.ws = socket

    socket.onopen = () => {
      if (this.stopped || this.ws !== socket) {
        return
      }
      this.sendAuth()
      this.authTimer = window.setTimeout(() => {
        if (this.ws === socket) {
          this.drop('鉴权超时')
        }
      }, AUTH_TIMEOUT_MS)
    }

    socket.onmessage = (event: MessageEvent) => {
      if (this.ws !== socket) {
        return
      }
      let message: PushMessage
      try {
        message = JSON.parse(String(event.data)) as PushMessage
      } catch {
        // 非法 JSON 由服务端负责关连接，这里忽略即可
        return
      }
      this.handle(message)
    }

    socket.onclose = () => {
      if (this.ws !== socket) {
        return
      }
      this.ws = null
      this.clearTimers()
      if (this.stopped) {
        return
      }
      this.options.onStateChange('disconnected')
      this.scheduleReconnect()
    }

    // onerror 不需要单独处理：浏览器随后一定会触发 onclose，统一在那里退避重连
    socket.onerror = () => undefined
  }

  private handle(message: PushMessage): void {
    if (message.type === 'AUTH') {
      if (message.accepted) {
        this.clearAuthTimer()
        this.attempt = 0
        this.lastPongAt = Date.now()
        this.startHeartbeat()
        const firstConnect = !this.everConnected
        this.everConnected = true
        this.options.onStateChange('connected', { firstConnect })
      } else {
        const reason = message.reason || '鉴权失败'
        // 鉴权失败（令牌过期 / 门店不一致 / 总部账号）重连也没用，停在这里等页面处理
        this.stopped = true
        this.clearTimers()
        this.closeSocket()
        this.options.onStateChange('disconnected')
        this.options.onAuthFailed?.(reason)
      }
      return
    }
    if (message.type === 'HEARTBEAT') {
      this.lastPongAt = Date.now()
      return
    }
    if (message.type === 'NEW_ORDER' || message.type === 'ORDER_STATUS') {
      this.lastOrderMessageAtValue = Math.max(this.lastOrderMessageAtValue, message.timestamp || 0)
    }
    this.options.onMessage(message)
  }

  private sendAuth(): void {
    // 令牌只走消息体：不进 URL、不进查询串、不打日志
    this.send({
      type: 'AUTH',
      storeId: this.options.storeId,
      bizId: '0',
      timestamp: Date.now(),
      token: tokenStorage.get()
    })
  }

  private startHeartbeat(): void {
    this.stopHeartbeat()
    this.heartbeatTimer = window.setInterval(() => {
      // 连续两次心跳（60 秒）没有回包就判断线；服务端自己的判死阈值是 idle 60s + 扫描 10s = 70s，
      // 客户端先断先重连，不会出现「服务端已清、客户端还以为连着」的空窗。
      if (Date.now() - this.lastPongAt > HEARTBEAT_TIMEOUT_MS) {
        this.drop('心跳超时')
        return
      }
      this.send({
        type: 'HEARTBEAT',
        storeId: this.options.storeId,
        bizId: 'client',
        timestamp: Date.now()
      })
    }, HEARTBEAT_INTERVAL_MS)
  }

  /** 主动断开并重连（鉴权超时、心跳超时走这里）。 */
  private drop(reason: string): void {
    if (this.stopped) {
      return
    }
    // 原因只写控制台、不含令牌
    console.warn(`[kds] 推送连接断开：${reason}`)
    this.closeSocket()
    this.clearTimers()
    this.options.onStateChange('disconnected')
    this.scheduleReconnect()
  }

  private scheduleReconnect(): void {
    if (this.stopped || this.reconnectTimer !== null) {
      return
    }
    const delay = RECONNECT_DELAYS_MS[Math.min(this.attempt, RECONNECT_DELAYS_MS.length - 1)]
    this.attempt += 1
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = null
      this.open()
    }, delay)
  }

  private send(payload: Record<string, unknown>): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(payload))
    }
  }

  private closeSocket(): void {
    const socket = this.ws
    this.ws = null
    if (!socket) {
      return
    }
    socket.onopen = null
    socket.onmessage = null
    socket.onclose = null
    socket.onerror = null
    try {
      socket.close()
    } catch {
      // 已经关闭
    }
  }

  private clearAuthTimer(): void {
    if (this.authTimer !== null) {
      window.clearTimeout(this.authTimer)
      this.authTimer = null
    }
  }

  private stopHeartbeat(): void {
    if (this.heartbeatTimer !== null) {
      window.clearInterval(this.heartbeatTimer)
      this.heartbeatTimer = null
    }
  }

  private clearTimers(): void {
    this.clearAuthTimer()
    this.stopHeartbeat()
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer)
      this.reconnectTimer = null
    }
  }
}