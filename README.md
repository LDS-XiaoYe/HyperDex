# HyperDex

部分应用加入 LSPosed 作用域后，会出现首次启动正常、后续启动明显变慢的现象。一个常见原因是 LSPosed 未将系统生成的预编译产物纳入索引，导致应用启动时将其清理。

HyperDex 是一个 KernelSU 模块，用于将有效的预编译产物登记到 LSPosed 的编译索引中。

## 安装与配置

* **环境要求**：Android 15 及以上、KernelSU、LSPosed。如需使用自动重试功能，还需安装 Zygisk Next
* **安装方式**：在 KernelSU 中刷入模块 ZIP 包，重启后生效

## 自动检测

从 1.3.0 起，HyperDex 只维护主用户（user 0）已启用的 LSPosed 模块作用域中明确列出的应用。升级后旧版 `packages.txt` 不再生效。无需配置，点击 KernelSU 操作按钮可立即刷新。

HyperDex 只读查询 LSPosed 作用域，检查 `/data/app` 下的 ARM64 主包，确认 ART 状态和编译产物有效后补充索引。应用移出所有已启用模块的作用域后停止维护，保留已有索引。作用域读取失败时记录 `scope unavailable`，跳过本次处理，等待下次检测。

## 自动重试

仅当检测范围内的应用在编译主包时触发 LSPosed 包装器的 `Permission denied` 报错，HyperDex 会临时暂停 LSPosed 对 `artd` 的接管，调用系统编译器重试 `speed-profile`，完成后恢复接管。成功后重新检查并补充索引。同一应用 6 小时内最多重试一次。仅缺少编译文件、历史错误或其他类型的失败不会触发强制编译。

重试过程会短暂重启全局共用的编译服务，可能影响其他应用的安装与更新。原生编译也可能对部分 Hook 产生影响，

## 日志与卸载

运行日志位于 `/data/adb/odex_index/service.log`。

卸载前若在日志中看到 `artd restore pending`，请先点击 KernelSU 中的模块操作按钮，待确认输出 `artd restored` 后再执行卸载。
