"""Inspect the actual release, laboratory plugin and public example from both builds."""
import hashlib
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
API = "lab/modelcore/api/"
EXTENSIONS = (
    "AnimationDriver", "AnimationDriver$Control", "AnimationSync", "Binding", "BindingSupport",
    "Drivers", "SyncBinding", "SyncGroup", "SyncGroup$Checkpoint", "BonePoint", "BoneSpring",
    "NativeSampler$Bones", "ModelAttachment", "ViewerAppearance", "AnimationController$Channels",
    "RuntimeSupport",
)


def inspect(path, major, entry, api_version=None, experimental=False, prefix=None):
    with ZipFile(path) as jar:
        names = jar.namelist()
        classes = [name for name in names if name.endswith(".class")]
        if len(set(names)) != len(names) or entry not in classes:
            raise ValueError(f"{path}: missing {entry} or duplicate archive entry")
        for name in classes:
            item = jar.read(name)
            version = int.from_bytes(item[6:8], "big")
            if item[:4] != bytes.fromhex("cafebabe") or version > major or (name == entry and version != major):
                raise ValueError(f"{path}: incorrect class version {version} for {name}")
            if prefix and not name.startswith(prefix):
                raise ValueError(f"{path}: unexpected implementation {name}")
            if prefix == API and any(token in item for token in (
                b"net/momirealms/", b"net/minecraft/", b"org/bukkit/craftbukkit/",
                b"lab/modelcore/compiler/", b"lab/modelcore/ce/", b"lab/modelcore/NativeDisplays",
            )):
                raise ValueError(f"{path}: private dependency in {name}")
            if name.startswith(("net/momirealms/", "org/bukkit/", "net/minecraft/", "org/junit/",
                                "org/mockito/", "org/gradle/", "com/google/common/jimfs/")):
                raise ValueError(f"{path}: bundled platform, stub or test class {name}")
        if api_version:
            descriptor = jar.read("plugin.yml").decode("utf8").splitlines()
            declarations = [line.strip() for line in descriptor if line.strip().startswith("folia-supported:")]
            if declarations != (["folia-supported: true"] if experimental else []):
                raise ValueError(f"{path}: incorrect Folia declaration")
            if f"api-version: '{api_version}'" not in descriptor:
                raise ValueError(f"{path}: incorrect Paper version")
        elif "plugin.yml" in names:
            raise ValueError(f"{path}: leaked plugin descriptor")
        print(path.relative_to(ROOT), major, api_version, experimental, hashlib.sha256(path.read_bytes()).hexdigest())
        return {name: jar.getinfo(name).CRC for name in classes}


def check(variant, major, api_version):
    impl = ROOT / "plugin/build" / variant
    api = ROOT / "api/build" / variant
    main = "lab/modelcore/ModelCore.class"
    release = inspect(impl / "libs/ModelCore.jar", major, main, api_version)
    lab = inspect(impl / "folia-test/ModelCore-Folia-test.jar", major, main, api_version, True)
    exported = inspect(api / "libs/ModelCore-API.jar", major, "lab/modelcore/api/AnimationController.class",
                       prefix=API)
    for symbol in EXTENSIONS:
        if f"{API}{symbol}.class" not in exported:
            raise ValueError(f"{variant}: missing public runtime type {symbol}")
    for entry in ("FurnitureRuntime", "ce/CraftFurniture", "ce/CraftModels", "ce/CraftElements"):
        if f"lab/modelcore/{entry}.class" not in release:
            raise ValueError(f"{variant}: missing optional adapter {entry}")
    inspect(api / "examples/ActorProbe.jar", major, "example/ActorProbe.class", "1.21.5", prefix="example/")
    if release != lab or not exported.items() <= release.items():
        raise ValueError(f"{variant}: incompatible API or laboratory classes")


if __name__ == "__main__":
    check("", 69, "26.1")
    check("paper-1.21.11", 65, "1.21.5")
