# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Первое подключение клиента, выбор существующей системы и восстановление после ошибки."""
import contextlib
import io
import json
import shutil
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, clients, clientsys, h5client, paths, servers

ROOT = Path(__file__).resolve().parents[2]
H5 = "ct26_highfive"
ESS = "ess_crow"


class ClientSelection(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(paths, "PROFILES", self.root))
        self.enterContext(patch.object(paths, "DATA", self.root / "data"))
        self.enterContext(patch.object(servers, "CLIENT_BACKUPS", self.root / "backup"))
        self.enterContext(patch.object(servers, "part_process", return_value=None))
        self.enterContext(patch.object(api, "_tls", threading.local()))
        self.launcher = api.Api()
        self.enterContext(patch.object(self.launcher, "_start_job", side_effect=self.job))
        self.system = self.folder("system")
        self.ru = self.root / "system_ru"
        self.profile(H5)
        self.profile(ESS)

    def profile(self, cid, variant=None):
        data = json.loads((ROOT / "profiles" / f"{cid}.json").read_text(encoding="utf-8"))
        data["client"]["path"] = ""
        if variant:
            data.update(id=variant, chronicle=cid, world=True)
        (self.root / f"{data['id']}.json").write_text(json.dumps(data), encoding="utf-8")

    def folder(self, name, exe="L2.exe"):
        path = self.root / name
        path.mkdir()
        if exe:
            (path / exe).touch()
        (path / "localization.ini").write_bytes(b"sample")
        (path / "L2.ini").write_bytes(b"original")
        (path / clientsys.INI).write_bytes(b"saved")
        return path

    @staticmethod
    def job(cid, action, steps):
        job = api.Job(cid, action, steps)
        with contextlib.redirect_stderr(io.StringIO()):
            job.run()
        return job.as_dict()

    def saved(self, cid):
        return self.launcher.profile(cid)["client"]

    def pick(self, cid, path):
        r = self.launcher.set_client_path(cid, str(path))
        self.assertTrue(r["ok"], r)
        self.assertEqual(r["path"], str(self.root))
        self.assertEqual(r["exe"], self.saved(cid)["exe"])
        return Path(r["exe"]).as_posix()

    def switch(self, cid, lang):
        result = self.launcher.set_client_language(cid, lang)
        self.assertIsNone(result["error"], result)
        self.assertEqual(self.launcher.client_language(cid)["current"], lang)

    def test_first_connection_and_ready_copy(self):
        self.profile(H5, "my_world")
        self.profile("classic_tales")
        variants = (H5, "my_world", ESS, "classic_tales")
        for cid in variants:
            self.assertEqual(self.pick(cid, self.root), "system/L2.exe")
        self.folder("system_ru")
        for cid in variants:
            with self.subTest(cid=cid):
                self.assertEqual(self.pick(cid, self.root), "system/L2.exe")
                lang = self.launcher.client_language(cid)
                self.assertTrue(lang["ruReady"])
                self.assertEqual(lang["current"], "en")
                with patch.object(clientsys, "make_system_ru", side_effect=AssertionError):
                    self.switch(cid, "ru")
                    self.assertEqual(Path(self.saved(cid)["exe"]).as_posix(), "system_ru/L2.exe")
                    if cid in (ESS, "classic_tales"):
                        self.assertEqual(Path(self.saved(cid)["ini"]).as_posix(), "system_ru/L2Hub.ini")
                    self.switch(cid, "en")
                self.assertEqual(self.pick(cid, self.ru), "system_ru/L2.exe")
                self.assertEqual(self.pick(cid, self.system), "system/L2.exe")
        self.assertEqual((self.ru / clientsys.INI).read_bytes(), b"saved")
        self.assertEqual((self.system / "L2.ini").read_bytes(), b"original")

    def test_4game_bin_only_and_launch_arguments(self):
        self.profile("classic_tales")
        self.profile(ESS, "my_essence")
        root = self.root / "only_bin"
        target = root / "system"
        target.mkdir(parents=True)
        (target / "L2.bin").write_bytes(b"fixture")
        (target / "L2.ini").write_bytes(b"source")
        self.assertTrue(clientsys.ready_4game(target))
        with (patch.object(clientsys, "plain_ini", return_value=b"generated") as convert,
              patch.object(servers, "read_pids", return_value={}),
              patch.object(servers, "_write_pids"),
              patch.object(servers, "ensure_local_addr"),
              patch.object(servers.subprocess, "Popen") as spawn):
            spawn.return_value.pid = 42
            for cid in ("classic_tales", ESS, "my_essence"):
                with self.subTest(cid=cid):
                    for folder in (root, target):
                        result = self.launcher.set_client_path(cid, str(folder))
                        self.assertTrue(result["ok"], result)
                        self.assertEqual(result["path"], str(root))
                        self.assertEqual(result["exe"], r"system\L2.bin")
                        self.assertEqual(self.saved(cid)["exe"], result["exe"])
                        self.assertEqual(self.saved(cid)["ini"], r"system\L2Hub.ini")
                    self.assertEqual(servers.start_client(self.launcher.profile(cid)), 42)
                    self.assertEqual(spawn.call_args.args[0], [str(target / "L2.bin"), r"-INI=.\L2Hub.ini"])
                    self.assertEqual(spawn.call_args.kwargs["cwd"], str(target))
            convert.assert_called_once_with(b"source", "127.0.0.1")
        self.assertEqual((target / "L2.bin").read_bytes(), b"fixture")
        self.assertEqual((target / "L2.ini").read_bytes(), b"source")
        self.assertEqual((target / clientsys.INI).read_bytes(), b"generated")
        self.assertFalse((target / "L2.exe").exists())

    def test_4game_existing_bin_system_and_language(self):
        self.folder("system_ru", "L2.bin")
        # В шаблоне Essence выбран system_ru, в system по-прежнему только L2.exe.
        self.assertEqual(self.pick(ESS, self.root), "system_ru/L2.bin")
        self.assertTrue(self.launcher.client_language(ESS)["ruReady"])
        with patch.object(clientsys, "make_system_ru", side_effect=AssertionError):
            self.switch(ESS, "en")
            self.assertEqual(self.saved(ESS)["exe"], r"system\L2.exe")
            self.switch(ESS, "ru")
            self.assertEqual(self.saved(ESS)["exe"], r"system_ru\L2.bin")
            self.assertEqual(self.saved(ESS)["ini"], r"system_ru\L2Hub.ini")
            self.assertEqual(self.pick(ESS, self.system), "system/L2.exe")
        self.assertFalse((self.ru / "L2.exe").exists())
        (self.ru / "L2.exe").touch()
        self.assertEqual(self.pick(ESS, self.ru), "system_ru/L2.exe")

    def test_4game_language_copy_preserves_binary_name(self):
        self.profile("classic_tales")
        root = self.root / "copy"
        system = root / "system"
        system.mkdir(parents=True)
        (system / "L2.bin").write_bytes(b"sample")
        (system / clientsys.INI).write_bytes(b"saved")
        (system / "localization.ini").write_bytes(b"sample")
        self.mock_localization()
        cid = "classic_tales"
        self.assertTrue(self.launcher.set_client_path(cid, str(root))["ok"])

        with patch.object(clientsys, "make_system_ru", wraps=clientsys.make_system_ru) as make:
            self.switch(cid, "ru")
            self.assertEqual(self.saved(cid)["exe"], r"system_ru\L2.bin")
            self.switch(cid, "en")
            self.assertEqual(self.saved(cid)["exe"], r"system\L2.bin")
            self.switch(cid, "ru")
            make.assert_called_once()
        self.assertEqual((root / "system_ru" / clientsys.INI).read_bytes(), b"saved")
        self.assertFalse((root / "system_ru" / "L2.exe").exists())
        for folder in ("system", "system_ru"):
            self.assertEqual((root / folder / "L2.bin").read_bytes(), b"sample")
        self.assertEqual(clients._systems(root), ["system", "system_ru"])

    def test_bin_locale_check_reads_the_selected_file(self):
        folder = self.folder("custom_ru", "L2.bin")
        (folder / "L2.bin").write_bytes(clientsys.REFUSAL)
        self.assertEqual(self.pick(ESS, folder), "custom_ru/L2.bin")
        with patch.object(clientsys, "ver111_decode", return_value=(b"[LanguageSet]\r\nLanguage=8\r\n", b"")):
            self.assertTrue(clientsys.needs_ru_locale(folder))
            (folder / "L2.exe").touch()
            self.assertFalse(clientsys.needs_ru_locale(folder))

    def test_4game_binary_without_ini_does_not_change_profile(self):
        self.pick(ESS, self.root)
        before = self.saved(ESS)
        root = self.root / "incomplete"
        target = root / "system"
        target.mkdir(parents=True)
        (target / "L2.bin").write_bytes(b"sample")
        self.assertFalse(clientsys.ready_4game(target))
        result = self.launcher.set_client_path(ESS, str(root))
        self.assertFalse(result["ok"])
        self.assertIn("L2.ini", result["error"])
        self.assertEqual(self.saved(ESS), before)
        self.assertFalse((target / clientsys.INI).exists())
        self.assertFalse((target / "L2.exe").exists())

    def test_explicit_system_takes_priority_over_template(self):
        self.folder("system_ru")
        for cid in (H5, ESS):
            self.assertEqual(self.pick(cid, self.root), "system_ru/L2.exe")
            self.assertEqual(self.pick(cid, self.system), "system/L2.exe")
            self.assertTrue(self.launcher.client_language(cid)["ruReady"])

    def test_high_five_bin_and_custom_folder(self):
        self.folder("system_ru", "L2.bin")
        self.assertEqual(self.pick(H5, self.system), "system/L2.exe")
        self.switch(H5, "ru")
        self.assertEqual(Path(self.saved(H5)["exe"]).as_posix(), "system_ru/L2.bin")
        self.assertEqual(self.pick(H5, self.folder("Custom")), "Custom/L2.exe")
        self.assertFalse(self.launcher.client_language(H5)["supported"])

    def test_high_five_prepare_follows_selected_folder(self):
        self.folder("system_ru")
        with (patch.object(h5client, "dat_language", side_effect=ValueError("Нет данных предметов")),
              self.assertLogs(h5client.__name__, level="WARNING")):
            for path, expected in ((self.system, "system_l2hub"), (self.ru, "system_ru")):
                self.pick(H5, path)
                before = self.saved(H5)
                launch, enabled = h5client.prepare(self.launcher.profile(H5))
                self.assertTrue(enabled)
                self.assertEqual(Path(launch["client"]["exe"]).parent.name, expected)
                self.assertEqual(before, self.saved(H5))

    def test_incomplete_directory_is_not_selected(self):
        self.folder("system_ru", None)
        self.assertEqual(self.pick(ESS, self.root), "system/L2.exe")
        before = self.saved(ESS)
        self.assertFalse(self.launcher.client_language(ESS)["ruReady"])
        self.assertIn("L2.exe", self.launcher.set_client_language(ESS, "ru")["error"])
        self.assertEqual(before, self.saved(ESS))

    def test_ini_error_and_retry_after_copy(self):
        self.pick(ESS, self.root)
        before = self.saved(ESS)
        with (patch.object(clientsys, "make_system_ru", side_effect=lambda *_a, **_k: self.folder("system_ru")),
              patch.object(clientsys, "ensure_ini", side_effect=OSError("locked"))):
            failed = self.launcher.set_client_language(ESS, "ru")
        self.assertIn("locked", failed["error"])
        self.assertEqual(before, self.saved(ESS))
        self.assertTrue(self.launcher.client_language(ESS)["ruReady"])
        with patch.object(clientsys, "make_system_ru", side_effect=AssertionError):
            self.switch(ESS, "ru")

    def mock_localization(self):
        # На стенде только пустые файлы и готовые ответы проверки формата.
        self.enterContext(patch.object(clientsys, "ver111_decode", return_value=(b"text", b"")))
        self.enterContext(patch.object(clientsys, "ver111_encode", return_value=b"sample"))
        self.enterContext(patch.object(clientsys, "base_code", return_value="eu"))
        self.enterContext(patch.object(clientsys, "russian_localization", return_value="test"))

    def test_high_five_launch_makes_missing_copy_for_saved_russian_profile(self):
        self.mock_localization()
        self.launcher._write_client(H5, path=str(self.root))
        before = self.saved(H5)
        self.assertEqual(Path(before["exe"]).parent.name, "system_ru")
        with (patch.object(h5client, "dat_language", side_effect=ValueError("Нет данных предметов")),
              self.assertLogs(h5client.__name__, level="WARNING")):
            launch, _ = h5client.prepare(self.launcher.profile(H5))
        self.assertTrue((self.ru / "L2.exe").is_file())
        self.assertEqual(Path(launch["client"]["exe"]).parent.name, "system_ru")
        self.assertEqual(before, self.saved(H5))

    def test_interrupted_copy_can_be_retried(self):
        self.mock_localization()
        self.pick(ESS, self.root)

        def interrupted(src, dst):
            dst.mkdir()
            (dst / "L2.exe").touch()
            raise OSError("no space")

        with patch.object(clientsys.shutil, "copytree", side_effect=interrupted):
            self.assertIn("no space", self.launcher.set_client_language(ESS, "ru")["error"])
        self.assertFalse(self.ru.exists())
        self.launcher._clients = {"items": []}
        self.switch(ESS, "ru")
        self.assertIsNone(self.launcher._clients)
        self.assertTrue((self.ru / "L2.exe").is_file())

    def test_no_compatible_dat_reports_the_reason_without_switching(self):
        self.mock_localization()
        self.pick(ESS, self.root)
        before = self.saved(ESS)
        source = self.root / "texts"
        source.mkdir()
        (self.system / "dummy-eu.dat").touch()
        (source / "dummy-ru.dat").touch()
        for reason, encrypted in (("ни один известный ключ не подошёл", True), ("неверная длина", False)):
            with (patch.object(clientsys, "_essence_text_table", return_value=True),
                  patch.object(clientsys, "_essence_dat", side_effect=ValueError(reason))):
                job = self.launcher.set_client_language(ESS, "ru", str(source))
            self.assertEqual(job["clientImport"], {"imported": 0, "skipped": [["dummy-ru.dat", reason]]})
            self.assertEqual("другим ключом" in job["error"], encrypted)
            self.assertEqual(before, self.saved(ESS))
            self.assertFalse(self.ru.exists())


