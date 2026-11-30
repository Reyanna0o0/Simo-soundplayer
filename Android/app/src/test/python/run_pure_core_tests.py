"""Run pure Kotlin contracts with the pinned cached compiler; never starts Gradle or downloads."""
import pathlib
import subprocess
import tempfile
import sys

ROOT = pathlib.Path(__file__).resolve().parents[4]
CACHE = ROOT / ".toolchain/gradle-home/caches/modules-2/files-2.1"
GRADLE_LIB = ROOT / ".toolchain/gradle-8.13/lib"
JAVA = ROOT / ".toolchain/jdk/Contents/Home/bin/java"

def jar(group, name, version):
    return next((CACHE / group / name / version).rglob(f"{name}-{version}.jar"))

stdlib = jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.21")
annotations = next((CACHE / "org.jetbrains" / "annotations").rglob("annotations-*.jar"))
compiler = [jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.2.21"), stdlib,
    jar("org.jetbrains.kotlin", "kotlin-script-runtime", "2.2.21"),
    jar("org.jetbrains.kotlin", "kotlin-daemon-embeddable", "2.2.21"),
    GRADLE_LIB / "kotlin-reflect-2.0.21.jar", GRADLE_LIB / "trove4j-1.0.20200330.jar",
    jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.10.2"), annotations]
runtime = [stdlib, GRADLE_LIB / "junit-4.13.2.jar", GRADLE_LIB / "hamcrest-core-1.3.jar", annotations]
base = ROOT / "app/src/main/java/io/github/reyanna/simo"
tests = ROOT / "app/src/test/java/io/github/reyanna/simo"
sources = [base / "data/Models.kt", *sorted((base / "core").glob("*.kt")), base / "mediaexport/PcmTools.kt",
    *sorted((tests / "core").glob("*.kt")), *sorted((tests / "mediaexport").glob("*.kt"))]
with tempfile.TemporaryDirectory(prefix="simo-pure-core-") as output:
    result = subprocess.run([str(JAVA), "-cp", ":".join(map(str, compiler)), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", ":".join(map(str, runtime)), "-d", output,
        *map(str, sources)])
    if result.returncode:
        sys.exit(result.returncode)
    result = subprocess.run([str(JAVA), "-cp", ":".join(map(str, [output, *runtime])), "org.junit.runner.JUnitCore",
        "io.github.reyanna.simo.core.SubtitleCoreTest", "io.github.reyanna.simo.core.ListeningStatisticsTest",
        "io.github.reyanna.simo.mediaexport.PcmToolsTest"])
    sys.exit(result.returncode)
