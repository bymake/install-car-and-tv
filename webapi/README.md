# 车机匣本地 WebAPI

Python 3 标准库实现的本地 HTTP API，**无第三方依赖**。提供登录鉴权，并在鉴权通过后通过 ADB 真实控制车机上的车机匣功能 6 / 7 / 9，同时提供 App 版本检查与更新包下载接口。

App 的「高级」页通过该服务登录、拉取状态并下发控制请求；服务地址默认 `http://<运行本服务的电脑IP>:8090`。

## 部署

### 1. 环境要求

- Python 3.8 及以上（只用标准库，无需 `pip install`）
- ADB（Android platform-tools），并已连接目标车机：
  - USB：`adb devices` 可见设备
  - 网络 ADB：先执行 `adb connect 车机IP:5555`
- 车机已安装车机匣（默认包名 `com.example.cartools`），且功能 7 / 9 的配置读写需要车机具备 root / `su`
- 运行服务的电脑与车机（及手机 App）网络互通；默认端口 `8090`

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
  "adb_path": "adb",
  "adb_serial": "",
  "cartools_package": "com.example.cartools",
  "cartools_prefs": "cartools.xml",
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
| `host` / `port` | 监听地址与端口；需要 App 通过局域网访问时必须保持 `0.0.0.0` |
| `token_secret` | 登录 Token 的 HMAC 密钥，**部署前务必改成足够长的随机字符串** |
| `token_ttl_seconds` | Token 有效期（秒），默认 8 小时 |
| `adb_path` | `adb` 可执行文件路径；已加入 PATH 可写 `adb`，Windows 可写绝对路径 |
| `adb_serial` | 目标设备序列号（`adb devices` 第一列）；只有一台设备时可留空 |
| `cartools_package` / `cartools_prefs` | 车机匣包名与 SharedPreferences 文件名 |
| `state_file` | 运行状态文件（室外温度、联动阈值等），相对 `webapi/` 目录；运行时自动生成，不应提交到 Git |
| `outside_temperature_stale_seconds` | 室外温度超过多少秒未更新视为过期（默认 300） |
| `seat_heat_link` | 室外温度联动的初始开关与阈值 |
| `app_version` | App 更新接口返回的信息；`file` 指向 APK 文件（相对 `webapi/` 或绝对路径） |
| `users` | 允许登录的账号；`features` 为账号被授权可用的功能：`wheel_media`、`wheel_shortcut`、`cabin_link`、`seat_heat` |

环境变量（优先级高于 `config.json`）：

- `ADB_PATH`：adb 路径
- `ADB_SERIAL`：设备序列号
- `CART_API_CONFIG`：配置文件路径

### 4. 连接车机并确认 ADB

```bash
adb devices
# 能看到目标设备，状态为 device
adb -s <serial> shell su -c id
# 返回 uid=0 说明 root 可用（功能 7/9 写配置需要）
```

如果设备显示 `unauthorized`，在车机上确认允许 USB 调试；`offline` 请重新插拔或 `adb reconnect`。

### 5. 启动服务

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
Description=Cartools Local WebAPI
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/universal-installer-tv/webapi
ExecStart=/usr/bin/python3 /opt/universal-installer-tv/webapi/server.py --config /opt/universal-installer-tv/webapi/config.json
Environment=ADB_PATH=/usr/bin/adb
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

### 6. 验证部署

```bash
# 健康检查（无需登录）
curl http://127.0.0.1:8090/api/health

# 登录拿 token
curl -X POST http://127.0.0.1:8090/api/login \
  -H "Content-Type: application/json" \
  -d "{\"username\":\"admin\",\"password\":\"admin123\"}"

# 携带 token 查看设备状态
curl http://127.0.0.1:8090/api/device/status \
  -H "Authorization: Bearer <access_token>"
```

然后在 App「高级」页填写 `http://<电脑局域网IP>:8090` 与账号密码登录；登录成功后页面会拉取状态并显示功能面板。

### 7. 防火墙与安全

- 放行 TCP `8090`：
  - Windows：高级安全防火墙入站规则允许 `8090`
  - Linux：`sudo ufw allow 8090/tcp`
- 默认是明文 HTTP，**仅建议在可信局域网使用**；暴露公网请在前面加 Nginx / Caddy 的 HTTPS 反向代理
- 部署前修改 `users[].password` 和 `token_secret`
- `webapi/state.json` 为运行时状态，已加入 `.gitignore`，不要手工提交

### 8. 发布 App 新版本

1. 把新 APK 放到 `config.json` 里 `app_version.file` 指向的位置（或改成新的相对/绝对路径）
2. 更新 `app_version.versionName`、`versionCode`、`changelog`、`publishedAt`
3. 重启 WebAPI 服务使配置生效（`systemctl restart cartools-webapi` 或重新运行 `server.py`）

App 关于页会调用 `GET /api/app/version?versionCode=<本机版本>`，发现服务端 `versionCode` 更大时提示“发现新版本 x.y.z”并提供下载更新。

### 9. 常见问题

| 现象 | 排查 |
|---|---|
| App 提示“无法连接 API 服务” | 确认服务已启动、`host=0.0.0.0`、端口防火墙已放行、电脑与手机同一网络，浏览器可打开 `http://IP:8090/api/health` |
| 端口被占用 | Windows：`netstat -ano \| findstr 8090` 找到 PID 后结束进程；Linux：`ss -lntp \| grep 8090` |
| 提示找不到 adb | 在 `config.json` 填写 `adb_path` 绝对路径，或把 platform-tools 加入 PATH |
| 设备离线 / unauthorized | 检查 USB 调试授权，重新 `adb connect` 或 `adb kill-server && adb start-server` |
| 功能 7/9 保存失败 | 确认车机 root / `su` 可用，`adb -s <serial> shell su -c id` 返回 uid=0 |
| 登录成功但功能报无权限 | 检查 `config.json` 的 `users[].features` 是否包含对应功能 |
| 修改 `config.json` 不生效 | 配置只在启动时读取，修改后需重启服务 |

