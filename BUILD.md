# 构建

需要 JDK 17+ 和 Android SDK：

- build-tools（任意较新版本）
- platforms/android-36

```sh
./build.sh
```

输出：`build/doubaoime.apk`

可选环境变量：

```sh
export ANDROID_HOME=/path/to/android-sdk
export BUILD_TOOLS=36.0.0
export JAVA_HOME=/path/to/jdk
```

发布签名：

```sh
export KEYSTORE=/path/to/release.jks
export KEYSTORE_PASS=...
export KEY_ALIAS=...
export KEY_PASS=...
./build.sh
```

未设置签名变量时，脚本会在 `~/.android/doubaoime-debug.keystore` 生成本地调试签名。构建前会清空本目录下的 `build/`。

只生成供签名 Action 使用的未签名 APK：

```sh
SKIP_SIGNING=1 ./build.sh
```

输出：`build/unsigned/doubaoime-unsigned.apk`

## 目录

| 路径 | 内容 |
|---|---|
| `src/` | 豆包 Hook、HyperOS 玻璃实现和设置页 |
| `resources/META-INF/xposed/` | LSPosed 入口与作用域 |
| `lib/` | 官方 libxposed service |
| `stubs/` | 仅编译期使用的 libxposed API |
| `res/` | 图标与字符串 |
