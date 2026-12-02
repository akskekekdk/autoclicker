#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
반도체식 클리커 - PC 버전
여러 화면 좌표를 순서대로 클릭하는 자동 클리커 (에뮬레이터 창에도 사용 가능).

필요:  pip install pynput
실행:  python autoclicker_pc.py

사용법 요약
  - 마우스를 원하는 위치에 두고 [F7] 또는 "＋ 포인트 추가(마우스 위치)" → 그 지점이 포인트로 추가됨
  - 각 포인트의 대기(ms)·클릭수를 표에서 수정
  - [F6] 또는 "▶ 시작/■ 정지" 로 실행 토글 (어느 창에 있든 전역 단축키)
  - 반복 횟수(0=무한), 저장/불러오기 지원
"""
import json
import os
import subprocess
import sys
import threading
import time
import tkinter as tk
import urllib.request
from tkinter import ttk, messagebox, filedialog

try:
    from pynput import keyboard
    from pynput.mouse import Button, Controller as MouseController
except ImportError:
    raise SystemExit("pynput 가 필요합니다. 터미널에서:  pip install pynput")

# 빌드(CI) 시 이 값이 릴리스 번호로 교체됩니다. 소스로 실행하면 0.
PC_VERSION = 0
REPO = "akskekekdk/autoclicker"

SAVE_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "points.json")


def is_frozen():
    """PyInstaller 로 만든 exe 로 실행 중인지."""
    return getattr(sys, "frozen", False)


def fetch_latest_pc():
    """릴리스 목록에서 pc-v<번호> 중 가장 높은 exe 릴리스를 찾는다. (버전, 다운로드URL) 또는 None."""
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


class AutoClicker:
    def __init__(self, root):
        self.root = root
        self.mouse = MouseController()
        self.points = []          # [{x, y, delay, clicks}]
        self.running = False
        self.worker = None
        root.title("반도체식 클리커 (PC)")
        root.geometry("560x520")
        self._build_ui()
        self._load()
        self._install_hotkeys()

    # ---------------- UI ----------------
    def _build_ui(self):
        top = tk.Frame(self.root, padx=10, pady=8)
        top.pack(fill="x")
        tk.Button(top, text="＋ 포인트 추가(마우스 위치) [F7]", command=self.capture_point).pack(side="left")
        tk.Button(top, text="－ 선택 삭제", command=self.delete_selected).pack(side="left", padx=6)
        tk.Button(top, text="▲", width=3, command=lambda: self.move_selected(-1)).pack(side="left")
        tk.Button(top, text="▼", width=3, command=lambda: self.move_selected(1)).pack(side="left")
        tk.Button(top, text="⚙ 설정/업데이트", command=self.open_settings).pack(side="right")

        cols = ("no", "x", "y", "delay", "clicks")
        self.tree = ttk.Treeview(self.root, columns=cols, show="headings", height=12)
        for c, t, w in (("no", "번호", 50), ("x", "X", 90), ("y", "Y", 90),
                        ("delay", "대기(ms)", 100), ("clicks", "클릭수", 80)):
            self.tree.heading(c, text=t)
            self.tree.column(c, width=w, anchor="center")
        self.tree.pack(fill="both", expand=True, padx=10)
        self.tree.bind("<Double-1>", self._edit_cell)

        mid = tk.Frame(self.root, padx=10, pady=6)
        mid.pack(fill="x")
        tk.Label(mid, text="전체 반복(0=무한):").pack(side="left")
        self.repeat_var = tk.StringVar(value="0")
        tk.Entry(mid, textvariable=self.repeat_var, width=6).pack(side="left", padx=(2, 12))
        tk.Label(mid, text="바퀴 사이 대기(ms):").pack(side="left")
        self.loopdelay_var = tk.StringVar(value="0")
        tk.Entry(mid, textvariable=self.loopdelay_var, width=6).pack(side="left", padx=2)

        bot = tk.Frame(self.root, padx=10, pady=8)
        bot.pack(fill="x")
        self.run_btn = tk.Button(bot, text="▶ 시작  [F6]", width=16, bg="#2e7d32", fg="white",
                                 font=("", 12, "bold"), command=self.toggle)
        self.run_btn.pack(side="left")
        tk.Button(bot, text="저장", command=self._save).pack(side="right")
        tk.Button(bot, text="불러오기", command=self._load_dialog).pack(side="right", padx=6)

        self.status = tk.Label(self.root, text="대기 중 · F6 시작/정지 · F7 포인트 추가",
                               anchor="w", padx=10, fg="#555")
        self.status.pack(fill="x", side="bottom")

    def _refresh(self):
        self.tree.delete(*self.tree.get_children())
        for i, p in enumerate(self.points):
            self.tree.insert("", "end", iid=str(i),
                             values=(i + 1, p["x"], p["y"], p["delay"], p["clicks"]))

    # ---------------- 포인트 편집 ----------------
    def capture_point(self):
        x, y = self.mouse.position
        self.points.append({"x": int(x), "y": int(y), "delay": 100, "clicks": 1})
        self._refresh()
        self.status.config(text=f"포인트 추가: ({int(x)}, {int(y)})")

    def delete_selected(self):
        sel = self.tree.selection()
        if not sel:
            return
        for iid in sorted((int(s) for s in sel), reverse=True):
            del self.points[iid]
        self._refresh()

    def move_selected(self, d):
        sel = self.tree.selection()
        if not sel:
            return
        i = int(sel[0])
        j = i + d
        if 0 <= j < len(self.points):
            self.points[i], self.points[j] = self.points[j], self.points[i]
            self._refresh()
            self.tree.selection_set(str(j))

    def _edit_cell(self, event):
        iid = self.tree.identify_row(event.y)
        col = self.tree.identify_column(event.x)
        if not iid or col not in ("#2", "#3", "#4", "#5"):
            return
        key = {"#2": "x", "#3": "y", "#4": "delay", "#5": "clicks"}[col]
        x, y, w, h = self.tree.bbox(iid, col)
        var = tk.StringVar(value=str(self.points[int(iid)][key]))
        e = tk.Entry(self.tree, textvariable=var)
        e.place(x=x, y=y, width=w, height=h)
        e.focus_set()
        e.select_range(0, "end")

        def commit(_=None):
            try:
                v = int(var.get())
                if key in ("delay",):
                    v = max(1, v)
                if key in ("clicks",):
                    v = max(1, v)
                self.points[int(iid)][key] = v
            except ValueError:
                pass
            e.destroy()
            self._refresh()
        e.bind("<Return>", commit)
        e.bind("<FocusOut>", commit)

    # ---------------- 실행 ----------------
    def toggle(self):
        if self.running:
            self.stop()
        else:
            self.start()

    def start(self):
        if not self.points:
            messagebox.showinfo("안내", "먼저 포인트를 추가하세요 (마우스 위치에 두고 F7).")
            return
        try:
            repeat = int(self.repeat_var.get())
            loopdelay = int(self.loopdelay_var.get())
        except ValueError:
            messagebox.showinfo("안내", "반복/대기는 숫자로 입력하세요.")
            return
        self.running = True
        self.run_btn.config(text="■ 정지  [F6]", bg="#c62828")
        self.status.config(text="실행 중… (F6 또는 ■ 로 정지)")
        self.worker = threading.Thread(target=self._run_loop, args=(repeat, loopdelay), daemon=True)
        self.worker.start()

    def stop(self):
        self.running = False
        self.run_btn.config(text="▶ 시작  [F6]", bg="#2e7d32")
        self.status.config(text="정지됨")

    def _run_loop(self, repeat, loopdelay):
        cycle = 0
        pts = [dict(p) for p in self.points]  # 스냅샷
        while self.running:
            for p in pts:
                if not self.running:
                    break
                self.mouse.position = (p["x"], p["y"])
                for _ in range(p["clicks"]):
                    if not self.running:
                        break
                    self.mouse.click(Button.left, 1)
                    time.sleep(max(1, p["delay"]) / 1000.0)
            cycle += 1
            if repeat and cycle >= repeat:
                break
            if loopdelay:
                time.sleep(loopdelay / 1000.0)
        self.running = False
        self.root.after(0, lambda: self.run_btn.config(text="▶ 시작  [F6]", bg="#2e7d32"))
        self.root.after(0, lambda: self.status.config(text="완료/정지됨"))

    # ---------------- 저장/불러오기 ----------------
    def _save(self):
        data = {"points": self.points, "repeat": self.repeat_var.get(),
                "loopdelay": self.loopdelay_var.get()}
        with open(SAVE_FILE, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        self.status.config(text=f"저장됨: {SAVE_FILE}")

    def _load(self):
        if os.path.exists(SAVE_FILE):
            try:
                with open(SAVE_FILE, encoding="utf-8") as f:
                    data = json.load(f)
                self.points = data.get("points", [])
                self.repeat_var.set(str(data.get("repeat", "0")))
                self.loopdelay_var.set(str(data.get("loopdelay", "0")))
            except Exception:
                pass
        self._refresh()

    def _load_dialog(self):
        path = filedialog.askopenfilename(filetypes=[("JSON", "*.json")])
        if not path:
            return
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        self.points = data.get("points", [])
        self.repeat_var.set(str(data.get("repeat", "0")))
        self.loopdelay_var.set(str(data.get("loopdelay", "0")))
        self._refresh()

    # ---------------- 설정 / 업데이트 ----------------
    def open_settings(self):
        win = tk.Toplevel(self.root)
        win.title("설정 / 업데이트")
        win.geometry("360x200")
        win.transient(self.root)
        tk.Label(win, text=f"현재 버전: PC v{PC_VERSION}", font=("", 12, "bold")).pack(pady=(16, 4))
        info = tk.Label(win, text="업데이트를 확인하려면 아래 버튼을 누르세요.", fg="#555")
        info.pack(pady=4)
        btn = tk.Button(win, text="업데이트 확인", width=18)
        btn.pack(pady=8)

        def check():
            btn.config(state="disabled")
            info.config(text="확인 중…")

            def work():
                try:
                    latest = fetch_latest_pc()
                except Exception as e:
                    self.root.after(0, lambda: (info.config(text=f"확인 실패: {e}"),
                                                btn.config(state="normal")))
                    return
                if not latest:
                    self.root.after(0, lambda: (info.config(text="아직 PC 릴리스가 없습니다."),
                                                btn.config(state="normal")))
                    return
                ver, url = latest
                if ver <= PC_VERSION:
                    self.root.after(0, lambda: (info.config(text=f"최신입니다 (PC v{PC_VERSION})."),
                                                btn.config(state="normal")))
                    return
                self.root.after(0, lambda: self._offer_update(win, info, btn, ver, url))
            threading.Thread(target=work, daemon=True).start()

        btn.config(command=check)
        if not is_frozen():
            tk.Label(win, text="(소스(.py)로 실행 중 — 자동 교체는 exe에서만 됩니다)",
                     fg="#c62828", wraplength=320).pack(pady=4)

    def _offer_update(self, win, info, btn, ver, url):
        info.config(text=f"새 버전 PC v{ver} 있음!")
        btn.config(state="normal", text=f"v{ver} 설치", command=lambda: self._do_update(ver, url))

    def _do_update(self, ver, url):
        if not is_frozen():
            messagebox.showinfo("안내",
                                "소스(.py)로 실행 중입니다. exe로 받은 경우에만 자동 교체됩니다.\n"
                                "GitHub Releases 에서 최신 exe 를 직접 받으세요.")
            return
        try:
            cur = sys.executable
            folder = os.path.dirname(cur)
            new = os.path.join(folder, "SemiClicker_new.exe")
            urllib.request.urlretrieve(url, new)
            bat = os.path.join(folder, "_update.bat")
            with open(bat, "w", encoding="utf-8") as f:
                f.write(
                    "@echo off\r\n"
                    "timeout /t 2 /nobreak >nul\r\n"
                    f'move /y "{new}" "{cur}" >nul\r\n'
                    f'start "" "{cur}"\r\n'
                    'del "%~f0"\r\n'
                )
            subprocess.Popen(["cmd", "/c", bat],
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            self.stop()
            self.root.after(300, self.root.destroy)
        except Exception as e:
            messagebox.showerror("업데이트 실패", str(e))

    # ---------------- 전역 단축키 ----------------
    def _install_hotkeys(self):
        def on_press(key):
            if key == keyboard.Key.f6:
                self.root.after(0, self.toggle)
            elif key == keyboard.Key.f7:
                self.root.after(0, self.capture_point)
        self._listener = keyboard.Listener(on_press=on_press)
        self._listener.daemon = True
        self._listener.start()


if __name__ == "__main__":
    root = tk.Tk()
    app = AutoClicker(root)
    root.mainloop()
