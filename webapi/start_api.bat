@echo off
rem 启动车机匣本地 WebAPI（默认 0.0.0.0:8090，账号见 config.json）
cd /d "%~dp0"
python server.py
pause