#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
车机匣本地 WebAPI（Python 标准库实现，无第三方依赖）

功能：
  - 登录鉴权（HMAC-SHA256 Token，可注销/过期）
  - 通过 ADB 真实控制车机：方向盘媒体键广播、快捷键 188/189 注入
  - 读写车机匣 SharedPreferences（需要车机 root / su），支持功能 6/7/9 的配置开关

运行：
  python server.py --config config.json
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import threading
import time
import uuid
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DEFAULT_CONFIG = os.path.join(BASE_DIR, "config.json")

# ---------------------------------------------------------------------------
# 配置
# ---------------------------------------------------------------------------

CONFIG = {}


def load_config(path):
    global CONFIG
    with open(path, "r", encoding="utf-8") as f:
        CONFIG = json.load(f)
    CONFIG.setdefault("app_version", {})
    CONFIG.setdefault("host", "0.0.0.0")
    CONFIG.setdefault("port", 8090)
    CONFIG.setdefault("token_ttl_seconds", 8 * 3600)
    CONFIG.setdefault("adb_path", "adb")
    CONFIG.setdefault("adb_serial", "")
    CONFIG.setdefault("cartools_package", "com.example.cartools")
    CONFIG.setdefault("cartools_prefs", "cartools.xml")
    CONFIG.setdefault("users", [])


# ---------------------------------------------------------------------------
# Token（简化 JWT：HS256）
# ---------------------------------------------------------------------------

REVOKED_JTIS = set()
REVOKED_LOCK = threading.Lock()

# ---------------------------------------------------------------------------
# 本地运行状态（室外温度 + 座椅加热温度联动）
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