## 鉴权

```bash
# 登录
curl -X POST http://127.0.0.1:8090/api/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}'

# 之后所有请求带 Token
curl http://127.0.0.1:8090/api/device/status \
  -H "Authorization: Bearer <access_token>"
```

- Token：HS256 签名，默认 8 小时过期，服务端可注销。
- `POST /api/logout` 注销当前 Token。
- `GET /api/me` 查看当前用户与授权功能。

## 接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/api/health` | 否 | 存活检查 |
| POST | `/api/login` | 否 | 登录换取 token |
| POST | `/api/logout` | 是 | 注销当前 token |
| GET | `/api/me` | 是 | 当前用户/权限 |
| GET | `/api/device/status` | 是 | ADB 连接、车机型号、root、车机匣安装状态 |
| POST | `/api/wheel/media` | 是 | 功能 6：媒体下一首/上一首 |
| POST | `/api/wheel/shortcut` | 是 | 功能 6：注入 188/189 快捷键 |
| GET/PUT | `/api/wheel/config` | 是 | 功能 6：方向盘相关开关与目标 |
| GET/PUT | `/api/cabin/config` | 是 | 功能 7：座舱联动三条规则与 hold 时长 |
| GET/PUT | `/api/seat-heat/config` | 是 | 功能 9：转速联动开关与座椅档位 |
| POST | `/api/seat-heat/cycle` | 是 | 功能 9：通过 189 键触发手动档位循环 |
| GET | `/api/car/outside-temperature` | 是 | 查看最新室外温度与座椅加热联动判定 |
| POST | `/api/car/outside-temperature` | 是 | 上报室外温度（`outsideTemperature`） |
| GET/PUT | `/api/seat-heat/link` | 是 | 座椅加热室外温度联动开关与阈值 |

### 功能 6：方向盘媒体键 / 快捷键

媒体键走车机广播协议：

```bash
curl -X POST http://127.0.0.1:8090/api/wheel/media \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"direction":"next"}'      # next=3，previous=4
```

实际执行：`am broadcast -a com.ts.cockpit.carplay.action.media --ei carplay_media_type 3 -p com.example.cartools`。

快捷键：

```bash
curl -X POST http://127.0.0.1:8090/api/wheel/shortcut \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"key":189}'               # 188 微信键 / 189 自定义键
```

实际执行：`input keyevent 189`（服务端自带 800ms 去抖）。

配置（`media_takeover=true` 表示 App 接管媒体键，对应 prefs `wheel_media_keys_enabled=false`）：

```bash
curl -X PUT http://127.0.0.1:8090/api/wheel/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"media_takeover":true,"forward_enabled":true,"custom_forward_enabled":true,"custom_target":"seat_heat"}'
```

### 功能 7：座舱联动 CabinLink

```bash
curl -X PUT http://127.0.0.1:8090/api/cabin/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"open_window_close_ac":true,"close_window_open_ac":true,"open_ac_close_windows":true,"hold_seconds":30}'
```

`hold_seconds` 只允许 `0/10/15/20/30/45/60`。

### 功能 9：座椅加热 / 转速联动

```bash
# 转速联动开关 + 预设档位（1~3）
curl -X PUT http://127.0.0.1:8090/api/seat-heat/config \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"engine_heat_enabled":true,"engine_heat_level":2}'

# 手动档位循环（需要先把 189 键目标设为 seat_heat）
curl -X POST http://127.0.0.1:8090/api/seat-heat/cycle \
  -H "Authorization: Bearer <token>"
```

### 座椅加热室外温度联动

温度来源：腾讯车联 `com.tencent.wecarbase.carinfo.model.OutsideTemperatureModel` 的
`outsideTemperature` 字段（getter `getOutsideTemperature()`）。PC 端无法直接调用车机里的 Java 对象，
由车机侧/云端读取后通过下面接口上报；服务端保存最近一次温度并据此判定。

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

## App 版本与更新

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/api/app/version` | 否 | 返回最新 versionName/versionCode/downloadUrl/changelog |
| GET | `/api/app/download` | 否 | 下载 config.json 里 `app_version.file` 指向的 APK |

```bash
curl "http://127.0.0.1:8090/api/app/version?versionCode=2028"
```

在 `config.json` 的 `app_version` 中修改 `versionName` / `versionCode` / `file` / `changelog`，
客户端发现 `versionCode` 大于本机版本时会提示“发现新版本 x.y.z”并提供更新。

## 设备要求与说明

- 电脑用 ADB 连接车机（USB 或 `adb connect 车机IP:5555`），先 `adb devices` 能看到设备。
- 功能 6 的媒体键通过广播投递给车机匣；快捷键通过 Android 输入事件注入。
- 功能 7/9 的配置读写 `cartools.xml`，需要车机有 root/su；写入后车机匣进程需要重启应用才会重新加载配置（接口返回 `restart_required: true`）。
- 真实的车窗/空调/座椅 Binder 动作由车机上的车机匣服务执行，本 API 只负责登录鉴权、下发控制命令和配置。
- 默认明文 HTTP，仅建议在局域网使用；暴露公网请在前面加 HTTPS 反向代理。