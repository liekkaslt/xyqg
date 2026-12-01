# 登录、图片与前端资源

## 登录与退出

验证码登录使用 Redis Hash 保存登录态，前端通过 Authorization 传入令牌。开发演示会通过验证码接口返回验证码，尚未接入真实短信供应商。

POST /user/logout 删除当前令牌对应的 Redis 登录态。只有服务端撤销成功，页面才清空本地令牌和个人资料；Redis 暂时不可用时保留失败提示和重试入口。当前会话返回 401 时清理前端凭据，旧会话的迟到响应则被忽略，避免覆盖或退出后来登录的账号。

商铺读取保持公开；新增和修改商铺使用 activity.cache.manager-user-ids 的维护账号白名单，与活动维护使用同一份账号配置。

## 上传与删除

- POST /upload/blog：登录后上传 file 字段中的 PNG、JPEG 或 GIF，单文件不超过 10MB、首帧不超过 1600 万像素。
- DELETE /upload/blog/delete?name=...：只允许删除当前用户拥有的服务器生成路径，可重复删除同一张已不存在的图片。
- GET /imgs/uploads/...：公开读取已上传的笔记图片，不刷新登录令牌。

服务器检查图片内容，并生成 /uploads/用户ID/随机UUID.扩展名。原始文件名不参与目标路径。绝对路径、目录穿越、非预期路径和符号链接会被拒绝。

默认存储目录为进程工作目录下的 .local/uploads，可通过 XYQG_UPLOAD_DIRECTORY 或 xyqg.upload.directory 修改。目录位于代码资源之外，不再依赖旧 D 盘 Nginx 路径。历史演示图片保留在前端 public/imgs；无所属用户信息的旧任意路径不开放删除。

## 开发与生产图片路径

随仓库发布的图片统一保存在 xyqg-vue3/public/imgs，生产构建复制到 dist/imgs。imageUrl 统一处理默认头像、历史数据库图片路径、上传图片和 HTTP 图片。

Vite 开发代理将 /api 转发至后端并去掉此前缀，将 /imgs/uploads 保持原路径转发后端。生产静态服务器也需配置这两个代理。例如 Nginx：

```nginx
location /api/ {
    proxy_pass http://127.0.0.1:8085/;
}
location /imgs/uploads/ {
    proxy_pass http://127.0.0.1:8085;
}
```

服务端与 Nginx 分机部署时替换后端地址。消息流 SSE 的超时和缓冲配置另见 reminders.md。

笔记标题和正文按文本展示，保留换行，不把用户输入作为 HTML 执行。
