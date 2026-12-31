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

## 常驻内存与构建

从 1.2.0 起，原生进程 `hyperdex` 使用 inotify 等待文件变化，另有一个 `logcat` 子进程监听 ART 错误。开机、作用域更新、手动检查、相关文件变化或匹配到错误时才启动 Java，任务完成后退出。短时间连续发生的编译文件事件会合并，默认等待 250 毫秒。

在 Root shell 中执行以下命令可查看监听进程及其直接子进程的内存。建议分别在开机扫描结束后和手动检查期间采样，比较相同场景下的 PSS 合计。

```sh
pid=$(pidof hyperdex) || exit 1
for p in "$pid" $(cat /proc/$pid/task/$pid/children); do
    cat /proc/$p/comm
    grep -E '^(Rss|Pss):' /proc/$p/smaps_rollup
done
```

Windows 构建需要 JDK 11 或更高版本、Android SDK（见 `build.ps1`）、Python 3 和 Zig 0.13.0。执行 `./build.ps1` 生成模块 ZIP。安装脚本按内核架构选择 aarch64 或 x86_64 监听器，编译索引仍仅处理 arm64 产物。Linux 上运行 `python3 tests/watch.py` 可用模拟系统命令测试监听器。
