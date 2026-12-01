"""在两个仅使用私有 Unix 套接字的 PostgreSQL 实例上观察订单提交与物理备库回放。"""
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import pwd
import subprocess
import sys
import tempfile
import time
import uuid


def wal_position(text):
    high, low = text.split("/")
    return (int(high, 16) << 32) + int(low, 16)


def wait_until(predicate):
    deadline = time.monotonic() + 25
    while not predicate():
        if time.monotonic() >= deadline:
            raise TimeoutError("Standby did not reach the fixture checkpoint")
        time.sleep(0.05)


def observe(binaries):
    user = pwd.getpwuid(os.geteuid()).pw_name
    env = {
        "PATH": os.defpath, "LC_ALL": "C", "PGPASSFILE": os.devnull, "PGSERVICEFILE": os.devnull,
        "PGCONNECT_TIMEOUT": "4", "PGUSER": user, "PGDATABASE": "postgres", "PGPORT": "5432",
    }

    def command(name, *args, stdin=None):
        proc = subprocess.run([binaries / name, *args], env=env, input=stdin, text=True,
                              capture_output=True, check=True, timeout=50)
        return proc.stdout.strip()

    def query(socket, sql):
        return command("psql", "-h", socket, "--no-password", "-XAtq", "-v", "ON_ERROR_STOP=1", stdin=sql)

    with tempfile.TemporaryDirectory(prefix="cpr-", dir="/tmp") as temp, ExitStack() as servers:
        root = Path(temp)
        primary, standby = root / "primary", root / "standby"
        writer, reader = root / "sock-a", root / "sock-b"
        writer.mkdir(mode=0o700)
        reader.mkdir(mode=0o700)
        command("initdb", "--no-locale", "--encoding=UTF8", "--auth-local=peer", "--auth-host=reject", "-D", primary)

        def stop(directory):
            if (directory / "postmaster.pid").is_file():
                command("pg_ctl", "-D", directory, "-w", "-t", "30", "-m", "fast", "stop")

        def start(directory, socket):
            with (directory / "postgresql.conf").open("a") as settings:
                settings.write(f"\nlisten_addresses=''\nunix_socket_directories='{socket}'\n"
                               "unix_socket_permissions=0700\nshared_buffers='16MB'\n")
            servers.callback(stop, directory)
            command("pg_ctl", "-D", directory, "-l", root / (directory.name + ".log"), "-w", "-t", "30", "start")

        start(primary, writer)
        query(writer, """CREATE TABLE orders(tenant text NOT NULL,id integer NOT NULL,state text NOT NULL,PRIMARY KEY(tenant,id));
                         INSERT INTO orders VALUES ('training',1001,'PENDING'),('other',1001,'PENDING');""")
        command("pg_basebackup", "-h", writer, "-D", standby, "-U", user, "-R", "-X", "stream",
                "--no-password", "--checkpoint=fast")
        start(standby, reader)
        salt = uuid.uuid4().bytes

        def domain(socket):
            identity = query(socket, "SELECT system_identifier::text||'/'||timeline_id FROM pg_control_system(),pg_control_checkpoint();")
            return hashlib.sha256(salt + identity.encode()).hexdigest()

        primary_domain, standby_domain = domain(writer), domain(reader)
        assert primary_domain == standby_domain
        assert query(reader, "SELECT pg_is_in_recovery();") == "t"
        query(reader, "SELECT pg_wal_replay_pause();")
        wait_until(lambda: query(reader, "SELECT pg_get_wal_replay_pause_state();") == "paused")
        update = query(writer, """BEGIN;
            WITH changed AS (UPDATE orders SET state='PAID' WHERE tenant='training' AND id=1001 AND state='PENDING' RETURNING 1)
            SELECT count(*) FROM changed;
            COMMIT;
            SELECT pg_current_wal_flush_lsn();""").splitlines()
        assert len(update) == 2 and update[0] == "1"
        # COMMIT 返回后另取主库位置。它是比较读点，不能据此标定事务自身的 WAL 记录。
        fence = update[1]
        floor = wal_position(fence)

        def reached(sql):
            position = query(reader, sql)
            return bool(position) and wal_position(position) >= floor

        def sample():
            point = json.loads(query(reader, """SELECT json_build_object(
                'recovery',pg_is_in_recovery(),'paused',pg_get_wal_replay_pause_state() = 'paused',
                'received',pg_last_wal_receive_lsn(),'replayed',pg_last_wal_replay_lsn(),
                'state',(SELECT state FROM orders WHERE tenant='training' AND id=1001),
                'at',clock_timestamp() AT TIME ZONE 'UTC');"""))
            point["at"] += "Z"
            return point

        wait_until(lambda: reached("SELECT pg_last_wal_receive_lsn();"))
        behind = sample()
        assert behind["paused"] and behind["state"] == "PENDING"
        assert wal_position(behind["replayed"]) < floor <= wal_position(behind["received"])
        query(reader, "SELECT pg_wal_replay_resume();")
        wait_until(lambda: reached("SELECT pg_last_wal_replay_lsn();"))
        after = sample()
        assert not after["paused"] and after["state"] == "PAID" and wal_position(after["replayed"]) >= floor
        for socket in (writer, reader):
            assert query(socket, "SELECT state FROM orders WHERE tenant='other' AND id=1001;") == "PENDING"
        # 导出仅使用本次随机盐派生的标识，连接信息和原始集群号保留在临时夹具内。
        return {
            "version": command("postgres", "--version"), "scope": str(uuid.uuid4()), "attempt": str(uuid.uuid4()),
            "source": primary_domain, "replica": standby_domain, "sampledAfterCommit": fence,
            "rows": int(update[0]), "points": [behind, after],
        }


if __name__ == "__main__":
    try:
        print(json.dumps(observe(Path(sys.argv[1]))))
    except subprocess.CalledProcessError as error:
        print(error.stderr, file=sys.stderr)
        raise
