# 车机匣云端 WebAPI

Python 3 标准库实现的云端/远程 HTTP API，**无第三方依赖**。它是**参数与配置中心**：

- 登录鉴权（HS256 Token，可注销/过期）
- 账号功能权限（`features`）控制
- 保存功能 6 / 7 / 9 的配置与座椅加热室外温度联动状态
- 控制类接口只返回动作描述（`action`），**不执行 ADB、不接触车机**
- 记录 App 上报的设备状态
- App 版本检查与更新包下载

本地 APK 收到 `action` 后在本机执行并回传结果：

| action.type | 本地执行内容 |
|---|---|
| `media_broadcast` | 发送 `com.ts.cockpit.carplay.action.media` 广播（`carplay_media_type` 3=下一首 / 4=上一首） |
| `keyevent` | root 注入 `input keyevent 188/189`（本地 800ms 去抖） |
| `apply_prefs` | root 更新 `/data/data/com.example.cartools/shared_prefs/cartools.xml` 对应配置项 |

无需长连接：App 每次点击/保存发一次 HTTP 请求，拿到 `action` 后在本地执行；后台保活由 App 内的前台服务与看门狗负责。

App 的「高级」页通过该服务登录、拉取状态并下发参数；服务地址默认 `http://<服务器IP>:8090`。

## 部署

### 1. 环境要求

- Python 3.8 及以上（只用标准库，无需 `pip install`）
- **不需要 ADB、不需要服务器与车机同网段**，任何能提供 HTTP 服务的机器/云主机均可
- 车机端安装本 App 与车机匣（`com.example.cartools`）；车机需有 root / `su` 才能执行 188/189 注入与写 `cartools.xml`
- 默认端口 `8090`

### 2. 获取代码

```bash
git clone -b feat/zh-adaptive-1.14.0 https://github.com/bymake/universal-installer-tv.git
cd universal-installer-tv/webapi
```

也可以直接把仓库中的 `webapi/` 目录复制到目标机器。

### 3. 修改 `config.json`

```json
{
  "host": "0.0.0.0",
  "port": 8090,
  "token_secret": "change-this-secret-to-a-long-random-string",
  "token_ttl_seconds": 28800,
  "cartools_package": "com.example.cartools",
  "state_file": "state.json",
  "outside_temperature_stale_seconds": 300,
  "seat_heat_link": { "enabled": true, "threshold_c": 10.0 },
  "app_version": {
    "packageName": "app.pwhs.universalinstaller",
    "versionName": "1.14.0",
    "versionCode": 2028,
    "file": "../build/auto-v1.14.0-adaptive.apk",
    "changelog": "当前版本",
    "publishedAt": "2026-12-18"
  },
  "users": [
    {
      "username": "admin",
      "password": "admin123",
      "features": ["wheel_media", "wheel_shortcut", "cabin_link", "seat_heat"],
      "role": "admin"
    }
  ]
}
```

关键字段：

| 字段 | 说明 |
|---|---|
| `host` / `port` | 监听地址与端口；需要 App 远程访问时必须保持 `0.0.0.0` |
| `token_secret` | 登录 Token 的 HMAC 密钥，**部署前务必改成足够长的随机字符串** |
| `token_ttl_seconds` | Token 有效期（秒），默认 8 小时 |
| `cartools_package` | 车机匣包名（App 下发广播时使用） |
| `state_file` | 运行状态文件（配置、室外温度、联动阈值、最近设备上报），相对 `webapi/` 目录；运行时自动生成，不应提交到 Git |
| `outside_temperature_stale_seconds` | 室外温度超过多少秒未更新视为过期（默认 300） |
| `seat_heat_link` | 室外温度联动的初始开关与阈值 |
| `app_version` | App 更新接口返回的信息；`file` 指向 APK 文件（相对 `webapi/` 或绝对路径） |
| `users` | 允许登录的账号；`features` 为账号被授权可用的功能：`wheel_media`、`wheel_shortcut`、`cabin_link`、`seat_heat` |

环境变量：`CART_API_CONFIG` 可指定配置文件路径（优先级高于默认的 `config.json`）。

### 4. 启动服务

**Windows：**

双击 `webapi\start_api.bat`，或在终端执行：

```powershell
cd D:\github\and\webapi
python server.py --config config.json
```

**Linux（推荐 systemd 常驻）：**

