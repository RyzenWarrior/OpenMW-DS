#!/usr/bin/env python3
"""Tests for openmw-ds-launch against a local stand-in for the GitHub releases API.

Each fake build is an OpenMW-DS-<arch> folder whose OpenMW-DS script behaves as told (healthy
session, crash, bottom screen never connecting) by writing the health file the real bottom
screen writes and exiting with a chosen code.

  python3 linux/updater/test_launch.py
"""
import hashlib
import http.server
import importlib.machinery
import importlib.util
import io
import json
import os
import platform
import shutil
import tarfile
import tempfile
import threading
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ARCH = platform.machine()


def load_launcher(env):
    for k, v in env.items():
        os.environ[k] = v
    loader = importlib.machinery.SourceFileLoader("launch", os.path.join(HERE, "openmw-ds-launch"))
    spec = importlib.util.spec_from_loader("launch", loader)
    mod = importlib.util.module_from_spec(spec)
    loader.exec_module(mod)
    return mod


SCRIPT = """#!/bin/sh
# fake OpenMW-DS build {tag}
echo "{tag} $*" >> "$FAKE_RUNS"
case "{behaviour}" in
  good)  printf '{{"started":1,"linked":2,"live":3,"ingame":4,"save":5}}' > "$OPENMW_DS_HEALTH_FILE"; exit 0 ;;
  crash) printf '{{"started":1,"linked":2}}' > "$OPENMW_DS_HEALTH_FILE"; kill -SEGV $$ ;;
  nolink) printf '{{"started":1}}' > "$OPENMW_DS_HEALTH_FILE"; exit 0 ;;
  menu)  printf '{{"started":1,"linked":2,"live":3}}' > "$OPENMW_DS_HEALTH_FILE"; exit 0 ;;
esac
"""


def make_tarball(tag, behaviour):
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as t:
        def add(name, data, mode=0o644):
            info = tarfile.TarInfo(name)
            info.size = len(data)
            info.mode = mode
            t.addfile(info, io.BytesIO(data))
        top = "OpenMW-DS-%s" % ARCH
        add(top + "/OpenMW-DS", SCRIPT.format(tag=tag, behaviour=behaviour).encode(), 0o755)
        add(top + "/usr/share/games/openmw-ds/BUILD-INFO", ("release=%s\n" % tag).encode())
    return buf.getvalue()


