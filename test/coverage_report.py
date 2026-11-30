"""Build a JaCoCo report using every production output directory, and return hit/total pairs."""
import csv
import subprocess
from pathlib import Path
import xml.etree.ElementTree as ET

SOURCE_DIRECTORIES = (
    "src/main", "src/android", "src/competition", "adapter/src/core",
    "build/generated/ksp/debug/kotlin",
)


def report(cli, kotlin_classes, data_files, directory, xml_name):
    command = ["java", "-jar", str(cli), "report", *map(str, data_files),
               "--classfiles", str(kotlin_classes)]
    for java_classes in Path("build/intermediates/javac/debug").glob("*/classes"):
        if any(java_classes.rglob("*.class")):
            command.extend(["--classfiles", str(java_classes)])
    for source in SOURCE_DIRECTORIES:
        command.extend(["--sourcefiles", source])
    xml = directory / xml_name
    command.extend(["--xml", str(xml), "--html", str(directory / "html")])
    subprocess.run(command, check=True)
    root = ET.parse(xml).getroot()

    def counters(node):
        counts = {}
        for counter in node.findall("counter"):
            hit, missed = int(counter.get("covered")), int(counter.get("missed"))
            counts[counter.get("type")] = (hit, hit + missed)
        return counts

    totals = counters(root)
    for kind in ("LINE", "BRANCH", "CLASS"):
        hit, total = totals[kind]
        print(f"{kind}: {hit}/{total} ({100 * hit / total:.2f}%)", flush=True)
    with (directory / "source-files.csv").open("w", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["package", "source", "covered_lines", "total_lines", "covered_branches", "total_branches"])
        for package in root.findall("package"):
            for source in package.findall("sourcefile"):
                count = counters(source)
                writer.writerow([package.get("name"), source.get("name"),
                                 *count.get("LINE", (0, 0)), *count.get("BRANCH", (0, 0))])
    return totals