先编辑 `/etc/systemd/system/cartools-webapi.service`：

```ini
[Unit]
Description=Cartools Cloud WebAPI
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/universal-installer-tv/webapi
ExecStart=/usr/bin/python3 /opt/universal-installer-tv/webapi/server.py --config /opt/universal-installer-tv/webapi/config.json
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now cartools-webapi
sudo systemctl status cartools-webapi
journalctl -u cartools-webapi -f
```

临时后台运行也可以：

```bash
cd webapi
nohup python3 server.py --config config.json > webapi.log 2>&1 &
```

**Windows 开机自启（可选）：** 在“任务计划程序”中创建基本任务，触发器选“计算机启动时”，操作选“启动程序”，程序填 `python.exe`，参数填 `server.py --config config.json`，起始于填 `webapi` 目录。

### 5. 验证部署

```bash
# 健康检查（无需登录）
curl http://127.0.0.1:8090/api/health
# 返回 mode=action-descriptor，且响应里没有任何 adb 执行

# 登录拿 token
curl -X POST http://127.0.0.1:8090/api/login \
  -H "Content-Type: application/json" \
  -d "{\"username\":\"admin\",\"password\":\"admin123\"}"

# 携带 token 获取媒体键参数（只返回 action，不执行）
curl -X POST http://127.0.0.1:8090/api/wheel/media \
  -H "Authorization: Bearer <access_token>" \
  -H "Content-Type: application/json" \
  -d "{\"direction\":\"next\"}"
# => {"ok":true,"action":{"type":"media_broadcast","action":"com.ts.cockpit.carplay.action.media","direction":"next","carplay_media_type":3,"package":"com.example.cartools"},"message":"已下发媒体键参数：next"}
```

然后在 App「高级」页填写 `http://<服务器IP>:8090` 与账号密码登录；登录成功后页面会先上报本机设备状态，再拉取配置并显示功能面板。

### 6. 防火墙与安全

- 放行 TCP `8090`：
  - Windows：高级安全防火墙入站规则允许 `8090`
  - Linux：`sudo ufw allow 8090/tcp`
- 默认是明文 HTTP，**仅建议在可信局域网使用**；暴露公网请在前面加 Nginx / Caddy 的 HTTPS 反向代理，并在 App 高级页填写 https 地址
- 部署前修改 `users[].password` 和 `token_secret`
- `webapi/state.json` 为运行时状态，已加入 `.gitignore`，不要手工提交

### 7. 发布 App 新版本

1. 把新 APK 放到 `config.json` 里 `app_version.file` 指向的位置（或改成新的相对/绝对路径）
2. 更新 `app_version.versionName`、`versionCode`、`changelog`、`publishedAt`
3. 重启 WebAPI 服务使配置生效（`systemctl restart cartools-webapi` 或重新运行 `server.py`）

App 关于页会调用 `GET /api/app/version?versionCode=<本机版本>`，发现服务端 `versionCode` 更大时提示“发现新版本 x.y.z”并提供下载更新。

### 8. 常见问题

| 现象 | 排查 |
|---|---|
| App 提示“无法连接 API 服务” | 确认服务已启动、`host=0.0.0.0`、端口防火墙已放行，车机可访问 `http://服务器IP:8090/api/health` |
| 端口被占用 | Windows：`netstat -ano \| findstr 8090` 找到 PID 后结束进程；Linux：`ss -lntp \| grep 8090` |
| 登录成功但功能报 403 无权限 | 检查 `config.json` 的 `users[].features` 是否包含对应功能 |
| 接口返回 action 成功但车机无动作 | 检查车机 root / `su` 是否可用；功能 7/9 写配置需要 `uid=0`；车机是否安装车机匣 |
| 提示“本机未安装车机匣” | 车机安装 `com.example.cartools` 后重试 |
| 修改 `config.json` 不生效 | 配置只在启动时读取，修改后需重启服务 |

## 鉴权

```bash
# 登录
curl -X POST http://127.0.0.1:8090/api/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}'

# 之后所有请求带 Token
curl http://127.0.0.1:8090/api/me \
  -H "Authorization: Bearer <access_token>"
```

- Token：HMAC-SHA256 签名，默认 8 小时过期，服务端可注销。
- `POST /api/logout` 注销当前 Token。
- `GET /api/me` 查看当前用户与授权功能。