class FakeGitHub:
    def __init__(self):
        self.releases = []
        self.files = {}
        fake = self

        class H(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                if self.path.startswith("/repos/me/ds/releases"):
                    body = json.dumps(fake.releases).encode()
                elif self.path in fake.files:
                    body = fake.files[self.path]
                else:
                    self.send_response(404)
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.url = "http://127.0.0.1:%d" % self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def publish(self, tag, behaviour, date, good_sum=True):
        data = make_tarball(tag, behaviour)
        name = "OpenMW-DS-%s.tar.gz" % ARCH
        path = "/dl/%s/%s" % (tag, name)
        self.files[path] = data
        digest = hashlib.sha256(data).hexdigest() if good_sum else "0" * 64
        self.files[path + ".sha256"] = ("%s  %s\n" % (digest, name)).encode()
        self.releases.append({
            "tag_name": tag, "draft": False, "prerelease": tag.startswith("linux-nightly-"),
            "published_at": date,
            "assets": [{"name": name, "browser_download_url": self.url + path},
                       {"name": name + ".sha256", "browser_download_url": self.url + path + ".sha256"}],
        })


class LaunchTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp()
        self.gh = FakeGitHub()
        env = {
            "HOME": self.root,
            "XDG_DATA_HOME": os.path.join(self.root, "data"),
            "XDG_CONFIG_HOME": os.path.join(self.root, "config"),
            "XDG_RUNTIME_DIR": os.path.join(self.root, "run"),
            "FAKE_RUNS": os.path.join(self.root, "runs.txt"),
        }
        os.makedirs(env["XDG_RUNTIME_DIR"])
        self.env = env
        self.L = load_launcher(env)
        self.L.write_json(self.L.SETTINGS_FILE, {"repo": "me/ds", "api": self.gh.url, "check_every_hours": 0})
        # OpenMW's own files, to see backups and the settings restore.
        os.makedirs(self.L.OPENMW_CONFIG)
        with open(os.path.join(self.L.OPENMW_CONFIG, "settings.cfg"), "w") as f:
            f.write("[Video]\nresolution x = 1920\n")
        os.makedirs(os.path.join(self.L.OPENMW_DATA, "saves", "Hero"))
        with open(os.path.join(self.L.OPENMW_DATA, "saves", "Hero", "1.omwsave"), "w") as f:
            f.write("save")

    def tearDown(self):
        self.gh.server.shutdown()
        shutil.rmtree(self.root, ignore_errors=True)

    def install_first(self, tag="linux-stable-1", behaviour="good"):
        d = tempfile.mkdtemp(dir=self.root)
        with tarfile.open(fileobj=io.BytesIO(make_tarball(tag, behaviour))) as t:
            t.extractall(d)
        self.assertEqual(self.L.main(["--install", os.path.join(d, "OpenMW-DS-%s" % ARCH), tag]), 0)

    def state(self):
        return self.L.load_state()

    def play(self):
        return self.L.main([])

    def test_update_probation_promote_then_rollback(self):
        self.install_first()
        self.gh.publish("linux-stable-2", "good", "2026-12-01T00:00:00Z")
        self.assertEqual(self.play(), 0)                    # plays 1, downloads 2 meanwhile
        st = self.state()
        self.assertEqual(st["current"], "linux-stable-1")
        self.assertEqual(st["pending"], "linux-stable-2")

        self.assertEqual(self.play(), 0)                    # tries 2: backup, probation, good
        st = self.state()
        self.assertEqual(st["current"], "linux-stable-2")
        self.assertEqual(st["good"], "linux-stable-2")
        self.assertIsNone(st["probation"])
        backups = os.listdir(self.L.BACKUPS)
        self.assertEqual(len(backups), 1)
        with tarfile.open(os.path.join(self.L.BACKUPS, backups[0])) as t:
            names = t.getnames()
        self.assertIn("saves/Hero/1.omwsave", names)
        self.assertIn("config/settings.cfg", names)

        self.gh.publish("linux-stable-3", "crash", "2026-12-08T00:00:00Z")
        self.play()                                         # downloads 3
        self.assertEqual(self.state()["pending"], "linux-stable-3")
        # The new version would change OpenMW's settings; the rollback must put them back.
        with open(os.path.join(self.L.OPENMW_CONFIG, "settings.cfg"), "w") as f:
            f.write("changed\n")
        real_backup = self.L.backup

        def backup_then_change(label, keep):
            b = real_backup(label, keep)
            with open(os.path.join(self.L.OPENMW_CONFIG, "settings.cfg"), "w") as f:
                f.write("written by the new version\n")
            return b
        self.L.backup = backup_then_change
        code = self.play()                                  # tries 3: it crashes
        self.L.backup = real_backup
        self.assertNotEqual(code, 0)
        st = self.state()
        self.assertEqual(st["current"], "linux-stable-2")
        self.assertIn("linux-stable-3", st["bad"])
        with open(os.path.join(self.L.OPENMW_CONFIG, "settings.cfg")) as f:
            self.assertEqual(f.read(), "changed\n")
        with open(os.path.join(self.L.DATA, "notice.txt")) as f:
            self.assertIn("rolled back", f.read())

        self.play()                                         # 3 is not offered again
        st = self.state()
        self.assertEqual(st["current"], "linux-stable-2")
        self.assertIsNone(st["pending"])
        with open(self.env["FAKE_RUNS"]) as f:
            runs = [l.split()[0] for l in f]
        self.assertEqual(runs, ["linux-stable-1", "linux-stable-2", "linux-stable-2",
                                "linux-stable-3", "linux-stable-2"])

    def test_bottom_screen_never_connects_is_a_failure(self):
        self.install_first()
        self.gh.publish("linux-stable-2", "nolink", "2026-12-01T00:00:00Z")
        self.play()
        verdict, _ = self.L.judge(0, 120, {"started": 1})
        self.assertEqual(verdict, "bad")
        verdict, _ = self.L.judge(0, 20, {"started": 1})
        self.assertEqual(verdict, "unknown")              # quit early: no verdict yet
        verdict, _ = self.L.judge(0, 600, {})
        self.assertEqual(verdict, "unknown")              # played without the bottom screen
        verdict, _ = self.L.judge(0, 600, {"started": 1, "linked": 2, "live": 3, "ingame": 4})
        self.assertEqual(verdict, "good")
        verdict, _ = self.L.judge(-11, 600, {"started": 1, "linked": 2, "live": 3, "ingame": 4})
        self.assertEqual(verdict, "bad")

    def test_bad_checksum_is_not_installed(self):
        self.install_first()
        self.gh.publish("linux-stable-2", "good", "2026-12-01T00:00:00Z", good_sum=False)
        self.play()
        st = self.state()
        self.assertIsNone(st["pending"])
        self.assertNotIn("linux-stable-2", self.L.installed())

    def test_channels_and_manual_rollback(self):
        self.install_first()
        self.gh.publish("linux-nightly-20261210", "good", "2026-12-10T00:00:00Z")
        self.play()
        self.assertIsNone(self.state()["pending"])        # stable channel ignores nightlies
        self.assertEqual(self.L.main(["--channel", "nightly"]), 0)
        self.L.settings = lambda: dict(self.L.DEFAULT_SETTINGS, **self.L.read_json(self.L.SETTINGS_FILE, {}))
        self.play()
        self.assertEqual(self.state()["pending"], "linux-nightly-20261210")
        self.play()
        self.assertEqual(self.state()["current"], "linux-nightly-20261210")
        self.assertEqual(self.L.main(["--rollback"]), 0)
        st = self.state()
        self.assertEqual(st["current"], "linux-stable-1")
        self.assertIn("linux-nightly-20261210", st["bad"])

    def test_offline_is_harmless(self):
        self.install_first()
        self.L.write_json(self.L.SETTINGS_FILE, {"repo": "me/ds", "api": "http://127.0.0.1:9", "check_every_hours": 0})
        self.assertEqual(self.play(), 0)
        self.assertEqual(self.state()["current"], "linux-stable-1")


if __name__ == "__main__":
    unittest.main(verbosity=2)
