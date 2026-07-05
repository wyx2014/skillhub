-- 插入测试用户 admin/123456
INSERT INTO `users` (`id`, `username`, `password_hash`, `role`, `created_at`, `updated_at`)
VALUES ('1', 'admin', '123456', 'admin', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000)
ON DUPLICATE KEY UPDATE `password_hash` = VALUES(`password_hash`);