## 接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/api/health` | 否 | 存活检查（`mode=action-descriptor`） |
| POST | `/api/login` | 否 | 登录换取 token |
| POST | `/api/logout` | 是 | 注销当前 token |
| GET | `/api/me` | 是 | 当前用户/权限 |
| GET | `/api/device/status` | 是 | 读取最近一次 App 上报的设备状态 |
| POST | `/api/device/status` | 是 | App 上报本机状态（model/android/root/cartools_installed/accessibility_services） |
| POST | `/api/wheel/media` | 是（`wheel_media`） | 功能 6：返回下一首/上一首 action |
| POST | `/api/wheel/shortcut` | 是（`wheel_shortcut`） | 功能 6：返回 188/189 按键 action |
| GET/PUT | `/api/wheel/config` | 是（PUT 需 `wheel_media`） | 功能 6：方向盘开关与目标；PUT 返回 `apply_prefs` action |
| GET/PUT | `/api/cabin/config` | 是（PUT 需 `cabin_link`） | 功能 7：座舱联动三条规则与 hold 时长；PUT 返回 `apply_prefs` action |
| GET/PUT | `/api/seat-heat/config` | 是（PUT 需 `seat_heat`） | 功能 9：转速联动开关与座椅档位；PUT 返回 `apply_prefs` action |
| POST | `/api/seat-heat/cycle` | 是（`seat_heat`） | 功能 9：校验联动条件后返回 189 按键 action |
| GET | `/api/car/outside-temperature` | 是 | 查看最新室外温度与座椅加热联动判定 |
| POST | `/api/car/outside-temperature` | 是 | 上报室外温度（`outsideTemperature`） |
| GET/PUT | `/api/seat-heat/link` | 是 | 座椅加热室外温度联动开关与阈值 |

## 配置与 `cartools.xml` 映射

配置保存在云端 `state.json` 的 `configs` 下；`GET .../config` 返回当前 prefs 映射，`PUT .../config` 校验并保存后返回 `action: apply_prefs`，`updates` 里**只含本次变更的 prefs 键**，由 App 在本地写入车机匣 `cartools.xml`。

| 接口字段 | prefs 键 | 类型/取值 |
|---|---|---|
| `wheel.media_takeover` | `wheel_media_keys_enabled` | bool（取反） |
| `wheel.forward_enabled` | `wheel_key_forward_enabled` | bool |
| `wheel.wechat_forward_enabled` | `wheel_wechat_forward_enabled` | bool |
| `wheel.wechat_target` | `wheel_wechat_target` | string（`rvc` 规范化为 `rvc_float`） |
| `wheel.custom_forward_enabled` | `wheel_custom_forward_enabled` | bool |
| `wheel.custom_target` | `wheel_custom_target` | string |
| `cabin.open_window_close_ac` | `cabin_open_window_close_ac` | bool |
| `cabin.close_window_open_ac` | `cabin_close_window_open_ac` | bool |
| `cabin.open_ac_close_windows` | `cabin_open_ac_close_windows` | bool |
| `cabin.hold_seconds` | `cabin_link_hold_seconds` | int（0/10/15/20/30/45/60） |
| `seat_heat.engine_heat_enabled` | `engine_heat_seat_enabled` | bool |
| `seat_heat.engine_heat_level` | `engine_heat_seat_level` | int（1~3） |

## 功能 6：方向盘媒体键 / 快捷键

媒体键接口只返回参数：

```bash
curl -X POST http://127.0.0.1:8090/api/wheel/media \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"direction":"next"}'      # next=3，previous=4
```

返回：

```json
{
  "ok": true,
  "action": {
    "type": "media_broadcast",
    "action": "com.ts.cockpit.carplay.action.media",
    "direction": "next",
    "carplay_media_type": 3,
    "package": "com.example.cartools"
  },
  "message": "已下发媒体键参数：next"
}
```

由本地 App 调 `sendBroadcast(Intent(action).setPackage(pkg).putExtra("carplay_media_type", 3))`。

快捷键：

```bash
curl -X POST http://127.0.0.1:8090/api/wheel/shortcut \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"key":189}'               # 188 微信键 / 189 自定义键
```

返回 `{"ok":true,"action":{"type":"keyevent","key":189,"name":"custom"},...}`，由本地 App root 执行 `input keyevent 189`（本地 800ms 去抖）。

方向盘配置：

