-- 注意：下面账号口令为占位符，请替换为你自己的强口令后再执行；应用侧用环境变量 HMS_DB_PASSWORD 提供同一口令。
-- 本地开发环境初始化脚本：通过 mysqld --init-file 在首次启动时执行，创建应用专用账号与库。
-- 仅用于本地测试，请勿在生产环境使用。
CREATE DATABASE IF NOT EXISTS hms DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'hms'@'%' IDENTIFIED BY 'CHANGE_ME_StrongPwd';
CREATE USER IF NOT EXISTS 'hms'@'localhost' IDENTIFIED BY 'CHANGE_ME_StrongPwd';
GRANT ALL PRIVILEGES ON hms.* TO 'hms'@'%';
GRANT ALL PRIVILEGES ON hms.* TO 'hms'@'localhost';
FLUSH PRIVILEGES;
