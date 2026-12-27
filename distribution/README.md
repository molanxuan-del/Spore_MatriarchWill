# Windows x64 发行 · 0.2.0 / B3.1

正式清单为 30 项工具（24 个 Java 桥接、6 个 Node 私有工具）和 112 项 COMMON 治理配置。

在项目根使用 Node >=22.19 和 Windows PowerShell。先按 agent 说明安装生产依赖，使用可信的 Mod JAR 和官方 Node x64 ZIP。指定一个新的输出目录。

```
node distribution/build.mjs --mod-jar <jar> --node-zip <zip> --out <目录> --version 0.2.0-B3.1
node distribution/check.mjs --zip <目录>/Spore-MatriarchWill-0.2.0-B3.1-Windows-x64.zip
node distribution/launch.mjs --check-only --config distribution/config.example.json
node distribution/launch.mjs --world <存档> --mode mock
```

便携包只带运行所需的依赖，省去 TypeScript 声明和源码映射。校验同时核对 JAR、Agent 和工作树的共享清单字节及 Pi 版本。便携包自检会加载 Pi 并编译 30 个工具的参数校验器。私有图像目录仍被排除，仅为 Pi 保留其依赖内的 `providers/images/register-builtins.js` 启动模块。省略 --node-zip 时生成轻量源包，调用系统 Node，需在解压后的 agent 目录执行 npm install --omit=dev。保留输出目录里的工作副本用于复核，只分发 ZIP 与旁边的 SHA256SUMS.txt。校验需要配套散列和同版启动器，只对可信构建执行。散列检查完整性，不能鉴别发布者。敏感模式检查覆盖可读文本，二进制仅校验散列。自检不发请求，真实运行还需要存档、有效密钥和开局授权。vision.enabled 默认为 false。