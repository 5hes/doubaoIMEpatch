# 豆包液态输入 HyperOS

从 MOS 液态输入精简出的独立版本，仅用于 **HyperOS + 豆包输入法**。

## 保留的功能

- 使用 HyperOS 系统液态玻璃
- 窗口模糊透传不可用时回退到普通背景模糊
- iOS 风格按键配色、键盘圆角和按键圆角
- 豆包候选词间距、字号和笔画适配
- 可选读取已安装微信输入法的 WE 英文字体
- 左上角小米 Logo
- 拼音行圆角避让和玻璃边缘高光

## 已移除

- 微信输入法目标与全部微信界面分支
- 荣耀液态玻璃、振感、导航栏语音键
- ColorOS/OPPO 区域模糊和 OPPO Logo
- 桌面搜索铺满、MagicOS 专用参数
- 调试脚本、截图和 adb 调试属性入口

## 安装

1. 安装 APK。
2. 在 LSPosed 中启用「豆包液态输入 HyperOS」。
3. 作用域只勾选 `com.bytedance.android.doubaoime`。
4. 打开模块设置页，确认状态为已连接，然后点「重启豆包输入法」。
5. 在输入框中唤出键盘查看效果。

NPatch 修补方式与原项目相同，但只能修补豆包输入法。

## 系统要求

- HyperOS 4（Android 14 及以上）
- LSPosed API 101+，或支持 libxposed 的 NPatch
- 豆包输入法 `com.bytedance.android.doubaoime`

不同机型、HyperOS 版本和豆包版本可能改变界面类名或系统隐藏接口。玻璃透传失败时会自动使用普通模糊，但具体视觉效果仍可能不同。

## 隐私

模块没有声明联网权限，没有网络请求、遥测或上传逻辑。可选字体从本机已安装的微信输入法读取并以 Base64 保存在模块私有配置中，不会发送到网络。

## 构建

见 [BUILD.md](BUILD.md)。

## GitHub Actions 发布

工作流位于 `.github/workflows/release.yml`。推送形如 `v1.0.0` 的标签时，会自动构建、签名并上传 APK 到对应的 GitHub Release；也可以在 Actions 页面手动运行并输入标签。

构建流程使用现成 Action：

- `actions/setup-java` 安装 JDK
- `android-actions/setup-android` 安装 Android SDK 和 Build Tools
- `r0adkll/sign-android-release` 处理发布签名
- `actions/upload-artifact` 保存工作流产物
- `softprops/action-gh-release` 创建或更新 Release

发布前需要在仓库的 **Settings → Secrets and variables → Actions** 中配置：

| Secret | 内容 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | 发布 keystore/JKS 文件的 Base64 内容 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码 |
| `ANDROID_KEY_ALIAS` | 签名密钥别名 |
| `ANDROID_KEY_PASSWORD` | 签名密钥密码 |

生成 Base64 内容：

```sh
base64 < release.jks | tr -d '\n'
```

签名密钥必须长期保持一致，否则 Android 会拒绝覆盖安装新版本。

## 许可证

Apache License 2.0。第三方代码说明见 [NOTICE](NOTICE)。
