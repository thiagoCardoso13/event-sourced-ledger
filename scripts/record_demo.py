#!/usr/bin/env python3
"""Runs the same deposits with and without the ordering lock and records what the audit sees while they run.

Writes docs/demo_run.json. Same requirements as report.py, and it also DELETES the local database.
"""
import json
import os
import subprocess
import time

from report import App, BASE, JAVA, ROOT, call, sh, settled_audit

REQUESTS = 10000


def record(ordered):
    with App(**{"ledger.ordered-appends": ordered, "ledger.projector.delay-ms": 1}):
        start = time.perf_counter()
        load = subprocess.Popen([JAVA, "scripts/Bench.java", "spread", BASE, str(REQUESTS), "4"],
                                cwd=ROOT, stdout=subprocess.PIPE, text=True)
        samples = []

        def sample(audit):
            samples.append({"seconds": round(time.perf_counter() - start, 2), "events": audit["events"],
                            "wrongAccounts": len(audit["problems"])})

        while load.poll() is None:
            sample(call("/admin/audit"))
            time.sleep(0.25)
        sample(settled_audit())
        return {"ordered": ordered, "load": json.loads(load.stdout.read()), "samples": samples}


if __name__ == "__main__":
    run = {"requests": REQUESTS, "clients": 4, "accounts": 200, "unordered": record(False), "ordered": record(True)}
    sh("docker", "compose", "down", "-v")
    with open(os.path.join(ROOT, "docs", "demo_run.json"), "w") as f:
        json.dump(run, f, indent=1)
    for name in ("unordered", "ordered"):
        print(name, run[name]["load"]["perSecond"], run[name]["samples"][-1], len(run[name]["samples"]))