```bash
curl -X PUT http://127.0.0.1:8090/api/wheel/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"media_takeover":true,"forward_enabled":true,"custom_forward_enabled":true,"custom_target":"seat_heat"}'
```

`media_takeover=true` 表示 App 接管媒体键，对应 prefs `wheel_media_keys_enabled=false`。

## 功能 7：座舱联动 CabinLink

```bash
curl -X PUT http://127.0.0.1:8090/api/cabin/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"open_window_close_ac":true,"close_window_open_ac":true,"open_ac_close_windows":true,"hold_seconds":30}'
```

`hold_seconds` 只允许 `0/10/15/20/30/45/60`。

## 功能 9：座椅加热 / 转速联动

```bash
# 转速联动开关 + 预设档位（1~3）
curl -X PUT http://127.0.0.1:8090/api/seat-heat/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"engine_heat_enabled":true,"engine_heat_level":2}'

# 手动档位循环（需要先把 189 键目标设为 seat_heat）
curl -X POST http://127.0.0.1:8090/api/seat-heat/cycle \
  -H "Authorization: Bearer <token>"
```

`cycle` 返回 `action: {"type":"keyevent","key":189,"name":"custom","purpose":"seat_heat_cycle"}`，由 App 本地注入 189。

## 座椅加热室外温度联动

温度来源：腾讯车联 `com.tencent.wecarbase.carinfo.model.OutsideTemperatureModel` 的
`outsideTemperature` 字段（getter `getOutsideTemperature()`）。PC 端无法直接调用车机里的 Java 对象，
由车机侧读取后通过下面接口上报；服务端保存最近一次温度并据此判定。

```bash
# 上报室外温度（也接受 outside_temperature / temperature）
curl -X POST http://127.0.0.1:8090/api/car/outside-temperature \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"outsideTemperature": 6.5}'

# 设置联动开关和触发阈值（室外温度 <= 阈值时允许座椅加热）
curl -X PUT http://127.0.0.1:8090/api/seat-heat/link \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"enabled": true, "threshold_c": 10}'

# 查看当前温度、阈值和 should_heat 判定
curl http://127.0.0.1:8090/api/seat-heat/link \
  -H "Authorization: Bearer <token>"
```

- 联动开启时，`POST /api/seat-heat/cycle` 会先校验温度：温度高于阈值或未获取到温度会返回 409；
  传 `{"force": true}` 可强制触发。
- 温度超过 `outside_temperature_stale_seconds`（默认 300 秒）未更新会标记为过期，不再允许自动启动。
- 状态保存在 `webapi/state.json`，重启服务后仍保留最近一次温度和阈值。

## 设备状态上报

服务端不再通过 ADB 探测车机；设备状态来自 App 上报：

```bash
curl -X POST http://127.0.0.1:8090/api/device/status \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"state":"device","model":"车机型号","android":"12","root":true,"cartools_installed":true,"accessibility_services":"..."}'
```

App 打开高级页刷新时会自动探测本机（型号、Android 版本、root 可用性、车机匣安装状态、无障碍服务）并上报，随后读取最新状态。

## App 版本与更新

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/api/app/version` | 否 | 返回最新 versionName/versionCode/downloadUrl/changelog；带 `?versionCode=<本机>` 时返回 `needUpdate` |
| GET | `/api/app/download` | 否 | 下载 `config.json` 里 `app_version.file` 指向的 APK |

```bash
curl "http://127.0.0.1:8090/api/app/version?versionCode=2028"
```

在 `config.json` 的 `app_version` 中修改 `versionName` / `versionCode` / `file` / `changelog`，
客户端发现 `versionCode` 大于本机版本时会提示“发现新版本 x.y.z”并提供更新。

## 本地执行要求（车机端）

- 功能 6 媒体键：向 `com.example.cartools` 发送 `com.ts.cockpit.carplay.action.media` 广播。
- 功能 6 快捷键：需要车机 root / `su`，由 App 执行 `input keyevent 188/189`（本地 800ms 去抖）。
- 功能 7/9 配置：需要车机 root / `su` 与已安装车机匣；App 写入 `cartools.xml` 后车机匣需重启应用重新加载配置（接口返回 `restart_required: true`）。
- 真实的车窗/空调/座椅 Binder 动作由车机上的车机匣服务执行；云端 WebAPI 只负责鉴权、权限、配置与参数下发。