@echo off
setlocal
:loop
"D:\Program\jdk17\bin\java.exe" -Xmx1024m -jar "D:\DownLoad\hms-parent\hms-admin-api\target\hms-admin-api-1.0.0.jar" --server.port=8079 >> "D:\DownLoad\hms-parent\admin-run8079.log" 2>&1
timeout /t 5 /nobreak > nul
goto loop