def _load_state_locked():
    global _STATE
    if _STATE is not None:
        return _STATE
    state = {
        "outside_temperature": None,
        "outside_temperature_at": 0,
        "seat_heat_link": _default_link(),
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


def state_lock():
    return STATE_LOCK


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


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(text: str) -> bytes:
    pad = "=" * (-len(text) % 4)
    return base64.urlsafe_b64decode(text + pad)


def issue_token(username: str, features):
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


# ---------------------------------------------------------------------------
# ADB 控制层
# ---------------------------------------------------------------------------

class AdbError(RuntimeError):
    pass


class Adb:
    def __init__(self):
        self.path = os.environ.get("ADB_PATH") or CONFIG.get("adb_path") or "adb"
        self.serial = os.environ.get("ADB_SERIAL") or CONFIG.get("adb_serial") or ""

    def _base(self):
        cmd = [self.path]
        if self.serial:
            cmd += ["-s", self.serial]
        return cmd

    def run(self, args, timeout=15, check=True):
        try:
            proc = subprocess.run(
                self._base() + args,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=timeout,
            )
        except FileNotFoundError:
            raise AdbError(f"ADB 可执行文件不存在: {self.path}")
        except subprocess.TimeoutExpired:
            raise AdbError(f"ADB 命令超时: {' '.join(args)}")
        out = proc.stdout.decode("utf-8", "replace").strip()
        err = proc.stderr.decode("utf-8", "replace").strip()
        if check and proc.returncode != 0:
            raise AdbError(err or out or f"ADB 返回码 {proc.returncode}")
        return out, err, proc.returncode

    def shell(self, command, timeout=15, check=True, root=False):
        if root:
            # 通过 su 0 执行，命令整体交给远端 sh -c
            wrapped = "su 0 sh -c " + sh_quote(command)
            return self.run(["shell", wrapped], timeout=timeout, check=check)
        return self.run(["shell", command], timeout=timeout, check=check)

    def device_state(self):
        try:
            out, _, _ = self.run(["get-state"], timeout=6)
            return out.strip()
        except AdbError:
            return "offline"

    def has_root(self):
        try:
            out, _, code = self.shell("id", check=False, timeout=6, root=True)
            return code == 0 and "uid=0" in out
        except AdbError:
            return False

    def package_installed(self, package):
        try:
            out, _, code = self.shell(f"pm path {sh_quote(package)}", check=False)
            return code == 0 and "package:" in out
        except AdbError:
            return False


def sh_quote(text: str) -> str:
    return "'" + str(text).replace("'", "'\"'\"'") + "'"


# ---------------------------------------------------------------------------
# 车机匣 SharedPreferences 读写（root）
# ---------------------------------------------------------------------------

PREFS_KEYS = {
    # 功能 6
    "wheel_media_keys_enabled": ("bool", False),
    "wheel_key_forward_enabled": ("bool", False),
    "wheel_wechat_forward_enabled": ("bool", False),
    "wheel_wechat_target": ("string", ""),
    "wheel_custom_forward_enabled": ("bool", False),
    "wheel_custom_target": ("string", ""),
    # 功能 7
    "cabin_open_window_close_ac": ("bool", True),
    "cabin_close_window_open_ac": ("bool", True),
    "cabin_open_ac_close_windows": ("bool", True),
    "cabin_link_hold_seconds": ("int", 30),
    # 功能 9
    "engine_heat_seat_enabled": ("bool", False),
    "engine_heat_seat_level": ("int", 1),
}


class CartoolsPrefs:
    def __init__(self, adb: Adb):
        self.adb = adb
        self.package = CONFIG["cartools_package"]
        self.file_name = CONFIG["cartools_prefs"]

    @property
    def path(self):
        return f"/data/data/{self.package}/shared_prefs/{self.file_name}"

    def _require_device(self):
        if self.adb.device_state() != "device":
            raise AdbError("未检测到已连接的车机设备（adb get-state 不是 device）")
        if not self.adb.package_installed(self.package):
            raise AdbError(f"车机上未安装 {self.package}")
        if not self.adb.has_root():
            raise AdbError("车机未取得 root/su 权限，无法读写车机匣配置")

    def load(self):
        self._require_device()
        out, _, _ = self.adb.shell(f"cat {sh_quote(self.path)}", root=True, check=False)
        values = {k: default for k, (_, default) in PREFS_KEYS.items()}
        if not out.strip():
            return values, {}
        root_el = ET.fromstring(out)
        for child in root_el:
            name = child.attrib.get("name")
            if name is None:
                continue
            tag = child.tag
            text = child.text or ""
            if tag == "boolean":
                values[name] = text.lower() == "true"
            elif tag == "int":
                try:
                    values[name] = int(text)
                except ValueError:
                    pass
            elif tag == "long":
                try:
                    values[name] = int(text)
                except ValueError:
                    pass
            elif tag == "string":
                values[name] = text
        return values, out

    def save(self, updates: dict):
        """更新 cartools.xml（只保留原有节点并更新/新增），需要 root。"""
        self._require_device()
        current, xml_text = self.load()
        if xml_text.strip():
            root_el = ET.fromstring(xml_text)
        else:
            root_el = ET.Element("map")

        by_name = {c.attrib.get("name"): c for c in root_el}
        for key, value in updates.items():
            kind, _ = PREFS_KEYS[key]
            node = by_name.get(key)
            if node is None:
                node = ET.SubElement(root_el, kind, {"name": key})
                by_name[key] = node
            if kind == "bool":
                node.tag = "boolean"
                node.text = "true" if bool(value) else "false"
            elif kind == "int":
                node.tag = "int"
                node.text = str(int(value))
            else:
                node.tag = "string"
                node.text = str(value)

        xml_body = '<?xml version=\'1.0\' encoding=\'utf-8\' standalone=\'yes\' ?>\n' + ET.tostring(
            root_el, encoding="unicode"
        )
        tmp_local = os.path.join(BASE_DIR, ".cartools_prefs.tmp.xml")
        with open(tmp_local, "w", encoding="utf-8", newline="\n") as f:
            f.write(xml_body)

        tmp_remote = f"/data/local/tmp/cartools_prefs_{uuid.uuid4().hex}.xml"
        try:
            out, err, code = self.adb.run(["push", tmp_local, tmp_remote])
            if code != 0:
                raise AdbError(err or out or "推送配置文件失败")
            uidgid, _, _ = self.adb.shell(f"stat -c %u:%g {sh_quote(self.path)}", root=True, check=False)
            uidgid = uidgid.strip() or "0:0"
            dir_path = os.path.dirname(self.path)
            cmd = (
                f"mkdir -p {sh_quote(dir_path)} && "
                f"cp {sh_quote(tmp_remote)} {sh_quote(self.path)} && "
                f"chown {uidgid} {sh_quote(self.path)} && "
                f"chmod 660 {sh_quote(self.path)} && "
                f"restorecon {sh_quote(self.path)} 2>/dev/null; "
                f"rm -f {sh_quote(tmp_remote)}"
            )
            self.adb.shell(cmd, root=True)
        finally:
            try:
                os.remove(tmp_local)
            except OSError:
                pass
        return self.load()[0]


# ---------------------------------------------------------------------------
# 业务逻辑
# ---------------------------------------------------------------------------

WHEEL_MEDIA_ACTION = "com.ts.cockpit.carplay.action.media"
WHEEL_MEDIA_TYPE = {"next": 3, "previous": 4}
SHORTCUT_KEYS = {188: "wechat", 189: "custom"}
DEBOUNCE_SECONDS = 0.8
_LAST_KEY_TS = {}
_KEY_LOCK = threading.Lock()

CABIN_HOLD_ALLOWED = {0, 10, 15, 20, 30, 45, 60}


def adb_device_info(adb: Adb):
    state = adb.device_state()
    info = {"adb_path": adb.path, "serial": adb.serial or "(default)", "state": state}
    if state != "device":
        return info
    try:
        model, _, _ = adb.shell("getprop ro.product.model", check=False)
        release, _, _ = adb.shell("getprop ro.build.version.release", check=False)
        info.update({"model": model.strip(), "android": release.strip()})
        info["root"] = adb.has_root()
        info["cartools_installed"] = adb.package_installed(CONFIG["cartools_package"])
        enabled, _, _ = adb.shell("settings get secure enabled_accessibility_services", check=False)
        info["accessibility_services"] = enabled.strip()
    except AdbError as exc:
        info["probe_error"] = str(exc)
    return info


def trigger_wheel_media(adb: Adb, direction: str):
    mtype = WHEEL_MEDIA_TYPE[direction]
    cmd = (
        f"am broadcast -a {WHEEL_MEDIA_ACTION} "
        f"--ei carplay_media_type {mtype} -p {CONFIG['cartools_package']}"
    )
    out, err, _ = adb.shell(cmd)
    return {"direction": direction, "carplay_media_type": mtype, "command": cmd, "output": out or err}


def send_shortcut_key(adb: Adb, key: int):
    now = time.monotonic()
    with _KEY_LOCK:
        last = _LAST_KEY_TS.get(key, 0.0)
        if now - last < DEBOUNCE_SECONDS:
            raise PermissionError(f"按键 {key} 触发过于频繁（{DEBOUNCE_SECONDS}s 去抖）")
        _LAST_KEY_TS[key] = now
    cmd = f"input keyevent {key}"
    out, err, _ = adb.shell(cmd)
    return {"key": key, "name": SHORTCUT_KEYS.get(key), "command": cmd, "output": out or err}


def feature_keys_from_prefs(prefs):
    return {
        "wheel": {
            "media_takeover": not bool(prefs.get("wheel_media_keys_enabled", False)),
            "forward_enabled": bool(prefs.get("wheel_key_forward_enabled", False)),
            "wechat_forward_enabled": bool(prefs.get("wheel_wechat_forward_enabled", False)),
            "wechat_target": prefs.get("wheel_wechat_target", ""),
            "custom_forward_enabled": bool(prefs.get("wheel_custom_forward_enabled", False)),
            "custom_target": prefs.get("wheel_custom_target", ""),
        },
        "cabin": {
            "open_window_close_ac": bool(prefs.get("cabin_open_window_close_ac", True)),
            "close_window_open_ac": bool(prefs.get("cabin_close_window_open_ac", True)),
            "open_ac_close_windows": bool(prefs.get("cabin_open_ac_close_windows", True)),
            "hold_seconds": int(prefs.get("cabin_link_hold_seconds", 30)),
        },
        "seat_heat": {
            "engine_heat_enabled": bool(prefs.get("engine_heat_seat_enabled", False)),
            "engine_heat_level": int(prefs.get("engine_heat_seat_level", 1)),
        },
    }


def prefs_response(prefs_values):
    return {
        "prefs": prefs_values,
        "features": feature_keys_from_prefs(prefs_values),
        "seat_heat_link": seat_heat_link_summary(),
        "restart_required": True,
        "note": "配置已写入 cartools.xml；车机匣进程若已在运行，需要重启应用后生效",
    }


# ---------------------------------------------------------------------------
# HTTP 服务
# ---------------------------------------------------------------------------

class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status
        self.message = message


class Handler(BaseHTTPRequestHandler):
    server_version = "CartoolsLocalAPI/1.0"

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
        if length <= 0:
            return {}
        if length > 1024 * 1024:
            raise ApiError(413, "请求体过大")
        raw = self.rfile.read(length)
        try:
            data = json.loads(raw.decode("utf-8"))
        except Exception:
            raise ApiError(400, "请求体不是合法 JSON")
        if not isinstance(data, dict):
            raise ApiError(400, "JSON 顶层必须是对象")
        return data

    def _auth(self):
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            raise ApiError(401, "缺少 Bearer Token，请先 POST /api/login")
        payload = verify_token(header[7:].strip())
        if not payload:
            raise ApiError(401, "Token 无效、已过期或已注销")
        return payload

    # ---- routes ----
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
                self._send(200, {"ok": True, "service": "cartools-local-webapi", "time": int(time.time())})
                return

            if method == "POST" and path == "/api/login":
                self._handle_login()
                return

            if method == "GET" and path == "/api/app/version":
                self._handle_app_version()
                return

            if method == "GET" and path == "/api/app/download":
                self._handle_app_download()
                return

            claims = self._auth()
            adb = Adb()

            if method == "POST" and path == "/api/logout":
                with REVOKED_LOCK:
                    REVOKED_JTIS.add(claims.get("jti"))
                self._send(200, {"ok": True, "message": "已注销"})
                return

            if method == "GET" and path == "/api/me":
                self._send(200, {"ok": True, "username": claims["sub"], "features": claims.get("features", []),
                                "expires_at": claims["exp"]})
                return

            if method == "GET" and path == "/api/device/status":
                self._send(200, {"ok": True, "device": adb_device_info(adb)})
                return

            # ---- 室外温度（腾讯车联 OutsideTemperatureModel.getOutsideTemperature）----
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

                update_state(mutate)
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary()})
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

                update_state(mutate)
                self._send(200, {"ok": True, "seat_heat_link": seat_heat_link_summary()})
                return

            # ---- 功能 6：方向盘媒体键 / 快捷键转发 ----
            if method == "POST" and path == "/api/wheel/media":
                body = self._read_json()
                direction = body.get("direction")
                if direction not in WHEEL_MEDIA_TYPE:
                    raise ApiError(400, "direction 必须是 next 或 previous")
                self._send(200, {"ok": True, "result": trigger_wheel_media(adb, direction)})
                return

            if method == "POST" and path == "/api/wheel/shortcut":
                body = self._read_json()
                key = body.get("key")
                if key not in SHORTCUT_KEYS:
                    raise ApiError(400, "key 必须是 188（微信键）或 189（自定义键）")
                result = send_shortcut_key(adb, int(key))
                self._send(200, {"ok": True, "result": result})
                return

            if method == "GET" and path == "/api/wheel/config":
                prefs = CartoolsPrefs(adb)
                values, _ = prefs.load()
                self._send(200, {"ok": True, **prefs_response(values)})
                return

            if method == "PUT" and path == "/api/wheel/config":
                body = self._read_json()
                updates = {}
                if "media_takeover" in body:
                    updates["wheel_media_keys_enabled"] = not bool(body["media_takeover"])
                if "forward_enabled" in body:
                    updates["wheel_key_forward_enabled"] = bool(body["forward_enabled"])
                if "wechat_forward_enabled" in body:
                    updates["wheel_wechat_forward_enabled"] = bool(body["wechat_forward_enabled"])
                if "wechat_target" in body:
                    updates["wheel_wechat_target"] = normalize_target(body["wechat_target"])
                if "custom_forward_enabled" in body:
                    updates["wheel_custom_forward_enabled"] = bool(body["custom_forward_enabled"])
                if "custom_target" in body:
                    updates["wheel_custom_target"] = normalize_target(body["custom_target"])
                if not updates:
                    raise ApiError(400, "没有可更新的字段")
                values = CartoolsPrefs(adb).save(updates)
                self._send(200, {"ok": True, "updated": list(updates.keys()), **prefs_response(values)})
                return

            # ---- 功能 7：座舱联动 CabinLink ----
            if method == "GET" and path == "/api/cabin/config":
                values, _ = CartoolsPrefs(adb).load()
                self._send(200, {"ok": True, **prefs_response(values)})
                return

            if method == "PUT" and path == "/api/cabin/config":
                body = self._read_json()
                updates = {}
                for k in ("open_window_close_ac", "close_window_open_ac", "open_ac_close_windows"):
                    if k in body:
                        updates["cabin_" + k] = bool(body[k])
                if "hold_seconds" in body:
                    hold = body["hold_seconds"]
                    if not isinstance(hold, int) or hold not in CABIN_HOLD_ALLOWED:
                        raise ApiError(400, "hold_seconds 只允许 0/10/15/20/30/45/60")
                    updates["cabin_link_hold_seconds"] = hold
                if not updates:
                    raise ApiError(400, "没有可更新的字段")
                values = CartoolsPrefs(adb).save(updates)
                self._send(200, {"ok": True, "updated": list(updates.keys()), **prefs_response(values)})
                return

            # ---- 功能 9：座椅加热 / 转速联动 ----
            if method == "GET" and path == "/api/seat-heat/config":
                values, _ = CartoolsPrefs(adb).load()
                self._send(200, {"ok": True, **prefs_response(values)})
                return

            if method == "PUT" and path == "/api/seat-heat/config":
                body = self._read_json()
                updates = {}
                if "engine_heat_enabled" in body:
                    updates["engine_heat_seat_enabled"] = bool(body["engine_heat_enabled"])
                if "engine_heat_level" in body:
                    level = body["engine_heat_level"]
                    if not isinstance(level, int):
                        raise ApiError(400, "engine_heat_level 必须是 1~3 的整数")
                    updates["engine_heat_seat_level"] = max(1, min(3, level))
                if not updates:
                    raise ApiError(400, "没有可更新的字段")
                values = CartoolsPrefs(adb).save(updates)
                self._send(200, {"ok": True, "updated": list(updates.keys()), **prefs_response(values)})
                return

            if method == "POST" and path == "/api/seat-heat/cycle":
                body = self._read_json()
                force = bool(body.get("force", False))
                link = seat_heat_link_summary()
                if link["link_enabled"] and not force:
                    if link["outside_temperature"] is None:
                        raise ApiError(409, "尚未获取到室外温度，无法按座椅加热联动条件启动；"
                                            "请先 POST /api/car/outside-temperature，或带 force=true 强制")
                    if link["should_heat"] is not True:
                        raise ApiError(409, link["reason"] + "；如需强制可带 force=true")
                # 手动档位循环由车机匣的 189 快捷键触发；先确认 189 已指向 seat_heat
                values, _ = CartoolsPrefs(adb).load()
                if not values.get("wheel_custom_forward_enabled") or values.get("wheel_custom_target") != "seat_heat":
                    raise ApiError(409, "请先把 189 快捷键配置为 seat_heat：PUT /api/wheel/config "
                                        '{"custom_forward_enabled": true, "custom_target": "seat_heat"}')
                result = send_shortcut_key(adb, 189)
                self._send(200, {"ok": True, "result": result, "seat_heat_link": link})
                return

            raise ApiError(404, "接口不存在")
        except ApiError as exc:
            self._send(exc.status, {"ok": False, "error": exc.message})
        except AdbError as exc:
            self._send(502, {"ok": False, "error": f"ADB/设备错误: {exc}"})
        except PermissionError as exc:
            self._send(429, {"ok": False, "error": str(exc)})
        except ValueError as exc:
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
        # 支持 ?versionCode=xxxx 做兼容性查询，返回 needUpdate 方便客户端直接展示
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

    def _handle_login(self):
        body = self._read_json()
        username = str(body.get("username", "")).strip()
        password = str(body.get("password", ""))
        user = next((u for u in CONFIG["users"] if u.get("username") == username), None)
        if not user or not hmac.compare_digest(str(user.get("password", "")), password):
            # 简单延时，降低暴力尝试速度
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


def normalize_target(value):
    value = str(value).strip()
    if value == "rvc":
        return "rvc_float"
    if value == "netease":
        return "netease"
    return value


def main():
    parser = argparse.ArgumentParser(description="车机匣本地 WebAPI")
    parser.add_argument("--config", default=os.environ.get("CART_API_CONFIG") or DEFAULT_CONFIG)
    args = parser.parse_args()
    load_config(args.config)
    host, port = CONFIG["host"], int(CONFIG["port"])
    server = ThreadingHTTPServer((host, port), Handler)
    print(f"Cartools Local WebAPI listening on http://{host}:{port}")
    print("POST /api/login  then use Authorization: Bearer <token>")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nstopped")


if __name__ == "__main__":
    main()