class ClientWindow(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_pick_switch_and_import(self):
        source = (ROOT / "launcher/l2hub/ui/app.js").read_text(encoding="utf-8")
        parts = []
        for name in ("pickClient", "refreshClient", "switchClientSystem", "renderLang", "showClientImport", "poll"):
            start = source.index(f"function {name}(")
            start = source.rfind("\n", 0, start) + 1
            parts.append(source[start:source.index("\n}", start) + 2])
        script = "\n".join(parts) + r"""
const assert = require('node:assert/strict');
const noop = () => {}, esc = s => String(s).replaceAll('<', '&lt;'), nameOf = String;
const renderPlay = noop, renderHealth = noop, renderList = noop, renderMain = noop;
const l2soloClientButtons = noop, toast = noop, byId = () => ({}), window = {};
const profiles = {}, geoPage = {starting: () => false}, ctab = 'set', schemaFor = 'main';
let selected = 'main', last, lastRun, lastJobKey, job, tick = 0, net, modal, accept, lang, created;
const renderNet = () => net = profiles[selected].client.exe;
const askModal = async args => { modal = args; return accept; };
const chooseRussianClient = () => { created = true; };
const pick = {dataset:{dir:'system'}}, calls = [];
const box = {classList:{add:noop,remove:noop},querySelector:()=>({}),
  querySelectorAll:q => q === '[data-dir]' ? [pick] : []};
const button = {}, card = {querySelectorAll:()=>[]};
const $ = key => key === 'langCard' ? card : key === 'h5Switch' ? button : box;
let exe = 'system';
const api = {
  find_clients: async () => ({items:[],seconds:1}),
  set_client_path: async (id,path) => ({ok:true,path}),
  profile: async () => ({client:{exe}}),
  client_language: async () => lang,
  set_client_language: async (id,to) => { calls.push([id,to]); return {ok:true}; },
  state: async () => ({job}),
};
(async () => {
  lang = {supported:true,current:'en',ruReady:true};
  await pickClient('main');
  await pick.onclick();
  assert.equal(net,'system');
  assert.equal(modal.ok,'Использовать system_ru');
  assert.equal(calls.length,0);
  accept = true;
  await pick.onclick();
  assert.deepEqual(calls,[['main','ru']]);
  assert(!created);
  exe = 'system_ru';
  job = {id:1,chronicle:'main',action:'client',done:true};
  await poll();
  assert.equal(net,'system_ru');
  lang = {...lang,current:'ru',h5:true};
  await renderLang('main');
  await button.onclick();
  assert.deepEqual(calls.at(-1),['main','en']);
  lang = {...lang,current:'en',h5:false,ruReady:false};
  await pick.onclick();
  assert(created);
  const error = 'Русские тексты зашифрованы другим ключом.';
  job = {...job,id:2,error,clientImport:{imported:0,skipped:[['<sample>','причина']]}};
  await poll();
  assert(modal.body.indexOf(error) >= 0 && modal.body.indexOf(error) < modal.body.indexOf('<details'));
  assert(!modal.body.includes('<sample>'));
  selected = 'other';
  net = 'other';
  await refreshClient('main');
  assert.equal(net,'other');
})().catch(e => { console.error(e); process.exitCode = 1; });
"""
        run = subprocess.run(["node", "-"], input=script, capture_output=True, timeout=20, encoding="utf-8")
        self.assertEqual(run.returncode, 0, run.stderr)
