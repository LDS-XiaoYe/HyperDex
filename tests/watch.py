"""Linux integration test with fake Android commands and real inotify/record locks."""
import fcntl
import os
from pathlib import Path
import shlex
import subprocess
import tempfile
import time


def wait_for(count):
    for _ in range(150):
        if calls.exists() and len(calls.read_text().splitlines()) >= count:
            time.sleep(.08)
            return calls.read_text().splitlines()[-1]
        time.sleep(.02)
    raise AssertionError(f"Missing worker call {count}")


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    state = root / "state"
    system = root / "system"
    config = root / "config"
    app = root / "app"
    for directory in (state, system, app, config):
        directory.mkdir()
    calls = root / "calls"
    logcat = root / "logcat"
    logcat.write_text('#!/bin/sh\necho "unrelated message"\nexec cat input\n')
    os.mkfifo(root / "input")
    worker = root / "worker"
    worker.write_text('''#!/bin/sh
echo "$@" >> calls
if [ "$3" = scan ]; then
    echo "0 $PWD/app" > state/watches
fi
''')
    for stub in (logcat, worker):
        stub.chmod(0o700)
    compiler = shlex.split(os.getenv("CC", "cc"))
    subprocess.run(compiler + ["-Wall", "-Wextra", "-Werror", f'-DSTATE="{state}"',
                   f'-DCONFIG="{config}"', f'-DSYSTEM="{system}"', f'-DAPP="{worker}"', f'-DLOGCAT="{logcat}"',
                   "src/watch.c", "-o", str(root / "watch")], check=True)
    command = ["./watch", tmp]
    with (root / "input").open("r+b", buffering=0) as pipe, \
            subprocess.Popen(command, cwd=root) as watcher:
        try:
            assert wait_for(1).endswith("recover")
            subprocess.run(command, cwd=root, check=True, timeout=2)
            (state / "irrelevant").touch()
            for _ in range(10):
                (system / "packages.list").write_text("updated")
            assert "scan" in wait_for(2)
            arch = app / "oat/arm64"
            arch.mkdir(parents=True)
            wait_for(3)
            (arch / "base.odex").write_text("test")
            wait_for(4)
            (state / "packages.txt").write_text("com.test")
            time.sleep(.5)
            assert len(calls.read_text().splitlines()) == 4, "legacy list triggered a scan"
            (state / "request").write_text("scan\n")
            assert wait_for(5).endswith("recover")
            crash = (b"1798631164.057 12209 12209 F DEBUG   : Abort message: 'Failed to execute "
                     b"(/proc/self/fd/512 /apex/com.android.art/bin/dex2oat64 --zip-fd=6 "
                     b"--zip-location=/data/app/~~A/com.test-X/base.apk --oat-fd=7 "
                     b"--oat-location=/data/app/~~A/com.test-X/oat/arm64/base.odex "
                     b"--compiler-filter=speed-profile --compilation-reason=cmdline): Permission denied'\n")
            pipe.write(crash.replace(b"speed-profile", b"verify"))
            pipe.write(crash.replace(b"base.odex", b"split.odex"))
            pipe.write(crash[:100])
            pipe.write(crash[100:])
            forwarded = wait_for(6)
            assert "failure" in forwarded and forwarded.endswith(crash.decode().rstrip())
            (state / "request").write_text("scan\n")
            assert wait_for(7).endswith("recover")
            time.sleep(.5)
            assert len(calls.read_text().splitlines()) == 7
            print(*(l for l in Path(f"/proc/{watcher.pid}/smaps_rollup").read_text().splitlines()
                    if l.startswith(("Rss:", "Pss:"))), sep="\n")
            (config / "dex2oat_service.db-wal").write_text("index")
            (config / "modules_config.db-shm").write_text("read locks")
            time.sleep(.5)
            assert len(calls.read_text().splitlines()) == 7
            (config / "modules_config.db-wal").write_text("scope")
            assert wait_for(8).endswith("scope")
            (config / "restore").write_text("replacement")
            (config / "restore").replace(config / "modules_config.db")
            assert wait_for(9).endswith("scope")
            (config / "modules_config.db-wal").write_text("again")
            (system / "packages.list").write_text("mixed")
            assert not wait_for(10).endswith("scope")
            # Simulate ART finishing after the worker captured its snapshot.
            # The stub keeps reporting 0, so the recheck must also be bounded.
            (arch / "base.vdex").write_text("test")
            wait_for(12)
            time.sleep(.6)
            assert len(calls.read_text().splitlines()) == 12
            with (state / "lock").open("r+") as lock:
                try:
                    fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    raise AssertionError("watcher did not hold lock")
                except BlockingIOError:
                    pass
                (state / "request").write_text("stop\n")
                assert watcher.wait(timeout=2) == 0
                fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        finally:
            watcher.kill()
