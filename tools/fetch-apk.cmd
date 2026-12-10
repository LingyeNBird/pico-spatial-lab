@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0fetch-apk.ps1" %*
