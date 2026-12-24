@echo off
cd /d D:\DownLoad\hms-parent\_run
"D:\Program\jdk17\bin\java.exe" -Xmx1024m -jar "D:\DownLoad\hms-parent\_run\hms-admin-api-run-8079.jar" --server.port=8079 > "D:\DownLoad\hms-parent\_run\api-8079g.log" 2>&1
