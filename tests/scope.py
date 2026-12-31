"""Exercise the production read queries against both supported SQLite layouts."""
from pathlib import Path
import sqlite3
import re

source = Path("src/HyperDex.java").read_text()
for mode in ("BY_ID", "BY_NAME"):
    sql = re.search(rf'{mode}="([^"]+)"', source)[1]
    db = sqlite3.connect(":memory:")
    if mode == "BY_ID":
        db.executescript("""
            CREATE TABLE modules(mid INTEGER PRIMARY KEY, enabled INTEGER);
            INSERT INTO modules VALUES (1,1),(2,0),(3,1);
            CREATE TABLE scope(mid INTEGER, app_pkg_name TEXT, user_id INTEGER);
        """)
    else:
        db.executescript("""
            CREATE TABLE modules_state(module_pkg_name TEXT, user_id INTEGER, enabled INTEGER);
            INSERT INTO modules_state VALUES ('1',0,1),('2',0,0),('2',10,1),('3',0,1);
            CREATE TABLE scope(module_pkg_name TEXT, app_pkg_name TEXT, user_id INTEGER);
        """)
    db.executescript("""
        INSERT INTO scope VALUES (1,'com.test.app',0),(2,'com.test.disabled',0),
            (3,'com.test.app',0),(1,'com.test.work',10),(4,'com.test.orphan',0);
        PRAGMA query_only=ON;
    """)
    assert db.execute(sql).fetchall() == [('com.test.app',)]
    db.close()
print("SQLite scope queries OK")
