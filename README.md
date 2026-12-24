# 指令终端

![手表画面](preview.png)

在 iPhone 或 Mac 的网页上写一条指令，OPPO Watch X3 Mini 会震动、亮屏，显示一朵像素花和 - Click to Receive -；点一下，满屏乱码逐字变成正文。

## 装到手表（只做一次）
1. 手表：设置 → 关于手表 → 连点版本号 7 次；在开发者选项里打开 ADB 调试和 Wi-Fi 调试，记下显示的 IP。
2. Mac 和手表连同一个 Wi-Fi，在终端运行：`bash watch/install.sh 手表IP`
3. 用 iPhone 相机扫手表上的二维码。

## 使用
- 原样下达：写什么，手表就显示什么。
- 让 LLM 写：LLM 把你写的事改写成“致... 某某者，……”格式的指令；输入框空着时由它决定。先点右上角滑杆图标填接口。
- Mac：在 iPhone 页面点复制图标，拿到 Mac 上打开；Safari 菜单 文件 → 添加到程序坞。⌘回车 原样下达，⇧⌘回车 让 LLM 写。
- 手表待机时：点一下重看上一条，长按调出二维码。

## 怎么连起来的
iPhone、Mac、手表三端都连着 ntfy.sh 上的同一个频道，任何一端发的消息，另外两端都收得到，所以三端的记录和“已送达 / 已看”是同步的；不要求在同一个 Wi-Fi，各自能上网就行。消息在网页和手表两端用 AES-GCM 加密，密钥只在二维码里，中转服务只看得到密文；手表不在线时消息保留 12 小时。
LLM 由手表直接调用，API Key 存在手表上。拿到配对链接的人可以给手表发指令，不要外传。

## 编译
`ANDROID_HOME=... watch/build.sh`（需要 build-tools 36.0.0 和 android-30 平台）。sign.jks 是签名文件，以后更新要用同一个，不要公开，仓库里已忽略。没有 sign.jks 时 build.sh 会新建一个，换了签名要先在手表上卸载旧版再装。
像素字体是 Fusion Pixel 12px（OFL）。二维码生成用的是 Project Nayuki 的 QR Code generator（MIT）。
