# 优惠券秒杀与热点活动前端

Vue 3、Pinia、Vue Router、Element Plus，统一使用 pnpm 和根目录 pnpm-lock.yaml。

开发：pnpm install --frozen-lockfile，然后 pnpm dev，访问 http://localhost:5173。后端默认 http://localhost:8085；开发代理转发 /api 和 /imgs/uploads。

生产构建：pnpm build。dist 由静态服务器托管，业务 API 与上传图片分别反向代理至后端的 / 和 /imgs/uploads/。public/imgs 保存随项目发布的静态图片，用户上传内容由后端独立保存。

页面包括商铺与活动、抢券结果、我的订单、FIFO 候补、消息中心、活动维护、对账与链路运维。写入维护功能使用后端显式账号白名单。验证码和会员等级用于开发演示。

验证命令、模块职责和配置模板见[项目首页](../README.md)、[项目结构](../docs/project-structure.md)和[登录与图片说明](../docs/user-and-media.md)。
