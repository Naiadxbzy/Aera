# 后台连接说明

在「设置 → 后台连接」管理生成期间的后台运行、系统联网豁免和 OpenAI 断线续接。

## 普通增强

- 回复由前台服务处理。切换会话、离开聊天页或锁屏后，前台服务继续接收响应，并在通知栏显示生成状态和停止入口。
- 有活动生成任务时持有带超时的部分唤醒锁并定期续期。所有任务结束后释放唤醒锁并结束前台服务。
- 普通增强默认开启。生成请求与前置视觉识别请求的单次读取静默超时为 10 分钟。遇到断网时，尚未发出的步骤最多等待 10 分钟，网络恢复后自动继续。
- 回复生成期间定期保存收到的正文和思考内容。已发出的请求中断且无法续接时，保留已有内容，暂停该会话的待发送队列。
- 设置页提供电池优化、应用后台运行和通知权限的系统设置入口。关闭普通增强后，新请求采用 120 秒单次读取静默超时及 30 分钟单次运行上限。

## Shizuku 和 Root 增强

- 启动 Shizuku v13 或更新版本，在后台连接页按提示授权并应用系统豁免。可使用 ADB 或 Root 启动的 Shizuku。
- Doze 省电豁免允许 Aera 在 Doze 模式下使用网络和部分唤醒锁。省流量模式豁免允许 Aera 在该模式下使用后台计量网络。两项设置均针对 Aera，应用后分别核验。
- Aera 记录自己新增的豁免，可从后台连接页撤销。设备上已有的豁免继续由系统设置管理。
- 在已 Root 的设备上，也可主动选择直接 Root 授权，由设备的 Root 管理器处理确认。此入口应用同样的两项 Aera 豁免。

## OpenAI 断线续接

- 断线续接默认关闭，可在后台连接页单独开启。它适用于使用 OpenAI 官方接口和支持后台流式生成的模型发起的 Responses 请求。开启后，OpenAI 会暂存后台响应供续接。
- 连接中断后，Aera 通过 GET 和事件序号读取同一条响应。Aera 进程被回收后，如果本地已保存响应编号且服务端仍保留响应，可继续取回内容。
- 其他协议或无法续接的请求会保留已收到的内容。如需重新生成，由用户手动发起。

## 系统限制

实际断网期间，设备要等网络恢复后才能接收新内容。厂商后台清理、系统任务管理器停止、强制停止及 Android 前台服务运行时限都可能结束本地生成。OpenAI 响应能否续接还取决于服务端是否仍保留结果。生成期间使用豁免和唤醒锁会增加耗电。

## 参考资料

- [Android Doze 与应用待机模式](https://developer.android.com/training/monitoring-device-state/doze-standby)
- [Android 省流量模式](https://developer.android.com/develop/connectivity/network-ops/data-saver)
- [Android 前台服务运行时限](https://developer.android.com/develop/background-work/services/fgs/timeout)
- [Android 任务管理器中的停止操作](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping)
- [Shizuku 用户指南](https://shizuku.rikka.app/guide/setup/)
- [OpenAI Responses 后台模式](https://developers.openai.com/api/docs/guides/background)
