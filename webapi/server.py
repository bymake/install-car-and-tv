#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
cartools 云端 / 远程 WebAPI（Python 标准库实现，无第三方依赖）

职责（纯参数与配置中心，不执行 ADB，不直接接触车机）：
  - 登录鉴权（HMAC-SHA256 Token，可注销/过期）
  - 保存功能 6 / 7 / 9 的配置与室外温度联动状态
  - 按请求返回“动作描述”（action descriptor），由本地 APK 内置的 cartools 模块在设备上拼装并执行
  - App 版本检查与更新包下载

本地 APK 收到 action 后在本机执行（由本 App 内置 cartools 模块完成）：
  - media_key：本地派发系统媒体上一首/下一首按键事件
  - keyevent：本地注入 188 / 189 按键事件
  - apply_prefs：写入本 App 自己的 SharedPreferences（cartools.xml）

运行：
  python server.py --config config.json
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DEFAULT_CONFIG = os.path.join(BASE_DIR, "config.json")
CONFIG_PATH = DEFAULT_CONFIG
ALL_FEATURES = ["wheel_media", "wheel_shortcut", "cabin_link", "seat_heat"]

# ---------------------------------------------------------------------------
# 配置
# ---------------------------------------------------------------------------

CONFIG = {}


def load_config(path):
    global CONFIG, CONFIG_PATH
    CONFIG_PATH = os.path.abspath(path)
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        CONFIG = json.load(f)
    CONFIG.setdefault("app_version", {})
    CONFIG.setdefault("host", "0.0.0.0")
    CONFIG.setdefault("port", 8090)
    CONFIG.setdefault("token_ttl_seconds", 8 * 3600)
    CONFIG.setdefault("users", [])
    CONFIG.setdefault("outside_temperature_stale_seconds", 300)
    if "login_required" not in CONFIG:
        CONFIG["login_required"] = True
    CONFIG["login_required"] = bool(CONFIG["login_required"])
    CONFIG.setdefault("admin_api_key", "")


def save_config():
    tmp = CONFIG_PATH + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(CONFIG, f, ensure_ascii=False, indent=2)
    os.replace(tmp, CONFIG_PATH)


# ---------------------------------------------------------------------------
# Token（简化 JWT：HS256）
# ---------------------------------------------------------------------------

REVOKED_JTIS = set()
REVOKED_LOCK = threading.Lock()

# ---------------------------------------------------------------------------
# 云端运行状态（配置 + 室外温度 + 最近上报的设备信息）
# ---------------------------------------------------------------------------

STATE_LOCK = threading.Lock()
_STATE = None


def _state_path():
    return os.path.join(BASE_DIR, CONFIG.get("state_file", "state.json"))


def _default_link():
    cfg = CONFIG.get("seat_heat_link") or {}
    return {
        "enabled": bool(cfg.get("enabled", True)),
        "threshold_c": float(cfg.get("threshold_c", 10.0)),
    }


def _default_wheel_config():
    return {
        "media_takeover": True,
        "forward_enabled": False,
        "wechat_forward_enabled": False,
        "wechat_target": "",
        "custom_forward_enabled": False,
        "custom_target": "",
    }


def _default_cabin_config():
    return {
        "open_window_close_ac": True,
        "close_window_open_ac": True,
        "open_ac_close_windows": True,
        "hold_seconds": 30,
    }


def _default_seat_config():
    return {
        "engine_heat_enabled": False,
        "engine_heat_level": 1,
    }


def _default_configs():
    return {
        "wheel": _default_wheel_config(),
        "cabin": _default_cabin_config(),
        "seat_heat": _default_seat_config(),
    }


def _merge_defaults(defaults, saved):
    out = dict(defaults)
    if isinstance(saved, dict):
        for key, default in defaults.items():
            if key in saved and saved[key] is not None:
                if isinstance(default, bool):
                    out[key] = bool(saved[key])
                elif isinstance(default, int):
                    try:
                        out[key] = int(saved[key])
                    except (TypeError, ValueError):
                        pass
                elif isinstance(default, float):
                    try:
                        out[key] = float(saved[key])
                    except (TypeError, ValueError):
                        pass
                else:
                    out[key] = str(saved[key])
    return out


