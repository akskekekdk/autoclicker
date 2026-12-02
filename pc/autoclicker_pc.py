#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
반도체식 클리커 - PC 버전 (안드로이드 앱 기능 이식)

여러 화면 좌표를 순서대로 자동 조작(클릭/드래그/키입력)하는 자동 클리커.
에뮬레이터 창에도 사용 가능.

필요:  pip install pynput
실행:  python autoclicker_pc.py

주요 기능
  - 포인트별: 동작(클릭/드래그/키), 대기(ms), 연속 클릭수, 실행 확률(%),
    랜덤 딜레이(±%), N초 동안 반복, 그룹 묶기(묶음 반복)
  - 전체 반복(0=무한), 바퀴 사이 대기, 시작 대기, 실행 시간 제한, 최고 속도
  - 예약 세션: 여러 매크로를 각각 다른 시간에 실행(시간 되면 앞 매크로 끊고 선점)
  - 매크로 저장/불러오기/즐겨찾기, 전역 단축키(F6 시작·정지 / F7 포인트 추가)
  - 설정 창에서 앱 내 업데이트(exe)
"""
import json
import os
import random
import subprocess
import sys
import threading
import time
import tkinter as tk
import urllib.request
from tkinter import ttk, messagebox, filedialog, simpledialog

try:
    from pynput import keyboard
    from pynput.mouse import Button, Controller as MouseController
    from pynput.keyboard import Controller as KeyController, Key
except ImportError:
    raise SystemExit("pynput 가 필요합니다. 터미널에서:  pip install pynput")

# 빌드(CI) 시 이 값이 릴리스 번호로 교체됩니다. 소스로 실행하면 0.
PC_VERSION = 0
REPO = "akskekekdk/autoclicker"

BASE = os.path.dirname(os.path.abspath(__file__))
SAVE_FILE = os.path.join(BASE, "points.json")       # 현재 상태
MACROS_FILE = os.path.join(BASE, "macros.json")     # 저장된 매크로 모음

ACTIONS = ["클릭", "드래그", "키입력"]

# 특수키 이름 → pynput Key
SPECIAL_KEYS = {
    "space": Key.space, "enter": Key.enter, "esc": Key.esc, "tab": Key.tab,
    "up": Key.up, "down": Key.down, "left": Key.left, "right": Key.right,
    "shift": Key.shift, "ctrl": Key.ctrl, "alt": Key.alt,
    "f1": Key.f1, "f2": Key.f2, "f3": Key.f3, "f4": Key.f4, "f5": Key.f5,
    "f8": Key.f8, "f9": Key.f9, "f10": Key.f10, "f11": Key.f11, "f12": Key.f12,
    "backspace": Key.backspace, "delete": Key.delete, "home": Key.home, "end": Key.end,
}


def new_point(x=0, y=0):
    return {
        "x": int(x), "y": int(y), "action": "클릭",
        "delay": 100, "clicks": 1, "chance": 100,
        "drag_dx": 0, "drag_dy": -200, "drag_ms": 300,
        "key": "space",
        "group_size": 1, "group_repeat": 1,
        "random_pct": 0, "repeat_sec": 0,
    }


def default_config():
    return {
        "points": [], "repeat": 0, "loop_delay": 0, "start_delay": 0,
        "max_run_sec": 0, "max_speed": False, "sessions": [],
    }


# ======================================================================
#  업데이트
# ======================================================================
def is_frozen():
    return getattr(sys, "frozen", False)


def fetch_latest_pc():
    url = f"https://api.github.com/repos/{REPO}/releases?per_page=50"
    req = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json",
                                               "User-Agent": "semiclicker-pc"})
    with urllib.request.urlopen(req, timeout=10) as r:
        data = json.load(r)
    best = None
    for rel in data:
        if rel.get("draft") or rel.get("prerelease"):
            continue
        tag = rel.get("tag_name", "")
        if not tag.startswith("pc-v"):
            continue
        try:
            ver = int(tag[4:])
        except ValueError:
            continue
        for a in rel.get("assets", []):
            if a.get("name", "").endswith(".exe"):
                if best is None or ver > best[0]:
                    best = (ver, a["browser_download_url"])
                break
    return best


# ======================================================================
#  실행 엔진
# ======================================================================
class Engine:
    """config(points+설정)를 실제로 실행한다. 별도 스레드에서 돌고, stop()으로 멈춘다."""

    def __init__(self, on_status):
        self.mouse = MouseController()
        self.kb = KeyController()
        self.running = False
        self.thread = None
        self.on_status = on_status
        self._base_cfg = None     # 예약에서 '현재 매크로'가 가리키는 본 설정
        self._macros = {}

    def start(self, cfg, macros):
        if self.running:
            return
        self.running = True
        self._base_cfg = cfg
        self._macros = macros
        self.thread = threading.Thread(target=self._run, args=(cfg,), daemon=True)
        self.thread.start()

    def stop(self):
        self.running = False

    # ---- 동작 수행 ----
    def _do_action(self, p):
        act = p.get("action", "클릭")
        if act == "키입력":
            k = (p.get("key") or "").strip().lower()
            key = SPECIAL_KEYS.get(k, k if len(k) == 1 else None)
            if key is not None:
                self.kb.press(key)
                self.kb.release(key)
            return
        self.mouse.position = (p["x"], p["y"])
        if act == "드래그":
            self.mouse.press(Button.left)
            steps = 20
            dur = max(1, p.get("drag_ms", 300)) / 1000.0
            for s in range(1, steps + 1):
                if not self.running:
                    break
                nx = p["x"] + p.get("drag_dx", 0) * s / steps
                ny = p["y"] + p.get("drag_dy", 0) * s / steps
                self.mouse.position = (int(nx), int(ny))
                time.sleep(dur / steps)
            self.mouse.release(Button.left)
        else:  # 클릭
            self.mouse.click(Button.left, 1)

    def _jitter(self, ms, pct):
        if pct <= 0 or ms <= 0:
            return ms
        d = ms * pct / 100.0
        return max(0, ms - d + random.uniform(0, 2 * d))

    # ---- 그룹 전개 ----
    @staticmethod
    def _build_steps(points):
        steps = []
        i = 0
        while i < len(points):
            head = points[i]
            size = max(1, head.get("group_size", 1))
            rep = max(1, head.get("group_repeat", 1))
            if size > 1 or rep > 1:
                block = list(range(i, min(i + size, len(points))))
                for _ in range(rep):
                    steps.extend(block)
                i += len(block)
            else:
                steps.append(i)
                i += 1
        return steps

    # ---- 한 매크로 실행 (끝나거나 deadline/정지까지) ----
    def _run_macro(self, cfg, repeat, deadline):
        points = cfg["points"]
        if not points:
            return
        max_speed = cfg.get("max_speed", False)
        loop_delay = cfg.get("loop_delay", 0)
        steps = self._build_steps(points)
        cycle = 0
        while self.running:
            if deadline and time.time() >= deadline:
                return
            for pi in steps:
                if not self.running:
                    return
                if deadline and time.time() >= deadline:
                    return
                p = points[pi]
                # 실행 확률
                if p.get("chance", 100) < 100 and random.randint(0, 99) >= p["chance"]:
                    time.sleep(self._jitter(p["delay"], p.get("random_pct", 0)) / 1000.0)
                    continue
                # 시간 기반 반복이면 그 시간 동안 이 포인트 반복
                rsec = p.get("repeat_sec", 0)
                if rsec > 0:
                    t_end = time.time() + rsec
                    while self.running and time.time() < t_end:
                        if deadline and time.time() >= deadline:
                            return
                        self._do_action(p)
                        d = 1 if max_speed else self._jitter(p["delay"], p.get("random_pct", 0))
                        time.sleep(max(1, d) / 1000.0)
                else:
                    for _ in range(max(1, p.get("clicks", 1))):
                        if not self.running:
                            return
                        self._do_action(p)
                        d = 1 if max_speed else self._jitter(p["delay"], p.get("random_pct", 0))
                        time.sleep(max(1, d) / 1000.0)
            cycle += 1
            if repeat and cycle >= repeat:
                return
            if loop_delay:
                time.sleep(loop_delay / 1000.0)

    # ---- 전체 실행 (시작대기 → 예약/단일) ----
    def _run(self, cfg):
        try:
            # 시작 대기
            sd = cfg.get("start_delay", 0)
            if sd and not cfg.get("sessions"):
                self.on_status(f"{sd}초 뒤 시작…")
                end = time.time() + sd
                while self.running and time.time() < end:
                    time.sleep(0.1)

            sessions = cfg.get("sessions", [])
            if sessions:
                self._run_sessions(cfg, sessions)
            else:
                dl = time.time() + cfg["max_run_sec"] if cfg.get("max_run_sec") else 0
                self.on_status("실행 중…")
                self._run_macro(cfg, cfg.get("repeat", 0), dl)
        finally:
            self.running = False
            self.on_status("정지됨")

    def _run_sessions(self, base_cfg, sessions):
        """각 세션의 절대 시각(시작 기준)에 그 매크로 실행. 다음 세션 시각이 되면 선점."""
        t0 = time.time()
        fires = sorted([(s["start_sec"], s) for s in sessions], key=lambda z: z[0])
        for idx, (start_sec, s) in enumerate(fires):
            # 이 세션 시각까지 대기
            target = t0 + start_sec
            while self.running and time.time() < target:
                remain = int(target - time.time())
                self.on_status(f"{idx + 1}번 세션까지 {remain}초")
                time.sleep(0.2)
            if not self.running:
                return
            # 실행할 매크로 결정
            name = s.get("macro", "")
            if name and name in self._macros:
                cfg = self._macros[name]
            else:
                cfg = base_cfg
            # 다음 세션 시각 = deadline(선점)
            deadline = t0 + fires[idx + 1][0] if idx + 1 < len(fires) else \
                (time.time() + base_cfg["max_run_sec"] if base_cfg.get("max_run_sec") else 0)
            self.on_status(f"{idx + 1}번 세션 실행: {name or '현재'} ({len(cfg['points'])}p)")
            self._run_macro(cfg, s.get("repeats", 1), deadline)
            if not self.running:
                return


# ======================================================================
#  GUI
# ======================================================================
class App:
    def __init__(self, root):
        self.root = root
        self.cfg = default_config()
        self.macros = {}      # name -> cfg
        self.favorites = []
        self.engine = Engine(self._status_async)
        self._cap_mouse = MouseController()
        root.title("반도체식 클리커 (PC)")
        root.geometry("640x560")
        self._build_ui()
        self._load()
        self._install_hotkeys()

    # ---------- UI ----------
    def _build_ui(self):
        top = tk.Frame(self.root, padx=10, pady=8)
        top.pack(fill="x")
        tk.Button(top, text="＋ 포인트 추가 [F7]", command=self.capture_point).pack(side="left")
        tk.Button(top, text="편집", command=self.edit_selected).pack(side="left", padx=4)
        tk.Button(top, text="－ 삭제", command=self.delete_selected).pack(side="left")
        tk.Button(top, text="▲", width=3, command=lambda: self.move_selected(-1)).pack(side="left", padx=(8, 0))
        tk.Button(top, text="▼", width=3, command=lambda: self.move_selected(1)).pack(side="left")
        tk.Button(top, text="⚙", width=3, command=self.open_settings).pack(side="right")
        tk.Button(top, text="예약", command=self.open_sessions).pack(side="right", padx=4)
        tk.Button(top, text="매크로", command=self.open_macros).pack(side="right")

        cols = ("no", "pos", "act", "delay", "clicks", "chance", "grp", "extra")
        heads = (("no", "번호", 42), ("pos", "위치", 95), ("act", "동작", 60),
                 ("delay", "대기", 55), ("clicks", "횟수", 45), ("chance", "확률", 45),
                 ("grp", "그룹", 55), ("extra", "기타", 150))
        self.tree = ttk.Treeview(self.root, columns=cols, show="headings", height=13)
        for c, t, w in heads:
            self.tree.heading(c, text=t)
            self.tree.column(c, width=w, anchor="center")
        self.tree.pack(fill="both", expand=True, padx=10)
        self.tree.bind("<Double-1>", lambda e: self.edit_selected())

        mid = tk.Frame(self.root, padx=10, pady=6)
        mid.pack(fill="x")
        tk.Label(mid, text="전체 반복(0=무한):").pack(side="left")
        self.repeat_var = tk.StringVar(value="0")
        tk.Entry(mid, textvariable=self.repeat_var, width=6).pack(side="left", padx=(2, 10))
        self.maxspeed_var = tk.BooleanVar(value=False)
        tk.Checkbutton(mid, text="최고 속도", variable=self.maxspeed_var).pack(side="left")

        bot = tk.Frame(self.root, padx=10, pady=8)
        bot.pack(fill="x")
        self.run_btn = tk.Button(bot, text="▶ 시작  [F6]", width=16, bg="#2e7d32", fg="white",
                                 font=("", 12, "bold"), command=self.toggle)
        self.run_btn.pack(side="left")
        tk.Button(bot, text="현재 상태 저장", command=self._save).pack(side="right")

        self.status = tk.Label(self.root, text="F6 시작·정지 · F7 포인트 추가",
                               anchor="w", padx=10, fg="#555")
        self.status.pack(fill="x", side="bottom")

    def _refresh(self):
        self.tree.delete(*self.tree.get_children())
        for i, p in enumerate(self.cfg["points"]):
            grp = ""
            if p["group_size"] > 1 or p["group_repeat"] > 1:
                grp = f"⊏{p['group_size']}×{p['group_repeat']}"
            extra = []
            if p["action"] == "드래그":
                extra.append(f"d({p['drag_dx']},{p['drag_dy']}) {p['drag_ms']}ms")
            elif p["action"] == "키입력":
                extra.append(f"key={p['key']}")
            if p["random_pct"]:
                extra.append(f"±{p['random_pct']}%")
            if p["repeat_sec"]:
                extra.append(f"⏱{p['repeat_sec']}s")
            self.tree.insert("", "end", iid=str(i), values=(
                i + 1, f"{p['x']},{p['y']}", p["action"], p["delay"],
                p["clicks"], f"{p['chance']}%", grp, " ".join(extra)))

    def _selected_index(self):
        sel = self.tree.selection()
        return int(sel[0]) if sel else None

    def _status_async(self, text):
        self.root.after(0, lambda: self.status.config(text=text))
        self.root.after(0, self._sync_run_btn)

    def _sync_run_btn(self):
        if self.engine.running:
            self.run_btn.config(text="■ 정지  [F6]", bg="#c62828")
        else:
            self.run_btn.config(text="▶ 시작  [F6]", bg="#2e7d32")

    # ---------- 포인트 ----------
    def capture_point(self):
        x, y = self._cap_mouse.position
        self.cfg["points"].append(new_point(x, y))
        self._refresh()
        self.status.config(text=f"포인트 추가: ({int(x)}, {int(y)})")

    def delete_selected(self):
        i = self._selected_index()
        if i is not None:
            del self.cfg["points"][i]
            self._refresh()

    def move_selected(self, d):
        i = self._selected_index()
        if i is None:
            return
        j = i + d
        pts = self.cfg["points"]
        if 0 <= j < len(pts):
            pts[i], pts[j] = pts[j], pts[i]
            self._refresh()
            self.tree.selection_set(str(j))

    def edit_selected(self):
        i = self._selected_index()
        if i is None:
            return
        PointDialog(self.root, self.cfg["points"][i], on_ok=lambda: self._refresh())

    # ---------- 실행 ----------
    def toggle(self):
        if self.engine.running:
            self.engine.stop()
        else:
            self._commit_cfg()
            if not self.cfg["points"] and not self.cfg["sessions"]:
                messagebox.showinfo("안내", "먼저 포인트를 추가하세요 (마우스 위치에 두고 F7).")
                return
            self.engine.start(self.cfg, self.macros)
        self.root.after(50, self._sync_run_btn)

    def _commit_cfg(self):
        try:
            self.cfg["repeat"] = int(self.repeat_var.get())
        except ValueError:
            self.cfg["repeat"] = 0
        self.cfg["max_speed"] = self.maxspeed_var.get()

    # ---------- 설정 창 ----------
    def open_settings(self):
        SettingsDialog(self.root, self)

    # ---------- 예약 세션 ----------
    def open_sessions(self):
        SessionsDialog(self.root, self)

    # ---------- 매크로 ----------
    def open_macros(self):
        MacrosDialog(self.root, self)

    # ---------- 저장/불러오기 ----------
    def _save(self):
        self._commit_cfg()
        with open(SAVE_FILE, "w", encoding="utf-8") as f:
            json.dump(self.cfg, f, ensure_ascii=False, indent=2)
        self.status.config(text="현재 상태 저장됨")

    def _load(self):
        if os.path.exists(SAVE_FILE):
            try:
                with open(SAVE_FILE, encoding="utf-8") as f:
                    loaded = json.load(f)
                self.cfg = {**default_config(), **loaded}
                # 포인트 기본값 보정
                self.cfg["points"] = [{**new_point(), **p} for p in self.cfg.get("points", [])]
            except Exception:
                self.cfg = default_config()
        if os.path.exists(MACROS_FILE):
            try:
                with open(MACROS_FILE, encoding="utf-8") as f:
                    m = json.load(f)
                self.macros = m.get("macros", {})
                self.favorites = m.get("favorites", [])
            except Exception:
                pass
        self.repeat_var.set(str(self.cfg.get("repeat", 0)))
        self.maxspeed_var.set(self.cfg.get("max_speed", False))
        self._refresh()

    def _save_macros(self):
        with open(MACROS_FILE, "w", encoding="utf-8") as f:
            json.dump({"macros": self.macros, "favorites": self.favorites},
                      f, ensure_ascii=False, indent=2)

    # ---------- 전역 단축키 ----------
    def _install_hotkeys(self):
        def on_press(key):
            if key == keyboard.Key.f6:
                self.root.after(0, self.toggle)
            elif key == keyboard.Key.f7:
                self.root.after(0, self.capture_point)
        self._listener = keyboard.Listener(on_press=on_press)
        self._listener.daemon = True
        self._listener.start()


# ======================================================================
#  포인트 편집 다이얼로그
# ======================================================================
class PointDialog:
    def __init__(self, parent, point, on_ok):
        self.p = point
        self.on_ok = on_ok
        w = tk.Toplevel(parent)
        self.w = w
        w.title("포인트 설정")
        w.geometry("340x520")
        w.transient(parent)
        self.vars = {}

        def row(label, key, width=10):
            f = tk.Frame(w)
            f.pack(fill="x", padx=12, pady=3)
            tk.Label(f, text=label, width=20, anchor="w").pack(side="left")
            v = tk.StringVar(value=str(self.p.get(key, "")))
            tk.Entry(f, textvariable=v, width=width).pack(side="left")
            self.vars[key] = v

        tk.Label(w, text="동작", anchor="w").pack(fill="x", padx=12, pady=(10, 0))
        self.act_var = tk.StringVar(value=self.p.get("action", "클릭"))
        ttk.Combobox(w, textvariable=self.act_var, values=ACTIONS, state="readonly").pack(fill="x", padx=12)

        row("X 좌표", "x")
        row("Y 좌표", "y")
        row("동작 후 대기(ms)", "delay")
        row("연속 클릭수", "clicks")
        row("실행 확률(%)", "chance")
        row("랜덤 딜레이 ±%", "random_pct")
        row("N초 동안 반복(0=끔)", "repeat_sec")
        row("그룹 묶을 수(1=안묶음)", "group_size")
        row("묶음 반복", "group_repeat")
        tk.Label(w, text="— 드래그 전용 —", fg="#888").pack(pady=(8, 0))
        row("드래그 dx", "drag_dx")
        row("드래그 dy", "drag_dy")
        row("드래그 시간(ms)", "drag_ms")
        tk.Label(w, text="— 키입력 전용 —", fg="#888").pack(pady=(4, 0))
        row("키 (예: q, space, esc)", "key", width=14)

        fb = tk.Frame(w)
        fb.pack(fill="x", pady=12)
        tk.Button(fb, text="저장", width=10, command=self._ok).pack(side="left", padx=20)
        tk.Button(fb, text="취소", width=10, command=w.destroy).pack(side="right", padx=20)

    def _ok(self):
        self.p["action"] = self.act_var.get()
        ints = ("x", "y", "delay", "clicks", "chance", "random_pct", "repeat_sec",
                "group_size", "group_repeat", "drag_dx", "drag_dy", "drag_ms")
        for k in ints:
            try:
                self.p[k] = int(float(self.vars[k].get()))
            except (ValueError, KeyError):
                pass
        self.p["key"] = self.vars["key"].get().strip()
        self.p["delay"] = max(1, self.p["delay"])
        self.p["clicks"] = max(1, self.p["clicks"])
        self.p["group_size"] = max(1, self.p["group_size"])
        self.p["group_repeat"] = max(1, self.p["group_repeat"])
        self.p["chance"] = min(100, max(0, self.p["chance"]))
        self.on_ok()
        self.w.destroy()


# ======================================================================
#  설정 다이얼로그 (시작대기/실행시간/바퀴대기 + 업데이트)
# ======================================================================
class SettingsDialog:
    def __init__(self, parent, app):
        self.app = app
        w = tk.Toplevel(parent)
        self.w = w
        w.title("설정 / 업데이트")
        w.geometry("360x360")
        w.transient(parent)
        cfg = app.cfg

        def row(label, key):
            f = tk.Frame(w)
            f.pack(fill="x", padx=14, pady=4)
            tk.Label(f, text=label, width=22, anchor="w").pack(side="left")
            v = tk.StringVar(value=str(cfg.get(key, 0)))
            tk.Entry(f, textvariable=v, width=8).pack(side="left")
            return v

        self.start_v = row("시작 대기(초)", "start_delay")
        self.loop_v = row("바퀴 사이 대기(ms)", "loop_delay")
        self.maxrun_v = row("실행 시간 제한(초, 0=무한)", "max_run_sec")
        tk.Button(w, text="설정 저장", command=self._save).pack(pady=8)

        tk.Label(w, text="────────────").pack()
        tk.Label(w, text=f"현재 버전: PC v{PC_VERSION}", font=("", 11, "bold")).pack(pady=(6, 2))
        self.info = tk.Label(w, text="업데이트 확인을 누르세요.", fg="#555")
        self.info.pack()
        self.ubtn = tk.Button(w, text="업데이트 확인", command=self._check)
        self.ubtn.pack(pady=6)
        if not is_frozen():
            tk.Label(w, text="(소스(.py) 실행 중 — 자동 교체는 exe에서만)",
                     fg="#c62828", wraplength=320).pack()

    def _save(self):
        for key, v in (("start_delay", self.start_v), ("loop_delay", self.loop_v),
                       ("max_run_sec", self.maxrun_v)):
            try:
                self.app.cfg[key] = max(0, int(v.get()))
            except ValueError:
                pass
        self.app._status_async("설정 저장됨")

    def _check(self):
        self.ubtn.config(state="disabled")
        self.info.config(text="확인 중…")

        def work():
            try:
                latest = fetch_latest_pc()
            except Exception as e:
                self.w.after(0, lambda: (self.info.config(text=f"확인 실패: {e}"),
                                         self.ubtn.config(state="normal")))
                return
            if not latest or latest[0] <= PC_VERSION:
                self.w.after(0, lambda: (self.info.config(text=f"최신입니다 (PC v{PC_VERSION})."),
                                         self.ubtn.config(state="normal")))
                return
            ver, url = latest
            self.w.after(0, lambda: (self.info.config(text=f"새 버전 PC v{ver} 있음!"),
                                     self.ubtn.config(state="normal", text=f"v{ver} 설치",
                                                      command=lambda: self._do(ver, url))))
        threading.Thread(target=work, daemon=True).start()

    def _do(self, ver, url):
        if not is_frozen():
            messagebox.showinfo("안내", "GitHub Releases 에서 최신 exe 를 직접 받으세요.")
            return
        try:
            cur = sys.executable
            folder = os.path.dirname(cur)
            new = os.path.join(folder, "SemiClicker_new.exe")
            urllib.request.urlretrieve(url, new)
            bat = os.path.join(folder, "_update.bat")
            with open(bat, "w", encoding="utf-8") as f:
                f.write("@echo off\r\ntimeout /t 2 /nobreak >nul\r\n"
                        f'move /y "{new}" "{cur}" >nul\r\nstart "" "{cur}"\r\ndel "%~f0"\r\n')
            subprocess.Popen(["cmd", "/c", bat],
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            self.app.engine.stop()
            self.app.root.after(300, self.app.root.destroy)
        except Exception as e:
            messagebox.showerror("업데이트 실패", str(e))


# ======================================================================
#  매크로 저장/불러오기 다이얼로그
# ======================================================================
class MacrosDialog:
    def __init__(self, parent, app):
        self.app = app
        w = tk.Toplevel(parent)
        self.w = w
        w.title("매크로")
        w.geometry("320x400")
        w.transient(parent)
        self.lb = tk.Listbox(w)
        self.lb.pack(fill="both", expand=True, padx=10, pady=10)
        self._refresh()
        f = tk.Frame(w)
        f.pack(fill="x", padx=10, pady=(0, 10))
        tk.Button(f, text="현재 → 새 매크로 저장", command=self._save_as).pack(fill="x")
        g = tk.Frame(w)
        g.pack(fill="x", padx=10, pady=(0, 10))
        tk.Button(g, text="불러오기", command=self._load).pack(side="left", expand=True, fill="x")
        tk.Button(g, text="★즐겨찾기", command=self._fav).pack(side="left", expand=True, fill="x")
        tk.Button(g, text="삭제", command=self._del).pack(side="left", expand=True, fill="x")

    def _names(self):
        favs = [n for n in self.app.favorites if n in self.app.macros]
        rest = [n for n in sorted(self.app.macros) if n not in favs]
        return favs + rest

    def _refresh(self):
        self.lb.delete(0, "end")
        for n in self._names():
            star = "★ " if n in self.app.favorites else "   "
            self.lb.insert("end", star + n)

    def _sel(self):
        s = self.lb.curselection()
        if not s:
            return None
        return self._names()[s[0]]

    def _save_as(self):
        name = simpledialog.askstring("매크로 저장", "이름:", parent=self.w)
        if not name:
            return
        self.app._commit_cfg()
        self.app.macros[name] = json.loads(json.dumps(self.app.cfg))  # 깊은 복사
        self.app._save_macros()
        self._refresh()

    def _load(self):
        n = self._sel()
        if not n:
            return
        self.app.cfg = {**default_config(), **json.loads(json.dumps(self.app.macros[n]))}
        self.app.repeat_var.set(str(self.app.cfg.get("repeat", 0)))
        self.app.maxspeed_var.set(self.app.cfg.get("max_speed", False))
        self.app._refresh()
        self.app._status_async(f"'{n}' 불러옴")
        self.w.destroy()

    def _fav(self):
        n = self._sel()
        if not n:
            return
        if n in self.app.favorites:
            self.app.favorites.remove(n)
        else:
            self.app.favorites.append(n)
        self.app._save_macros()
        self._refresh()

    def _del(self):
        n = self._sel()
        if not n:
            return
        if messagebox.askyesno("삭제", f"'{n}' 삭제?"):
            self.app.macros.pop(n, None)
            if n in self.app.favorites:
                self.app.favorites.remove(n)
            self.app._save_macros()
            self._refresh()


# ======================================================================
#  예약 세션 다이얼로그
# ======================================================================
class SessionsDialog:
    def __init__(self, parent, app):
        self.app = app
        w = tk.Toplevel(parent)
        self.w = w
        w.title("예약 세션")
        w.geometry("460x420")
        w.transient(parent)
        tk.Label(w, text="▶ 누른 시점 기준으로, 각 매크로를 정한 시간에 실행합니다.\n"
                         "다음 세션 시간이 되면 앞 매크로가 실행 중이어도 끊고 바꿉니다(선점).",
                 fg="#555", justify="left").pack(padx=10, pady=(8, 4), anchor="w")
        self.rows_box = tk.Frame(w)
        self.rows_box.pack(fill="both", expand=True, padx=10)
        self.rows = []
        for s in app.cfg.get("sessions", []):
            self._add_row(s)
        tk.Button(w, text="＋ 세션 추가", command=lambda: self._add_row(None)).pack(pady=6)
        tk.Button(w, text="저장", command=self._save).pack(pady=(0, 10))

    def _add_row(self, s):
        s = s or {"start_sec": 0, "macro": "", "repeats": 1}
        fr = tk.Frame(self.rows_box, bd=1, relief="groove")
        fr.pack(fill="x", pady=3)
        h = s["start_sec"] // 3600
        m = s["start_sec"] % 3600 // 60
        sec = s["start_sec"] % 60
        hv, mv, sv = tk.StringVar(value=str(h)), tk.StringVar(value=str(m)), tk.StringVar(value=str(sec))
        rv = tk.StringVar(value=str(s.get("repeats", 1)))
        mac = tk.StringVar(value=s.get("macro", ""))
        line1 = tk.Frame(fr)
        line1.pack(fill="x")
        tk.Label(line1, text="매크로:").pack(side="left")
        ttk.Combobox(line1, textvariable=mac, values=[""] + sorted(self.app.macros),
                     state="readonly", width=16).pack(side="left", padx=2)
        tk.Label(line1, text="(빈칸=현재)").pack(side="left")
        line2 = tk.Frame(fr)
        line2.pack(fill="x")
        for v, t in ((hv, "시"), (mv, "분"), (sv, "초")):
            tk.Entry(line2, textvariable=v, width=4).pack(side="left")
            tk.Label(line2, text=t).pack(side="left")
        tk.Label(line2, text=" 반복:").pack(side="left")
        tk.Entry(line2, textvariable=rv, width=5).pack(side="left")
        tk.Button(line2, text="✕", command=lambda: (fr.destroy(), self.rows.remove(rec))).pack(side="right")
        rec = (fr, hv, mv, sv, rv, mac)
        self.rows.append(rec)

    def _save(self):
        out = []
        for _, hv, mv, sv, rv, mac in self.rows:
            try:
                sec = int(hv.get() or 0) * 3600 + int(mv.get() or 0) * 60 + int(sv.get() or 0)
                rep = max(1, int(rv.get() or 1))
            except ValueError:
                continue
            out.append({"start_sec": sec, "macro": mac.get(), "repeats": rep})
        out.sort(key=lambda z: z["start_sec"])
        self.app.cfg["sessions"] = out
        self.app._status_async(f"예약 {len(out)}개 저장 — ▶로 시작")
        self.w.destroy()


if __name__ == "__main__":
    root = tk.Tk()
    app = App(root)
    root.mainloop()
