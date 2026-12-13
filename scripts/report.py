#!/usr/bin/env python3
"""Runs the measurements against a fresh database each time and writes docs/report.json and docs/index.html.

Needs Docker, Java 21 (java on PATH or JAVA_HOME) and the jar from `./mvnw package`.
It DELETES the database of this project's compose file.
"""
import glob
import json
import os
import platform
import statistics
import subprocess
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASE = "http://127.0.0.1:8085"
JAVA = os.path.join(os.environ["JAVA_HOME"], "bin", "java") if "JAVA_HOME" in os.environ else "java"


def sh(*args):
    return subprocess.run(args, cwd=ROOT, check=True, capture_output=True, text=True).stdout


def call(path, method="GET"):
    with urllib.request.urlopen(urllib.request.Request(BASE + path, method=method), timeout=600) as response:
        return json.load(response)


class App:
    """A new empty database and a freshly started application."""

    def __init__(self, **settings):
        self.settings = settings

    def __enter__(self):
        sh("docker", "compose", "down", "-v")
        sh("docker", "compose", "up", "-d", "--wait", "db")
        jar = glob.glob(os.path.join(ROOT, "target", "event-sourced-ledger-*.jar"))[0]
        flags = [f"--{key}={value}" for key, value in self.settings.items()]
        self.log = open(os.path.join(ROOT, "target", "app.log"), "w")
        self.process = subprocess.Popen([JAVA, "-jar", jar, "--server.port=8085", *flags],
                                        stdout=self.log, stderr=subprocess.STDOUT)
        for _ in range(120):
            try:
                call("/admin/stats")
                return self
            except OSError:
                time.sleep(0.5)
        raise RuntimeError("application did not start, see target/app.log")

    def __exit__(self, *error):
        self.process.terminate()
        self.process.wait()
        self.log.close()


def bench(mode, requests, concurrency):
    return json.loads(sh(JAVA, "scripts/Bench.java", mode, BASE, str(requests), str(concurrency)))


def settled_audit():
    """Waits for the projector to stop moving, then audits."""
    last = -1
    while (current := call("/admin/stats")["projectedPosition"]) != last:
        last = current
        time.sleep(1)
    return call("/admin/audit")