def _load_state_locked():
    global _STATE
    if _STATE is not None:
        return _STATE
    state = {
        "outside_temperature": None,
        "outside_temperature_at": 0,
        "seat_heat_link": _default_link(),
        "configs": _default_configs(),
        "device": {},
    }
    try:
        with open(_state_path(), "r", encoding="utf-8") as f:
            saved = json.load(f)
        if isinstance(saved, dict):
            if saved.get("outside_temperature") is not None:
                state["outside_temperature"] = float(saved["outside_temperature"])
            state["outside_temperature_at"] = int(saved.get("outside_temperature_at") or 0)
            link = saved.get("seat_heat_link")
            if isinstance(link, dict):
                state["seat_heat_link"]["enabled"] = bool(link.get("enabled", state["seat_heat_link"]["enabled"]))
                state["seat_heat_link"]["threshold_c"] = float(
                    link.get("threshold_c", state["seat_heat_link"]["threshold_c"])
                )
            configs = saved.get("configs")
            if isinstance(configs, dict):
                defaults = _default_configs()
                for section in ("wheel", "cabin", "seat_heat"):
                    if isinstance(configs.get(section), dict):
                        state["configs"][section] = _merge_defaults(defaults[section], configs[section])
            device = saved.get("device")
            if isinstance(device, dict):
                state["device"] = device
    except (OSError, ValueError, TypeError):
        pass
    _STATE = state
    return _STATE


def _save_state_locked():
    state = _STATE
    if state is None:
        return
    tmp = _state_path() + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, indent=2)
    os.replace(tmp, _state_path())


def get_state():
    with STATE_LOCK:
        return json.loads(json.dumps(_load_state_locked()))


def update_state(mutator):
    with STATE_LOCK:
        state = _load_state_locked()
        mutator(state)
        _save_state_locked()
        return json.loads(json.dumps(state))


def seat_heat_link_summary(state=None):
    state = state or get_state()
    temp = state.get("outside_temperature")
    at = int(state.get("outside_temperature_at") or 0)
    link = state["seat_heat_link"]
    age = int(time.time() - at) if at else None
    stale_after = int(CONFIG.get("outside_temperature_stale_seconds", 300))
    stale = bool(age is not None and age > stale_after)
    should_heat = None
    reason = "尚未获取到室外温度"
    if temp is not None:
        if not link["enabled"]:
            should_heat = None
            reason = "座椅加热温度联动未开启"
        elif stale:
            should_heat = None
            reason = f"室外温度已超过 {stale_after} 秒未更新"
        else:
            should_heat = temp <= link["threshold_c"]
            reason = (
                f"室外温度 {temp:g}°C ≤ 阈值 {link['threshold_c']:g}°C，允许座椅加热"
                if should_heat
                else f"室外温度 {temp:g}°C > 阈值 {link['threshold_c']:g}°C，不启动座椅加热"
            )
    return {
        "outside_temperature": temp,
        "outside_temperature_at": at or None,
        "outside_temperature_age_seconds": age,
        "outside_temperature_stale": stale,
        "link_enabled": link["enabled"],
        "threshold_c": link["threshold_c"],
        "should_heat": should_heat,
        "reason": reason,
    }


# ---------------------------------------------------------------------------
# 配置 <-> cartools prefs 映射
# ---------------------------------------------------------------------------

def wheel_prefs(cfg):
    return {
        "wheel_media_keys_enabled": not bool(cfg.get("media_takeover", True)),
        "wheel_key_forward_enabled": bool(cfg.get("forward_enabled", False)),
        "wheel_wechat_forward_enabled": bool(cfg.get("wechat_forward_enabled", False)),
        "wheel_wechat_target": str(cfg.get("wechat_target", "")),
        "wheel_custom_forward_enabled": bool(cfg.get("custom_forward_enabled", False)),
        "wheel_custom_target": str(cfg.get("custom_target", "")),
    }


def cabin_prefs(cfg):
    return {
        "cabin_open_window_close_ac": bool(cfg.get("open_window_close_ac", True)),
        "cabin_close_window_open_ac": bool(cfg.get("close_window_open_ac", True)),
        "cabin_open_ac_close_windows": bool(cfg.get("open_ac_close_windows", True)),
        "cabin_link_hold_seconds": int(cfg.get("hold_seconds", 30)),
    }


def seat_prefs(cfg):
    return {
        "engine_heat_seat_enabled": bool(cfg.get("engine_heat_enabled", False)),
        "engine_heat_seat_level": int(cfg.get("engine_heat_level", 1)),
    }


