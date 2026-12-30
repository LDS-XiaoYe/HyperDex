# HyperDex

部分应用加入 LSPosed 作用域后，会出现首次启动正常、后续启动明显变慢的现象。一个常见原因是 LSPosed 未将系统生成的预编译产物纳入索引，导致应用启动时将其清理。

HyperDex 是一个 KernelSU 模块，用于将有效的预编译产物登记到 LSPosed 的编译索引中。

## 安装与配置

* **环境要求**：Android 15 及以上、KernelSU、LSPosed。如需使用自动重试功能，还需安装 Zygisk Next
* **安装方式**：在 KernelSU 中刷入模块 ZIP 包，重启后生效

模块默认仅处理抖音。如需添加其他应用，请使用 Root 权限编辑 `/data/adb/odex_index/packages.txt`，每行填写一个完整包名，保存后自动生效。

## 自动重试

当名单内的应用在编译主包时触发 LSPosed 包装器的 `Permission denied` 报错，HyperDex 会临时暂停 LSPosed 对 `artd` 的接管，调用系统编译器重试 `speed-profile`，完成后恢复接管。同一应用 6 小时内最多重试一次。

重试过程会短暂重启全局共用的编译服务，可能影响其他应用的安装与更新。原生编译也可能对部分 Hook 产生影响，建议逐个添加并观察表现。

## 日志与卸载

运行日志位于 `/data/adb/odex_index/service.log`。

卸载前若在日志中看到 `artd restore pending`，请先点击 KernelSU 中的模块操作按钮，待确认输出 `artd restored` 后再执行卸载。