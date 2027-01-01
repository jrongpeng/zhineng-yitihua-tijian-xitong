@echo off
cd /d D:\DownLoad\hms-parent
set JAVA_HOME=D:\Program\jdk17
"D:\Program\jdk17\bin\java.exe" -Xmx1024m -jar "D:\DownLoad\hms-parent\hms-admin-api\target\hms-admin-api-1.0.0.jar" > D:\DownLoad\hms-parent\audiometry-api.log 2>&1
