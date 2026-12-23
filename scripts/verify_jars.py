#!/usr/bin/env python3
"""Check the packaged jars of all targets, or only those named as arguments (e.g. 1.21.1-neoforge)."""

import io
import json
import sys
import tomllib
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MINECRAFT_VERSIONS = ["1.21"] + [f"1.21.{patch}" for patch in range(1, 12)]
EMBEDDED_SQLITE = "META-INF/embedded/sqlite-jdbc.jar"
TARGETS = [f"{mc}-{loader}" for mc in MINECRAFT_VERSIONS for loader in ("fabric", "neoforge")]


def read_properties(path):
    properties = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.lstrip().startswith("#"):
            key, _, value = line.partition("=")
            properties[key.strip()] = value.strip()
    return properties


def require(errors, label, actual, expected):
    if actual != expected:
        errors.append(f"{label} is {actual!r}, expected {expected!r}")


def check_contents(errors, jar):
    names = jar.namelist()
    if not any(name.startswith("com/simpleeconomy/") and name.endswith(".class") for name in names):
        errors.append("no com/simpleeconomy classes")
    if "LICENSE" not in names or jar.read("LICENSE") != (ROOT / "LICENSE").read_bytes():
        errors.append("LICENSE is missing or differs from the repository")
    for prefix, problem in (("org/slf4j/", "bundles slf4j classes"),
                            ("org/sqlite/", "shades sqlite instead of embedding it"),
                            ("org/spongepowered/", "bundles mixin classes")):
        if any(name.startswith(prefix) for name in names):
            errors.append(problem)
    mixins = [name for name in names if "mixin" in name.lower()]
    if mixins:
        errors.append(f"contains mixin files: {mixins}")
    if "META-INF/MANIFEST.MF" in names and b"MixinConfigs" in jar.read("META-INF/MANIFEST.MF"):
        errors.append("manifest declares MixinConfigs")
    for name in names:
        if not name.endswith(".jar"):
            continue
        if "slf4j" in name.lower():
            errors.append(f"nests slf4j: {name}")
        with zipfile.ZipFile(io.BytesIO(jar.read(name))) as nested:
            if any(entry.startswith("org/slf4j/") for entry in nested.namelist()):
                errors.append(f"{name} bundles slf4j classes")


def check_sqlite(errors, jar, directory, declared):
    names = jar.namelist()
    require(errors, "declared nested sqlite jars", [entry for entry in declared if "sqlite" in entry], [])
    require(errors, "sqlite jars", [name for name in names if name.endswith(".jar") and "sqlite" in name],
            [EMBEDDED_SQLITE])
    if any(name.startswith(directory + "/") and "sqlite" in name for name in names):
        errors.append(f"{directory} nests sqlite, which loaders expose as a module")
    if EMBEDDED_SQLITE in names:
        with zipfile.ZipFile(io.BytesIO(jar.read(EMBEDDED_SQLITE))) as nested:
            if "org/sqlite/JDBC.class" not in nested.namelist():
                errors.append(f"{EMBEDDED_SQLITE} has no org/sqlite/JDBC.class")


def check_neoforge(errors, jar, mod, target):
    names = jar.namelist()
    if "fabric.mod.json" in names:
        errors.append("contains fabric.mod.json")
    if "META-INF/neoforge.mods.toml" not in names:
        errors.append("META-INF/neoforge.mods.toml is missing")
        return
    text = jar.read("META-INF/neoforge.mods.toml").decode("utf-8")
    if "${" in text:
        errors.append("neoforge.mods.toml has unexpanded placeholders")
    metadata = tomllib.loads(text)
    if "mixins" in metadata:
        errors.append("neoforge.mods.toml declares mixins")
    require(errors, "modLoader", metadata.get("modLoader"), "javafml")
    require(errors, "loaderVersion", metadata.get("loaderVersion"), target["loader_version_range"])
    require(errors, "mods",
            [(entry.get("modId"), entry.get("version")) for entry in metadata.get("mods", [])],
            [(mod["mod_id"], mod["mod_version"])])
    ranges = {entry.get("modId"): entry.get("versionRange")
              for entry in metadata.get("dependencies", {}).get(mod["mod_id"], [])}
    require(errors, "minecraft range", ranges.get("minecraft"), target["minecraft_version_range"])
    require(errors, "neoforge range", ranges.get("neoforge"), target["neo_version_range"])

    declared = []
    if "META-INF/jarjar/metadata.json" in names:
        declared = [entry["path"] for entry in json.loads(jar.read("META-INF/jarjar/metadata.json"))["jars"]]
    check_sqlite(errors, jar, "META-INF/jarjar", declared)


def check_fabric(errors, jar, mod, target):
    names = jar.namelist()
    if "META-INF/neoforge.mods.toml" in names:
        errors.append("contains META-INF/neoforge.mods.toml")
    if "fabric.mod.json" not in names:
        errors.append("fabric.mod.json is missing")
        return
    text = jar.read("fabric.mod.json").decode("utf-8")
    if "${" in text:
        errors.append("fabric.mod.json has unexpanded placeholders")
    metadata = json.loads(text)
    if "mixins" in metadata:
        errors.append("fabric.mod.json declares mixins")
    require(errors, "id", metadata.get("id"), mod["mod_id"])
    require(errors, "version", metadata.get("version"), mod["mod_version"])
    depends = metadata.get("depends", {})
    require(errors, "minecraft range", depends.get("minecraft"), target["minecraft_version_range"])
    require(errors, "fabricloader range", depends.get("fabricloader"), f">={target['fabric_loader_version']}")
    if "fabric-api" not in depends:
        errors.append("fabric-api dependency is missing")

    entrypoints = metadata.get("entrypoints", {})
    if not (entrypoints.get("main") or entrypoints.get("server")):
        errors.append("no main or server entrypoint")
    for entries in entrypoints.values():
        for entry in entries:
            value = entry if isinstance(entry, str) else entry["value"]
            class_file = value.split("::")[0].replace(".", "/") + ".class"
            if class_file not in names:
                errors.append(f"entrypoint class {class_file} is missing")

    declared = [entry["file"] for entry in metadata.get("jars", [])]
    check_sqlite(errors, jar, "META-INF/jars", declared)


def check_target(name, mod):
    minecraft, loader = name.rsplit("-", 1)
    project = ROOT / "versions" / name
    path = project / "build" / "libs" / f"{mod['mod_id']}-{loader}-{minecraft}-{mod['mod_version']}.jar"
    if not path.is_file():
        return [f"missing jar {path.relative_to(ROOT)}"]
    target = read_properties(project / "gradle.properties")
    errors = []
    with zipfile.ZipFile(path) as jar:
        check_contents(errors, jar)
        check = check_neoforge if loader == "neoforge" else check_fabric
        check(errors, jar, mod, target)
    return errors


def main(arguments):
    unknown = [name for name in arguments if name not in TARGETS]
    if unknown:
        print(f"unknown targets: {', '.join(unknown)}", file=sys.stderr)
        return 2
    mod = read_properties(ROOT / "gradle.properties")
    targets = arguments or TARGETS
    failed = 0
    for name in targets:
        errors = check_target(name, mod)
        if errors:
            failed += 1
            for error in errors:
                print(f"{name}: {error}")
    print(f"{len(targets) - failed}/{len(targets)} jars passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
