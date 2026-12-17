@echo off
chcp 65001 >nul
title 电脑端控制服务
color 0A

cd /d "%~dp0"

echo.
echo ============================================================
echo    电脑端控制服务
echo ============================================================
echo.

rem 找 Python：先试 py 启动器，再试常见安装路径
set "PY="
where py >nul 2>&1 && set "PY=py -3"
if not defined PY (
  if exist "%LOCALAPPDATA%\Programs\Python\Python312\python.exe" (
    set "PY=%LOCALAPPDATA%\Programs\Python\Python312\python.exe"
  )
)
if not defined PY (
  if exist "%LOCALAPPDATA%\Programs\Python\Python311\python.exe" (
    set "PY=%LOCALAPPDATA%\Programs\Python\Python311\python.exe"
  )
)
if not defined PY (
  where python >nul 2>&1 && set "PY=python"
)

if not defined PY (
  echo   [!!] 没找到 Python。
  echo.
  echo   请先安装 Python 3：https://www.python.org/downloads/
  echo   安装时务必勾选 "Add Python to PATH"。
  echo.
  pause
  exit /b 1
)

if not exist "pc_agent.py" (
  echo   [!!] 找不到 pc_agent.py
  echo        请确认这个 bat 和 pc_agent.py 在同一个文件夹里。
  echo.
  pause
  exit /b 1
)

if not exist "act_layer.py" (
  echo   [!!] 找不到 act_layer.py
  echo        pc_agent.py 需要它才能工作，两个文件必须放一起。
  echo.
  pause
  exit /b 1
)

echo   正在启动……启动后这个窗口不能关。
echo   窗口里会显示【候选 IP】和【token】，把它们填到手机里。
echo.
echo ------------------------------------------------------------
echo.

%PY% pc_agent.py

echo.
echo ------------------------------------------------------------
echo   服务已停止。按任意键关闭。
pause >nul