def median_run(runs):
    return sorted(runs, key=lambda r: r["perSecond"])[len(runs) // 2]


def measure_load(label, mode, concurrency, **settings):
    """Three runs, each on a fresh database; returns the median one plus all of them."""
    runs = []
    for _ in range(3):
        with App(**settings):
            bench(mode, 2000, concurrency)  # warm-up
            result = bench(mode, 10000, concurrency)
            audit = settled_audit()
            result["conflicts"] = call("/admin/stats")["conflicts"]
            result["auditProblems"] = len(audit["problems"])
            runs.append(result)
            print(label, result, flush=True)
    return {**median_run(runs), "runs": runs}


def measure_long_stream(snapshot_every):
    with App(**{"ledger.snapshot-every": snapshot_every}):
        bench("hot", 20000, 8)
        result = bench("hot", 1, 1)  # separate account, only to keep the client warm
        ids = sh("docker", "compose", "exec", "-T", "db", "psql", "-U", "ledger", "-tAc",
                 "SELECT stream_id FROM events GROUP BY stream_id ORDER BY count(*) DESC LIMIT 1").strip()
        samples = []
        for i in range(200):
            request = urllib.request.Request(
                f"{BASE}/accounts/{ids}/deposits", data=b'{"amount":1}', method="POST",
                headers={"Content-Type": "application/json", "Idempotency-Key": f"sample-{i}"})
            start = time.perf_counter()
            urllib.request.urlopen(request).read()
            samples.append((time.perf_counter() - start) * 1000)
        del result
        out = {"snapshotEvery": snapshot_every, "streamEvents": 20000, "p50ms": round(statistics.median(samples), 2)}
        if snapshot_every:
            settled_audit()
            start = time.perf_counter()
            out["eventsReplayed"] = call("/admin/projections/rebuild", "POST")["eventsReplayed"]
            out["rebuildSeconds"] = round(time.perf_counter() - start, 1)
            out["auditProblems"] = len(call("/admin/audit")["problems"])
        print(out, flush=True)
        return out


PAGE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Event-sourced ledger: what consistency costs</title>
<style>
:root {{ color-scheme: light dark; }}
body {{ font: 16px/1.55 system-ui, sans-serif; max-width: 820px; margin: 0 auto; padding: 32px 20px; }}
table {{ border-collapse: collapse; width: 100%; margin: 12px 0 28px; }}
th, td {{ border-bottom: 1px solid #8884; padding: 8px; text-align: right; }}
th:first-child, td:first-child {{ text-align: left; }}
p.note {{ opacity: .75; font-size: 14px; }}
</style></head><body>
<h1>Event-sourced ledger: what consistency costs</h1>
<p>A bank ledger where the events are the only source of truth. These are the measured prices of its design choices.
<a href="https://github.com/thiagoCardoso13/event-sourced-ledger">Source code</a></p>
<h2>1. A naive projector loses money</h2>
<p>A sequence hands out positions at insert time, but rows become visible at commit time, so a projector can read
position 11 before 10 exists and never come back for it. Nothing fails: balances are just wrong. It happens when
the projector keeps up with the writers, here with 4 clients. Appends can be serialised with a lock:</p>
<table><tr><th>12,000 deposits over 200 accounts</th><th>Wrong accounts (3 runs)</th><th>Requests/s</th></tr>
{ordering}</table>
<h2>2. The price of that lock</h2>
<p>Commits can no longer happen together. Same deposits, 32 clients:</p>
<table><tr><th>Appends</th><th>Requests/s</th><th>p50</th><th>p99</th></tr>
{price}</table>
<h2>3. One busy account</h2>
<p>32 clients depositing into a single account. With optimistic concurrency alone, all but one of the commands
decided from the same version must start again. Queueing them with a lock per account avoids that:</p>
<table><tr><th>Concurrency control</th><th>Requests/s</th><th>p99</th><th>Retries</th><th>Failed requests of 10,000</th></tr>
{contention}</table>
<h2>4. Long streams</h2>
<p>Every command rebuilds the account from its history. One deposit on an account with 20,000 events:</p>
<table><tr><th>Snapshots</th><th>Median latency</th></tr>
{snapshots}</table>
<h2>5. Rebuilding the read model</h2>
<p>{replayed:,} events replayed from zero in {seconds} s, with readers still served.
Audit problems afterwards: {problems}.</p>
<p class="note">{environment}. Each load figure is the median of 3 runs on a fresh database. A laptop with the database
in Docker: compare the rows with each other, not with a server. Raw numbers in <a href="report.json">report.json</a>,
produced by <code>scripts/report.py</code>.</p>
</body></html>
"""


def row(*cells):
    return "<tr>" + "".join(f"<td>{c}</td>" for c in cells) + "</tr>"


def render(data):
    wrong = lambda r: ", ".join(str(x["auditProblems"]) for x in r["runs"])
    names = [("Without the lock", "Unordered"), ("With the lock", "Ordered")]
    long_stream = data["longStream"]
    with_snapshots = long_stream[1]
    return PAGE.format(
        ordering="".join(row(name, wrong(data["race" + key]), f"{data['race' + key]['perSecond']:,}")
                         for name, key in names),
        price="".join(row(name, f"{r['perSecond']:,}", f"{r['p50ms']} ms", f"{r['p99ms']} ms")
                      for name, r in [("unordered", data["spreadUnordered"]), ("ordered", data["spreadOrdered"])]),
        contention="".join(row(name, f"{r['perSecond']:,}", f"{r['p99ms']} ms", f"{r['conflicts']:,}", r["failures"])
                           for name, r in [("optimistic only", data["hotOptimistic"]),
                                           ("lock per account", data["hotLocked"])]),
        snapshots="".join(row("none" if s["snapshotEvery"] == 0 else f"every {s['snapshotEvery']} events",
                              f"{s['p50ms']} ms") for s in long_stream),
        replayed=with_snapshots["eventsReplayed"], seconds=with_snapshots["rebuildSeconds"],
        problems=with_snapshots["auditProblems"], environment=data["environment"])


def main():
    data = {
        "environment": f"{platform.machine()} {platform.system()}, {os.cpu_count()} cores, PostgreSQL 18, Java 21",
        "raceUnordered": measure_load("race unordered", "spread", 4, **{"ledger.ordered-appends": False,
                                                                      "ledger.projector.delay-ms": 1}),
        "raceOrdered": measure_load("race ordered", "spread", 4, **{"ledger.projector.delay-ms": 1}),
        "spreadOrdered": measure_load("spread ordered", "spread", 32),
        "spreadUnordered": measure_load("spread unordered", "spread", 32, **{"ledger.ordered-appends": False}),
        "hotOptimistic": measure_load("hot optimistic", "hot", 32, **{"ledger.stream-locks": False}),
        "hotLocked": measure_load("hot locked", "hot", 32),
        "longStream": [measure_long_stream(0), measure_long_stream(100)],
    }
    sh("docker", "compose", "down", "-v")
    with open(os.path.join(ROOT, "docs", "report.json"), "w") as f:
        json.dump(data, f, indent=2)
    with open(os.path.join(ROOT, "docs", "index.html"), "w") as f:
        f.write(render(data))


if __name__ == "__main__":
    main()
