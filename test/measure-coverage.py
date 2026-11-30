"""Compile tests against the exact debug classes and report the complete app with JaCoCo."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
from coverage_report import report

root = Path(__file__).resolve().parents[1]
os.chdir(root)
parser = argparse.ArgumentParser()
parser.add_argument("--out", type=Path, default=Path("build/host-coverage"))
args = parser.parse_args()
out = args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
deps = Path(os.environ["BUILD_DEPS"])
jacoco = Path(os.environ["JACOCO_HOME"])
classes = root / "build/tmp/kotlin-classes/debug"
assert classes.is_dir(), "Run compileDebugKotlin before measuring coverage."
agent = jacoco/"org.jacoco.agent-0.8.13-runtime.jar"
cli = jacoco/"org.jacoco.cli-0.8.13-nodeps.jar"
for path, expected in [(agent, "47e700ccb0fdb9e27c5241353f8161938f4e53c3561dd35e063c5fe88dc3349b"),
                        (cli, "8f748683833d4dc4d72cea5d6b43f49344687b831e0582c97bcb9b984e3de0a3")]:
    assert hashlib.sha256(path.read_bytes()).hexdigest() == expected
android = Path(os.environ["ANDROID_HOME"])/"platforms/android-35/android.jar"
runtime = Path(os.environ.get("QA_RUNTIME_CLASSPATH", "build/qa/classpath/runtime.txt"))
paths = [classes, android, *deps.glob("*.jar"), *runtime.read_text().splitlines()]
cp = os.pathsep.join(map(str, paths))
compiler = os.pathsep.join(map(str, deps.glob("*.jar")))
tests = sorted(Path("test").glob("*Test.kt")) + list(Path("adapter/test").rglob("*Test.kt"))

subprocess.run(["java","-cp",compiler,"org.jetbrains.kotlin.cli.jvm.K2JVMCompiler","-no-stdlib","-no-reflect",
                "-jvm-target","17",f"-Xfriend-paths={classes}","-classpath",cp,*map(str,tests),"-d",str(out/"tests.jar")],check=True)
execution = out/"coverage.exec"
execution.unlink(missing_ok=True)
failed = []
for test in tests:
    pkg = next(s.split()[1] for s in test.read_text().splitlines() if s.startswith("package "))
    target = pkg+"."+test.stem+"Kt"
    result = subprocess.run(["java",f"-javaagent:{agent}=destfile={execution},append=true,includes=dev.suggestanywhere.*",
                             "-cp",str(out/"tests.jar")+os.pathsep+cp,target])
    if result.returncode: failed.append(target)
report(cli, classes, [execution], out, "coverage.xml")
if failed: raise SystemExit("Failed tests: "+", ".join(failed))
