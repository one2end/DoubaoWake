# 本地测试签名（不随源码压缩包分发）

`doubowake-release.jks` 是交付 APK 所用的本地测试签名：

- alias：`doubowake`
- store/key password：`doubowake2026`
- 算法：RSA 2048，SHA256withRSA，有效期 10000 天
- 证书 SHA-256：`60c43de0b5d156f556b274b3b12eb1fa702fb3f6c844d8e693788b0fafb9c573`

它的作用只是让交付的 release/debug APK 可以互相覆盖安装，**不是生产发布密钥**。公开分发或上架前请替换为你自己的私钥，并妥善保管。

源码压缩包有意不包含 `.jks`。在没有该文件的环境运行 `build.ps1` 时，脚本会生成一把新密钥；新密钥签出的 APK 不能覆盖安装已交付的版本，需先卸载旧版本，或使用同一把密钥签名。