def all_prefs(state):
    configs = state["configs"]
    out = {}
    out.update(wheel_prefs(configs["wheel"]))
    out.update(cabin_prefs(configs["cabin"]))
    out.update(seat_prefs(configs["seat_heat"]))
    return out


def features_summary(state):
    configs = state["configs"]
    return {
        "wheel": dict(configs["wheel"]),
        "cabin": dict(configs["cabin"]),
        "seat_heat": dict(configs["seat_heat"]),
    }


def config_payload(state, updated=None, action=None):
    payload = {
        "ok": True,
        "prefs": all_prefs(state),
        "features": features_summary(state),
        "seat_heat_link": seat_heat_link_summary(state),
        "restart_required": False,
        "note": "配置保存在云端；App 收到 action 后写入本机内置 cartools 配置（无需重启）",
    }
    if updated is not None:
        payload["updated"] = updated
    if action is not None:
        payload["action"] = action
    return payload


# ---------------------------------------------------------------------------
# 鉴权
# ---------------------------------------------------------------------------

def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(text: str) -> bytes:
    pad = "=" * (-len(text) % 4)
    return base64.urlsafe_b64decode(text + pad)


def issue_token(username, features):
    now = int(time.time())
    payload = {
        "sub": username,
        "features": features,
        "iat": now,
        "exp": now + int(CONFIG["token_ttl_seconds"]),
        "jti": uuid.uuid4().hex,
    }
    header = {"alg": "HS256", "typ": "JWT"}
    h = _b64url(json.dumps(header, separators=(",", ":")).encode())
    p = _b64url(json.dumps(payload, separators=(",", ":")).encode())
    signing_input = f"{h}.{p}".encode("ascii")
    secret = CONFIG["token_secret"].encode("utf-8")
    sig = _b64url(hmac.new(secret, signing_input, hashlib.sha256).digest())
    return f"{h}.{p}.{sig}", payload


def verify_token(token: str):
    try:
        h, p, s = token.split(".")
        signing_input = f"{h}.{p}".encode("ascii")
        secret = CONFIG["token_secret"].encode("utf-8")
        expected = _b64url(hmac.new(secret, signing_input, hashlib.sha256).digest())
        if not hmac.compare_digest(expected, s):
            return None
        payload = json.loads(_b64url_decode(p).decode("utf-8"))
        if int(payload.get("exp", 0)) < int(time.time()):
            return None
        with REVOKED_LOCK:
            if payload.get("jti") in REVOKED_JTIS:
                return None
        return payload
    except Exception:
        return None


def normalize_target(value):
    value = str(value).strip()
    if value == "rvc":
        return "rvc_float"
    if value == "netease":
        return "netease"
    return value


# ---------------------------------------------------------------------------
# HTTP 服务
# ---------------------------------------------------------------------------

WHEEL_MEDIA_TYPE = {"next": 3, "previous": 4}
SHORTCUT_KEYS = {188: "wechat", 189: "custom"}
CABIN_HOLD_ALLOWED = {0, 10, 15, 20, 30, 45, 60}


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status
        self.message = message


