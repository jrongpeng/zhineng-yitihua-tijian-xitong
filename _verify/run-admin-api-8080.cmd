@echo off
:loop
"D:\Program\jdk17\bin\java.exe" -jar "D:\DownLoad\hms-parent\hms-admin-api\target\hms-admin-api-1.0.0.jar" --server.port=8080 >> "D:\DownLoad\hms-parent\boot-service.log" 2>&1
timeout /t 5 /nobreak > nul
goto loop