class Handler(BaseHTTPRequestHandler):
    server_version = "CartoolsCloudAPI/2.0"

    def log_message(self, fmt, *args):
        sys.stderr.write("[%s] %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # ---- helpers ----
    def _send(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length > 0 else b""
        if not raw:
            return {}
        try:
            body = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            raise ApiError(400, "请求体必须是 JSON")
        if not isinstance(body, dict):
            raise ApiError(400, "请求体必须是 JSON 对象")
        return body

    def _login_required(self):
        return bool(CONFIG.get("login_required", True))

    def _auth(self):
        # 登录开关关闭：免登录放行，直接授予全部功能
        if not self._login_required():
            now = int(time.time())
            return {
                "sub": "guest",
                "features": list(ALL_FEATURES),
                "iat": now,
                "exp": 0,
                "jti": None,
                "guest": True,
            }
        header = self.headers.get("Authorization") or ""
        if not header.startswith("Bearer "):
            raise ApiError(401, "未登录或缺少 Authorization: Bearer <token>")
        payload = verify_token(header[7:].strip())
        if not payload:
            raise ApiError(401, "Token 无效或已过期，请重新登录")
        return payload

    def _require_feature(self, claims, feature):
        features = claims.get("features") or []
        if feature not in features:
            raise ApiError(403, f"当前账号未授权功能：{feature}")

    def do_GET(self):
        self._dispatch("GET")

    def do_POST(self):
        self._dispatch("POST")

    def do_PUT(self):
        self._dispatch("PUT")

    def _dispatch(self, method):
        path = urlparse(self.path).path.rstrip("/") or "/"
        try:
            if method == "GET" and path in ("/", "/api/health"):
                self._send(200, {"ok": True, "service": "cartools-cloud-webapi", "mode": "action-descriptor", "time": int(time.time())})
                return

            if method == "POST" and path == "/api/login":
                self._handle_login()
                return

            # ---- 登录开关：策略查询 / 运行期切换 ----
            if method == "GET" and path == "/api/auth/policy":
                self._send(200, {
                    "ok": True,
                    "login_required": self._login_required(),
                    "features": list(ALL_FEATURES) if not self._login_required() else [],
                })
                return

            if method == "PUT" and path == "/api/auth/policy":
                self._handle_auth_policy_update()
                return

            if method == "GET" and path == "/api/app/version":
                self._handle_app_version()
                return

            if method == "GET" and path == "/api/app/download":
                self._handle_app_download()
                return

            claims = self._auth()

            if method == "POST" and path == "/api/logout":
                jti = claims.get("jti")
                if jti:
                    with REVOKED_LOCK:
                        REVOKED_JTIS.add(jti)
                self._send(200, {"ok": True, "message": "已注销"})
                return

            if method == "GET" and path == "/api/me":
                self._send(200, {"ok": True, "username": claims["sub"], "features": claims.get("features", []),
                                "expires_at": claims["exp"]})
                return

            # ---- 设备状态：由 App 本地上报（服务端不接触设备） ----
            if method == "GET" and path == "/api/device/status":
                state = get_state()
                device = state.get("device") or {"state": "offline", "source": "none"}
                self._send(200, {"ok": True, "device": device})
                return

            if method == "POST" and path == "/api/device/status":
                body = self._read_json()
                device = {
                    "state": str(body.get("state") or "device"),
                    "model": str(body.get("model") or ""),
                    "android": str(body.get("android") or ""),
                    "root": bool(body.get("root", False)),
                    "cartools_ready": bool(body.get("cartools_ready", True)),
                    "accessibility_services": str(body.get("accessibility_services") or ""),
                    "reported_at": int(time.time()),
                    "source": "app",
                }

                def mutate_current(state):
                    state["device"] = device

                update_state(mutate_current)
                self._send(200, {"ok": True, "device": device})
                return

            # ---- 室外温度（由 App 读取车机腾讯车联温度后上报） ----
            if method == "GET" and path == "/api/car/outside-temperature":
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary()})
                return

            if method == "POST" and path == "/api/car/outside-temperature":
                body = self._read_json()
                raw = body.get("outsideTemperature", body.get("outside_temperature", body.get("temperature")))
                if raw is None:
                    raise ApiError(400, "缺少 outsideTemperature（也接受 outside_temperature / temperature）")
                try:
                    temp = float(raw)
                except (TypeError, ValueError):
                    raise ApiError(400, "outsideTemperature 必须是数字（摄氏度）")
                if temp < -60 or temp > 80:
                    raise ApiError(400, "outsideTemperature 超出合理范围 -60 ~ 80°C")
                now = int(time.time())

                def mutate(state):
                    state["outside_temperature"] = temp
                    state["outside_temperature_at"] = now

                new_state = update_state(mutate)
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary(new_state)})
                return

            # ---- 座椅加热室外温度联动配置 ----
            if method == "GET" and path == "/api/seat-heat/link":
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary()})
                return

            if method == "PUT" and path == "/api/seat-heat/link":
                body = self._read_json()
                enabled = body.get("enabled")
                threshold = body.get("threshold_c", body.get("threshold", body.get("temperature")))
                if enabled is None and threshold is None:
                    raise ApiError(400, "没有可更新的字段（enabled / threshold_c）")
                parsed_threshold = None
                if threshold is not None:
                    try:
                        parsed_threshold = float(threshold)
                    except (TypeError, ValueError):
                        raise ApiError(400, "threshold_c 必须是数字")
                    if parsed_threshold < -40 or parsed_threshold > 50:
                        raise ApiError(400, "threshold_c 超出合理范围 -40 ~ 50°C")

                def mutate(state):
                    if enabled is not None:
                        state["seat_heat_link"]["enabled"] = bool(enabled)
                    if parsed_threshold is not None:
                        state["seat_heat_link"]["threshold_c"] = parsed_threshold

                new_state = update_state(mutate)
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary(new_state)})
                return

            # ---- 功能 6：方向盘媒体键 / 快捷键转发（返回 action，由 App 本地执行） ----
            if method == "POST" and path == "/api/wheel/media":
                self._require_feature(claims, "wheel_media")
                body = self._read_json()
                direction = body.get("direction")
                if direction not in WHEEL_MEDIA_TYPE:
                    raise ApiError(400, "direction 必须是 next 或 previous")
                mtype = WHEEL_MEDIA_TYPE[direction]
                action = {
                    "type": "media_key",
                    "direction": direction,
                    "carplay_media_type": mtype,
                }
                self._send(200, {
                    "ok": True,
                    "action": action,
                    "message": f"已下发媒体键参数：{direction}",
                })
                return

            if method == "POST" and path == "/api/wheel/shortcut":
                self._require_feature(claims, "wheel_shortcut")
                body = self._read_json()
                key = body.get("key")
                if key not in SHORTCUT_KEYS:
                    raise ApiError(400, "key 必须是 188（微信键）或 189（自定义键）")
                key = int(key)
                action = {
                    "type": "keyevent",
                    "key": key,
                    "name": SHORTCUT_KEYS.get(key),
                }
                self._send(200, {
                    "ok": True,
                    "action": action,
                    "message": f"已下发快捷键参数：{key}",
                })
                return

            if method == "GET" and path == "/api/wheel/config":
                self._send(200, config_payload(get_state()))
                return

            if method == "PUT" and path == "/api/wheel/config":
                self._require_feature(claims, "wheel_media")
                body = self._read_json()
                updates = {}
                for field in ("media_takeover", "forward_enabled", "wechat_forward_enabled", "custom_forward_enabled"):
                    if field in body:
                        updates[field] = bool(body[field])
                for field in ("wechat_target", "custom_target"):
                    if field in body:
                        updates[field] = normalize_target(body[field])
                if not updates:
                    raise ApiError(400, "没有可更新的字段")

                def mutate(state):
                    state["configs"]["wheel"].update(updates)

                new_state = update_state(mutate)
                full_prefs = wheel_prefs(new_state["configs"]["wheel"])
                changed_pref_keys = []
                if "media_takeover" in updates:
                    changed_pref_keys.append("wheel_media_keys_enabled")
                if "forward_enabled" in updates:
                    changed_pref_keys.append("wheel_key_forward_enabled")
                if "wechat_forward_enabled" in updates:
                    changed_pref_keys.append("wheel_wechat_forward_enabled")
                if "wechat_target" in updates:
                    changed_pref_keys.append("wheel_wechat_target")
                if "custom_forward_enabled" in updates:
                    changed_pref_keys.append("wheel_custom_forward_enabled")
                if "custom_target" in updates:
                    changed_pref_keys.append("wheel_custom_target")
                pref_updates = {k: full_prefs[k] for k in changed_pref_keys}
                action = {"type": "apply_prefs", "updates": pref_updates, "restart_required": False}
                self._send(200, config_payload(new_state, updated=list(updates.keys()), action=action))
                return

            # ---- 功能 7：座舱联动 CabinLink ----
            if method == "GET" and path == "/api/cabin/config":
                self._send(200, config_payload(get_state()))
                return

            if method == "PUT" and path == "/api/cabin/config":
                self._require_feature(claims, "cabin_link")
                body = self._read_json()
                updates = {}
                for key in ("open_window_close_ac", "close_window_open_ac", "open_ac_close_windows"):
                    if key in body:
                        updates[key] = bool(body[key])
                if "hold_seconds" in body:
                    hold = body["hold_seconds"]
                    if not isinstance(hold, int) or hold not in CABIN_HOLD_ALLOWED:
                        raise ApiError(400, "hold_seconds 只允许 0/10/15/20/30/45/60")
                    updates["hold_seconds"] = hold
                if not updates:
                    raise ApiError(400, "没有可更新的字段")

                def mutate(state):
                    state["configs"]["cabin"].update(updates)

                new_state = update_state(mutate)
                full_prefs = cabin_prefs(new_state["configs"]["cabin"])
                pref_updates = {}
                if "open_window_close_ac" in updates:
                    pref_updates["cabin_open_window_close_ac"] = full_prefs["cabin_open_window_close_ac"]
                if "close_window_open_ac" in updates:
                    pref_updates["cabin_close_window_open_ac"] = full_prefs["cabin_close_window_open_ac"]
                if "open_ac_close_windows" in updates:
                    pref_updates["cabin_open_ac_close_windows"] = full_prefs["cabin_open_ac_close_windows"]
                if "hold_seconds" in updates:
                    pref_updates["cabin_link_hold_seconds"] = full_prefs["cabin_link_hold_seconds"]
                action = {"type": "apply_prefs", "updates": pref_updates, "restart_required": False}
                self._send(200, config_payload(new_state, updated=list(updates.keys()), action=action))
                return

            # ---- 功能 9：座椅加热 / 转速联动 ----
            if method == "GET" and path == "/api/seat-heat/config":
                self._send(200, config_payload(get_state()))
                return

            if method == "PUT" and path == "/api/seat-heat/config":
                self._require_feature(claims, "seat_heat")
                body = self._read_json()
                updates = {}
                if "engine_heat_enabled" in body:
                    updates["engine_heat_enabled"] = bool(body["engine_heat_enabled"])
                if "engine_heat_level" in body:
                    level = body["engine_heat_level"]
                    if not isinstance(level, int) or isinstance(level, bool):
                        raise ApiError(400, "engine_heat_level 必须是 1~3 的整数")
                    updates["engine_heat_level"] = max(1, min(3, level))
                if not updates:
                    raise ApiError(400, "没有可更新的字段")

                def mutate(state):
                    state["configs"]["seat_heat"].update(updates)

                new_state = update_state(mutate)
                full_prefs = seat_prefs(new_state["configs"]["seat_heat"])
                pref_updates = {}
                if "engine_heat_enabled" in updates:
                    pref_updates["engine_heat_seat_enabled"] = full_prefs["engine_heat_seat_enabled"]
                if "engine_heat_level" in updates:
                    pref_updates["engine_heat_seat_level"] = full_prefs["engine_heat_seat_level"]
                action = {"type": "apply_prefs", "updates": pref_updates, "restart_required": False}
                self._send(200, config_payload(new_state, updated=list(updates.keys()), action=action))
                return

            if method == "POST" and path == "/api/seat-heat/cycle":
                self._require_feature(claims, "seat_heat")
                body = self._read_json()
                force = bool(body.get("force", False))
                state = get_state()
                link = seat_heat_link_summary(state)
                if link["link_enabled"] and not force:
                    if link["outside_temperature"] is None:
                        raise ApiError(409, "尚未获取到室外温度，无法按座椅加热联动条件启动；"
                                            "请先 POST /api/car/outside-temperature，或带 force=true 强制")
                    if link["should_heat"] is not True:
                        raise ApiError(409, link["reason"] + "；如需强制可带 force=true")
                wheel = state["configs"]["wheel"]
                if not wheel.get("custom_forward_enabled") or wheel.get("custom_target") != "seat_heat":
                    raise ApiError(409, "请先把 189 快捷键配置为 seat_heat：PUT /api/wheel/config "
                                        '{"custom_forward_enabled": true, "custom_target": "seat_heat"}')
                action = {"type": "keyevent", "key": 189, "name": "custom", "purpose": "seat_heat_cycle"}
                self._send(200, {
                    "ok": True,
                    "action": action,
                    "seat_heat_link": link,
                    "message": "已下发座椅加热手动档位循环参数（本地注入 189）",
                })
                return

            raise ApiError(404, "接口不存在")
        except ApiError as exc:
            self._send(exc.status, {"ok": False, "error": exc.message})
        except (ValueError, TypeError) as exc:
            self._send(400, {"ok": False, "error": str(exc)})
        except Exception as exc:  # noqa
            self._send(500, {"ok": False, "error": f"服务器内部错误: {type(exc).__name__}: {exc}"})

    def _app_version_info(self):
        info = CONFIG.get("app_version") or {}
        version_name = str(info.get("versionName", info.get("version_name", "")))
        try:
            version_code = int(info.get("versionCode", info.get("version_code", 0)))
        except (TypeError, ValueError):
            version_code = 0
        host = self.headers.get("Host") or "127.0.0.1:%s" % CONFIG["port"]
        scheme = self.headers.get("X-Forwarded-Proto") or "http"
        download_url = info.get("downloadUrl") or info.get("download_url") or f"{scheme}://{host}/api/app/download"
        return {
            "ok": True,
            "packageName": info.get("packageName", "app.pwhs.universalinstaller"),
            "versionName": version_name,
            "versionCode": version_code,
            "downloadUrl": download_url,
            "changelog": info.get("changelog", ""),
            "publishedAt": info.get("publishedAt", info.get("published_at", "")),
        }

    def _app_file_path(self):
        info = CONFIG.get("app_version") or {}
        rel = info.get("file") or ""
        if not rel:
            return None
        path = rel if os.path.isabs(rel) else os.path.normpath(os.path.join(BASE_DIR, rel))
        return path if os.path.isfile(path) else None

    def _handle_app_version(self):
        info = self._app_version_info()
        query = urlparse(self.path).query
        need_update = None
        for part in query.split("&"):
            if part.startswith("versionCode="):
                try:
                    need_update = info["versionCode"] > int(part.split("=", 1)[1])
                except ValueError:
                    pass
        if need_update is not None:
            info["needUpdate"] = need_update
        self._send(200, info)

    def _handle_app_download(self):
        path = self._app_file_path()
        if not path:
            raise ApiError(404, "更新包文件不存在，请检查 config.json 的 app_version.file")
        size = os.path.getsize(path)
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Disposition", 'attachment; filename="update.apk"')
        self.send_header("Content-Length", str(size))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        with open(path, "rb") as f:
            while True:
                chunk = f.read(64 * 1024)
                if not chunk:
                    break
                self.wfile.write(chunk)

    def _handle_auth_policy_update(self):
        # 权限校验：配置了 admin_api_key 时校验 X-Admin-Key；否则登录开关开启时需要有效登录 token；
        # 登录开关关闭且未配置 admin_api_key 时允许直接切换（便于重新开启登录）。
        admin_key = str(CONFIG.get("admin_api_key") or "")
        if admin_key:
            supplied = self.headers.get("X-Admin-Key") or ""
            if not hmac.compare_digest(admin_key, supplied):
                raise ApiError(401, "缺少或错误的 X-Admin-Key")
        elif self._login_required():
            self._auth()
        body = self._read_json()
        if "login_required" not in body:
            raise ApiError(400, "缺少 login_required（true/false）")
        required = bool(body["login_required"])
        CONFIG["login_required"] = required
        save_config()
        self._send(200, {
            "ok": True,
            "login_required": required,
            "features": list(ALL_FEATURES) if not required else [],
            "message": "登录开关已开启" if required else "登录开关已关闭（免登录直接进入功能区）",
        })

    def _handle_login(self):
        body = self._read_json()
        username = str(body.get("username", "")).strip()
        password = str(body.get("password", ""))
        user = next((u for u in CONFIG["users"] if u.get("username") == username), None)
        if not user or not hmac.compare_digest(str(user.get("password", "")), password):
            time.sleep(0.3)
            raise ApiError(401, "用户名或密码错误")
        token, payload = issue_token(username, user.get("features", []))
        self._send(200, {
            "ok": True,
            "token_type": "Bearer",
            "access_token": token,
            "expires_in": CONFIG["token_ttl_seconds"],
            "username": username,
            "features": payload["features"],
        })


def main():
    parser = argparse.ArgumentParser(description="cartools 云端 WebAPI（参数/配置中心）")
    parser.add_argument("--config", default=os.environ.get("CART_API_CONFIG") or DEFAULT_CONFIG)
    args = parser.parse_args()
    load_config(args.config)
    host, port = CONFIG["host"], int(CONFIG["port"])
    server = ThreadingHTTPServer((host, port), Handler)
    print(f"Cartools Cloud WebAPI listening on http://{host}:{port}")
    print("Mode: action-descriptor (no ADB on server; APK executes locally)")
    print("POST /api/login  then use Authorization: Bearer <token>")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nstopped")


if __name__ == "__main__":
    main()